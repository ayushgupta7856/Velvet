package com.velvet.app.core.memory

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.velvet.app.core.data.repo.ChatRepository
import com.velvet.app.core.data.repo.CharacterRepository
import com.velvet.app.core.data.repo.SettingsRepository
import com.velvet.app.core.llm.LlmEngine
import com.velvet.app.core.llm.ReplyGenerator
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import java.util.concurrent.TimeUnit

@Serializable
private data class ExtractedFact(
    val text: String = "",
    val type: String = "fact",
    val importance: Int = 3,
    val when_: String? = null,
)

/**
 * Background memory maintenance for one character:
 *  - extracts new facts from recent messages as JSON (every 10 messages or 5 idle minutes)
 *  - summarizes old messages into the rolling summary when the chat outgrows the context
 */
@HiltWorker
class MemoryWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val chats: ChatRepository,
    private val memories: MemoryRepository,
    private val generator: ReplyGenerator,
    private val characters: CharacterRepository,
    private val engine: LlmEngine,
    private val settings: SettingsRepository,
    private val groups: com.velvet.app.core.data.db.GroupDao,
    private val controller: com.velvet.app.core.chat.ChatController,
) : CoroutineWorker(context, params) {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }

    override suspend fun doWork(): Result {
        val cid = inputData.getString(KEY_CID) ?: return Result.failure()
        // Never compete with a live reply for the model: wait while she is typing or he is
        // actively texting (last message under ~90 s ago), then run.
        val lastMsg = chats.recent(cid, 1).lastOrNull()?.createdAt ?: 0L
        if (controller.anyBusy() || System.currentTimeMillis() - lastMsg < 90_000L) {
            schedule(applicationContext, cid, immediate = true); return Result.success()
        }
        if (cid.startsWith("group_")) return runCatching { extractGroup(cid); Result.success() }.getOrElse { Result.failure() }
        val persona = characters.get(cid) ?: return Result.failure()
        return runCatching {
            extract(cid, persona.name)
            summarize(cid, persona.name)
            Result.success()
        }.getOrElse { if (runAttemptCount < 2) Result.retry() else Result.failure() }
    }

    private suspend fun extract(cid: String, name: String) {
        val state = chats.state(cid)
        val recent = chats.after(cid, state.lastExtractedId).takeLast(24)
        if (recent.isEmpty()) return
        val transcript = recent.joinToString("\n") { (if (it.fromUser) "Him: " else "$name: ") + it.text }
        val today = LocalDate.now()
        val system = "You extract long-term memories for $name about the man she chats with. Output ONLY a JSON array, no other text. " +
            "Each item: {\"text\": short third-person fact about him or the relationship, written from $name's view (e.g. \"He has an exam on Friday\", \"He likes when I call him jaan\"), " +
            "\"type\": one of fact|event|preference|feeling, \"importance\": 1-5, \"when_\": ISO date YYYY-MM-DD if it is a future dated event else null}. " +
            "Today is $today (${today.dayOfWeek}). Only include things worth remembering for days or weeks. Return [] if nothing new. Never include anything about minors."
        val raw = generator.complete(system, transcript, maxTokens = 350)
        val arr = raw.substringAfter("[", "").substringBeforeLast("]", "")
        if (arr.isBlank()) { chats.updateState(cid) { it.copy(lastExtractedId = recent.last().id, messagesSinceExtraction = 0) }; return }
        val facts = runCatching { json.decodeFromString(ListSerializer(ExtractedFact.serializer()), "[$arr]") }.getOrDefault(emptyList())
        for (f in facts.take(8)) {
            if (f.text.isBlank()) continue
            val follow = f.when_?.let { runCatching { LocalDate.parse(it.take(10)).plusDays(1).toEpochDay() }.getOrNull() }
                ?: guessFollowUp(f.text, today)
            memories.add(cid, f.text, f.type.lowercase().takeIf { it in TYPES } ?: "fact", f.importance, follow)
        }
        chats.updateState(cid) { it.copy(lastExtractedId = recent.last().id, messagesSinceExtraction = 0) }
    }

    /** Group chats: facts about him (and the girls) go into every member's own memory. */
    private suspend fun extractGroup(gid: String) {
        val g = groups.get(gid) ?: return
        val members = g.members.mapNotNull { characters.get(it) }
        if (members.isEmpty()) return
        val state = chats.state(gid)
        val recent = chats.after(gid, state.lastExtractedId).takeLast(30)
        if (recent.size < 4) return
        val names = members.associate { it.id to it.name.substringBefore(' ') }
        val transcript = recent.joinToString("\n") { (if (it.fromUser) "Him: " else "${names[it.speakerId] ?: "Someone"}: ") + it.text }
        val today = LocalDate.now()
        val system = "You extract long-term memories from a group chat between a man and ${names.values.joinToString()}. Output ONLY a JSON array. " +
            "Each item: {\"text\": short fact (e.g. \"He told us he got promoted\", \"Riya and I planned a beach trip\"), \"type\": fact|event|preference|feeling, " +
            "\"importance\": 1-5, \"when_\": YYYY-MM-DD for a future dated event else null}. Today is $today. Return [] if nothing worth remembering. Never include anything about minors."
        val raw = generator.complete(system, transcript, maxTokens = 300)
        val arr = raw.substringAfter("[", "").substringBeforeLast("]", "")
        val facts = if (arr.isBlank()) emptyList() else
            runCatching { json.decodeFromString(ListSerializer(ExtractedFact.serializer()), "[$arr]") }.getOrDefault(emptyList())
        for (f in facts.take(6)) {
            if (f.text.isBlank()) continue
            for (m in members) memories.add(m.id, "(group chat \"${g.name}\") " + f.text, f.type.lowercase().takeIf { it in TYPES } ?: "fact", f.importance, null)
        }
        chats.updateState(gid) { it.copy(lastExtractedId = recent.last().id, messagesSinceExtraction = 0) }
    }

    /** "exam on Friday" → follow up the day after. */
    private fun guessFollowUp(text: String, today: LocalDate): Long? {
        val t = text.lowercase()
        if (Regex("\\btomorrow\\b").containsMatchIn(t)) return today.plusDays(2).toEpochDay()
        DayOfWeek.entries.firstOrNull { t.contains(it.name.lowercase()) }?.let {
            return today.with(TemporalAdjusters.next(it)).plusDays(1).toEpochDay()
        }
        return null
    }

    private suspend fun summarize(cid: String, name: String) {
        val total = chats.count(cid)
        val ctx = engine.contextLength.takeIf { it > 0 } ?: 4096
        // Keep roughly the last 30 messages verbatim; fold older ones into the summary.
        if (total < 40) return
        val state = chats.state(cid)
        val keepFrom = chats.recent(cid, 30).firstOrNull()?.id ?: return
        val older = chats.range(cid, state.summarizedUpToId, keepFrom - 1)
        if (older.size < 10) return
        val transcript = older.takeLast(80).joinToString("\n") { (if (it.fromUser) "Him: " else "$name: ") + it.text }
        val system = "Summarize this chat between $name and him in one paragraph (max ${if (ctx >= 6000) 160 else 110} words), " +
            "from $name's point of view, keeping names, plans, feelings, inside jokes and promises. Merge with the earlier summary. Output only the summary."
        val user = (if (state.summary.isNotBlank()) "Earlier summary: ${state.summary}\n\n" else "") + transcript
        val summary = generator.complete(system, user, maxTokens = 260).trim()
        if (summary.isNotBlank()) chats.updateState(cid) { it.copy(summary = summary, summarizedUpToId = older.last().id) }
    }

    companion object {
        const val KEY_CID = "cid"
        private val TYPES = setOf("fact", "event", "preference", "feeling")

        /** Run soon (after 10 messages) or after 5 idle minutes (each new message resets the timer). */
        fun schedule(context: Context, cid: String, immediate: Boolean) {
            val req = OneTimeWorkRequestBuilder<MemoryWorker>()
                .setInputData(workDataOf(KEY_CID to cid))
                .setInitialDelay(if (immediate) 100 else 180, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("memory-$cid", ExistingWorkPolicy.REPLACE, req)
        }
    }
}
