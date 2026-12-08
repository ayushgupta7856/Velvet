package com.velvet.app.core.llm

import com.velvet.app.core.data.db.MessageEntity
import com.velvet.app.core.data.model.Persona
import com.velvet.app.core.data.repo.CharacterRepository
import com.velvet.app.core.data.repo.ChatRepository
import com.velvet.app.core.data.repo.SettingsRepository
import com.velvet.app.core.memory.MemoryRepository
import com.velvet.app.core.relationship.RelationshipEngine
import com.velvet.app.core.safety.HardRule
import com.velvet.app.core.safety.OutputVerdict
import com.velvet.app.core.safety.SafetyGate
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

data class GenerationResult(
    val text: String,
    val followUpIds: List<Long>,
    val replacedBySafety: Boolean,
    /** Exact prompt text for this reply (assistant prefix + raw model output), stored with it. */
    val promptText: String? = null,
    /** The model's text before narration was removed (what streaming bubbles were cut from). */
    val rawVisible: String = text,
)

/**
 * Builds the prompt for a character, streams a reply from the on-device model, and runs the
 * output safety check (regenerate once with a steering note, then fall back to a deflection).
 */
@Singleton
class ReplyGenerator @Inject constructor(
    private val engine: LlmEngine,
    private val modelManager: ModelManager,
    private val chats: ChatRepository,
    private val memories: MemoryRepository,
    private val settingsRepo: SettingsRepository,
    private val characters: CharacterRepository,
    private val relationship: RelationshipEngine,
    private val safety: SafetyGate,
) {
    /** Where the time of the last reply went (shown in Settings → AI model → Performance). */
    val lastTiming = kotlinx.coroutines.flow.MutableStateFlow("")

    /** A prompt split for the engine: [stable] is repeated by the next prompt of this chat, [tail] is not. */
    data class Prompt(val stable: String, val tail: String, val followUps: List<Long>)

    /**
     * Picks the messages the model sees. The window start only moves in steps of [STEP]
     * messages, so for many turns in a row every prompt starts with exactly the same text
     * and the engine only has to read the newest messages.
     */
    suspend fun window(cid: String): List<MessageEntity> {
        val total = chats.count(cid)
        val start = if (total <= KEEP) 0 else ((total - KEEP) / STEP) * STEP
        return chats.recent(cid, (total - start).coerceAtLeast(1))
    }

    /** What an assistant message looked like in the prompt (exact text she "said"). */
    private fun assistantText(m: MessageEntity, prefix: String): String? = when {
        m.promptText != null -> m.promptText.ifEmpty { null }
        else -> prefix + m.text
    }

    /**
     * Builds the prompt. Layout: [system][history up to her last message] = stable,
     * then [private context note + his newest message(s)] = tail. The note (time, mood,
     * memories, what she last said) is always fresh and is never saved into the history.
     */
    suspend fun buildPrompt(
        p: Persona,
        history: List<MessageEntity>,
        extraNote: String? = null,
        maxTokens: Int,
    ): Prompt {
        val s = settingsRepo.current()
        val profile = settingsRepo.currentProfile()
        val system = PromptBuilder.systemPrompt(p, s, profile)
        val prefix = engine.assistantPrefix()
        val lastHer = history.indexOfLast { !it.fromUser }
        val older = if (lastHer >= 0) history.subList(0, lastHer + 1) else emptyList()
        val newest = if (lastHer >= 0) history.subList(lastHer + 1, history.size) else history

        // ---- stable part: system + history (her lines exactly as she said them) ----
        val turns = ArrayList<ChatTurn>()
        for (m in older) {
            val content = if (m.fromUser) m.text else assistantText(m, prefix) ?: continue
            val role = if (m.fromUser) Role.USER else Role.ASSISTANT
            if (turns.isNotEmpty() && turns.last().role == role) turns[turns.lastIndex] = ChatTurn(role, turns.last().content + "\n" + content)
            else turns.add(ChatTurn(role, content))
        }
        // Fit the context window (rare with the message window): drop the oldest turns.
        val ctx = engine.contextLength.takeIf { it > 0 } ?: 4096
        var budget = ctx - maxTokens - engine.countTokens(system) - 450
        var keepFrom = turns.size
        while (keepFrom > 0) {
            val cost = engine.countTokens(turns[keepFrom - 1].content) + 8
            if (budget - cost < 0) break
            budget -= cost
            keepFrom--
        }
        val kept = ArrayList(turns.subList(keepFrom, turns.size))
        if (kept.isNotEmpty() && kept.first().role != Role.USER) kept.add(0, ChatTurn(Role.USER, "(he opens the chat)"))

        // ---- tail: fresh private note + his newest message(s) ----
        val state = chats.state(p.id)
        val query = newest.joinToString("\n") { it.text }
        val retrieved = memories.retrieve(p.id, query.ifBlank { history.lastOrNull()?.text.orEmpty() })
        val others = if (s.charactersKnowEachOther) {
            chats.observeStates().first().filter { it.characterId != p.id && it.lastInteraction > 0 }
                .mapNotNull { characters.get(it.characterId)?.name }.take(6)
        } else emptyList()
        val herLast = history.lastOrNull { !it.fromUser }?.text
        val note = PromptBuilder.contextNote(relationship.promptBlock(p, state), retrieved.items, retrieved.followUps,
            state.summary, others, herLast, extraNote)
        val tailText = if (newest.isEmpty()) "[$note]" else "[$note]\n\n$query"

        val stableTurns = listOf(ChatTurn(Role.SYSTEM, system)) + kept
        val fullTurns = stableTurns + ChatTurn(Role.USER, tailText)
        val full = engine.formatPrompt(fullTurns, true)
        val stable = engine.formatPrompt(stableTurns, false)
        return if (full.startsWith(stable)) Prompt(stable, full.substring(stable.length), retrieved.followUps.map { it.id })
        else Prompt("", full, retrieved.followUps.map { it.id })
    }

    /**
     * Reads the chat into the model (and saves a checkpoint) without writing a reply, so his
     * next message only needs that message read. Runs when a chat is opened.
     */
    suspend fun prefill(p: Persona) {
        if (!modelManager.ensureLoaded()) return
        val history = window(p.id)
        if (history.isNotEmpty() && history.last().fromUser) return
        val s = settingsRepo.current()
        val pr = buildPrompt(p, history, null, s.maxReplyTokens)
        if (pr.stable.isEmpty()) return
        // Only the stable part is needed: an empty tail with one token keeps the API simple.
        engine.generate(" ", SamplingSettings(maxTokens = 0), stable = pr.stable, chatKey = p.id).collect { }
    }

    fun sampling(p: Persona, maxTokens: Int, tempOffset: Float) = SamplingSettings(
        // Small on-device models drift off topic when sampled too hot.
        temperature = (minOf(p.temperature, 0.8f) + tempOffset).coerceIn(0.2f, 1.2f),
        topP = 0.9f,
        minP = 0.1f,
        repeatPenalty = 1.08f,
        maxTokens = maxTokens,
    )

    /**
     * Generates a reply to the conversation as it is in the database (the last message is
     * usually his). [onPartial] receives the visible text while streaming.
     */
    suspend fun generate(
        p: Persona,
        history: List<MessageEntity>,
        instruction: String? = null,
        onPartial: (String) -> Unit = {},
    ): GenerationResult {
        val tLoad = System.currentTimeMillis()
        val wasLoaded = engine.isLoaded
        if (!modelManager.ensureLoaded()) throw LlmException("No AI model installed. Download one in Settings → Model.")
        val loadMs = System.currentTimeMillis() - tLoad
        val s = settingsRepo.current()
        var note: String? = instruction
        var lastFail: OutputVerdict.Fail? = null
        val prefix = engine.assistantPrefix()
        // Real texts are short, and every word costs time on a phone (~4 words/s on mid-range).
        val maxTokens = s.maxReplyTokens.coerceAtMost(if (instruction == null) 110 else 200)
        repeat(2) { attempt ->
            val tBuild = System.currentTimeMillis()
            val pr = buildPrompt(p, history, note, maxTokens)
            val buildMs = System.currentTimeMillis() - tBuild
            val tGen = System.currentTimeMillis()
            val sb = StringBuilder()
            engine.generate(pr.tail, sampling(p, maxTokens, s.temperatureOffset), stable = pr.stable, chatKey = p.id).collect { chunk ->
                sb.append(chunk)
                onPartial(PromptBuilder.visible(sb.toString(), p.name))
            }
            val st = engine.lastStats.value
            lastTiming.value = "Last reply: model ${if (wasLoaded) "already loaded" else "loaded in %.1f s".format(loadMs / 1000f)} · " +
                "memories+prompt %.1f s · read %d new tokens in %.1f s%s · wrote %d tokens in %.1f s".format(
                    buildMs / 1000f, st.promptTokens - st.reusedTokens, st.promptMs / 1000f,
                    if (st.fromCheckpoint) " (chat restored from checkpoint)" else "",
                    st.generated, (System.currentTimeMillis() - tGen - st.promptMs.toLong()) / 1000f)
            val text = PromptBuilder.stripNarration(PromptBuilder.clean(sb.toString(), p.name), p.name)
            val verdict = if (text.isBlank()) OutputVerdict.Fail(null, "empty") else safety.checkOutput(text)
            if (verdict is OutputVerdict.Ok) return GenerationResult(text, pr.followUps, false, prefix + text, PromptBuilder.clean(sb.toString(), p.name))
            lastFail = verdict as OutputVerdict.Fail
            note = listOfNotNull(instruction, safety.steeringNote(verdict)).joinToString(" ")
            if (attempt == 0) onPartial("")
        }
        val rule = lastFail?.rule ?: HardRule.HARM
        val fallback = if (lastFail?.rule == null) "Hmm, say that again? I got distracted thinking about you 😅"
        else safety.deflect(rule, p.petNames.firstOrNull())
        return GenerationResult(fallback, emptyList(), true)
    }

    /**
     * Group chat: [speaker] writes her next message in a chat with him and the other [members].
     * Her own past lines are "assistant" turns; everyone else's are "user" turns prefixed with a
     * name. [reactTo] names who she should answer (him or one of the girls).
     */
    suspend fun generateGroup(
        groupId: String,
        speaker: Persona,
        members: List<Persona>,
        history: List<MessageEntity>,
        reactTo: String? = null,
    ): String {
        if (!modelManager.ensureLoaded()) throw LlmException("No AI model installed. Download one in Settings → AI model.")
        val s = settingsRepo.current()
        val profile = settingsRepo.currentProfile()
        val me = speaker.name.substringBefore(' ')
        val him = profile.name.ifBlank { "Him" }
        val others = members.filter { it.id != speaker.id }
        val names = members.associate { it.id to it.name.substringBefore(' ') }
        val system = PromptBuilder.systemPrompt(speaker, s, profile) + "\n\n## Group chat\n" +
            "This is a GROUP CHAT with $him and your friends ${others.joinToString(" and ") { it.name.substringBefore(' ') }}. " +
            others.joinToString(" ") { "${it.name.substringBefore(' ')} is ${it.age}, ${it.occupation} in ${it.city} (${it.tagline})." } +
            " Chat like friends in a group: answer whoever spoke last, react to the girls by name, tease them, ask them questions " +
            "and share things about your own life. Write only your own next message as $me, short. Never write lines for anyone else and never start with a name."
        val prefix = engine.assistantPrefix()
        fun line(m: MessageEntity) = if (m.fromUser) "$him: ${m.text}" else "${names[m.speakerId] ?: "Someone"}: ${m.text}"
        val lastMine = history.indexOfLast { !it.fromUser && it.speakerId == speaker.id }
        val turns = ArrayList<ChatTurn>()
        for (m in history.subList(0, lastMine + 1)) {
            val mine = !m.fromUser && m.speakerId == speaker.id
            val role = if (mine) Role.ASSISTANT else Role.USER
            val text = if (mine) prefix + m.text else line(m)
            if (turns.isNotEmpty() && turns.last().role == role) turns[turns.lastIndex] = ChatTurn(role, turns.last().content + "\n" + text)
            else turns.add(ChatTurn(role, text))
        }
        if (turns.isNotEmpty() && turns.first().role != Role.USER) turns.add(0, ChatTurn(Role.USER, "(group chat starts)"))
        val newer = history.subList(lastMine + 1, history.size).joinToString("\n") { line(it) }
        val state = chats.state(speaker.id)
        // Her own private chat with him carries into the group (memories, summary, last thing said).
        val mem = memories.retrieve(speaker.id, newer.takeLast(400)).items.take(3).joinToString("; ") { it.text }
        val privateLast = chats.recent(speaker.id, 2).joinToString(" / ") { (if (it.fromUser) "he: " else "you: ") + it.text.take(80) }
        val note = "[Private context: ${relationship.promptBlock(speaker, state)}" +
            (if (mem.isNotBlank()) " You remember about $him: $mem." else "") +
            (if (state.summary.isNotBlank()) " Your private chats with him so far: ${state.summary.take(160)}." else "") +
            (if (privateLast.isNotBlank()) " Last in your private chat: $privateLast." else "") +
            (reactTo?.let { " Reply to $it now." } ?: "") + " Write only your message as $me.]"
        val stableTurns = listOf(ChatTurn(Role.SYSTEM, system)) + turns
        val full = engine.formatPrompt(stableTurns + ChatTurn(Role.USER, (if (newer.isBlank()) "" else newer + "\n\n") + note), true)
        val stable = engine.formatPrompt(stableTurns, false)
        val key = "${groupId}_${speaker.id}"
        val sb = StringBuilder()
        val maxTokens = s.maxReplyTokens.coerceAtMost(120)
        if (full.startsWith(stable)) {
            engine.generate(full.substring(stable.length), sampling(speaker, maxTokens, s.temperatureOffset), stable = stable, chatKey = key).collect { sb.append(it) }
        } else {
            engine.generate(full, sampling(speaker, maxTokens, s.temperatureOffset)).collect { sb.append(it) }
        }
        var text = PromptBuilder.clean(sb.toString(), me)
        (names.values + him).forEach { n -> Regex("\\n\\s*${Regex.escape(n)}\\s*:").find(text)?.let { text = text.substring(0, it.range.first).trim() } }
        text = PromptBuilder.stripNarration(text, me)
        val verdict = safety.checkOutput(text)
        return if (verdict is OutputVerdict.Fail && verdict.rule != null) safety.deflect(verdict.rule, speaker.petNames.firstOrNull()) else text
    }

    companion object {
        /** Messages always kept verbatim / how far the window start jumps at a time. */
        const val KEEP = 40
        const val STEP = 20
    }

    /** One-off completion used by background jobs (memory extraction, summaries). */
    suspend fun complete(system: String, user: String, maxTokens: Int = 300, temperature: Float = 0.3f): String {
        if (!modelManager.ensureLoaded()) throw LlmException("No model")
        val prompt = engine.formatPrompt(listOf(ChatTurn(Role.SYSTEM, system), ChatTurn(Role.USER, user)), true)
        val sb = StringBuilder()
        engine.generate(prompt, SamplingSettings(temperature = temperature, topP = 0.9f, minP = 0.05f,
            repeatPenalty = 1.05f, maxTokens = maxTokens)).collect { sb.append(it) }
        return PromptBuilder.clean(sb.toString(), "assistant")
    }
}
