package com.velvet.app.core.chat

import android.content.Context
import com.velvet.app.core.data.db.MessageEntity
import com.velvet.app.core.data.model.Persona
import com.velvet.app.core.data.repo.AppSettings
import com.velvet.app.core.data.repo.CharacterRepository
import com.velvet.app.core.data.repo.ChatRepository
import com.velvet.app.core.data.repo.SettingsRepository
import com.velvet.app.core.image.ImageEngine
import com.velvet.app.core.image.PhotoRequest
import com.velvet.app.core.image.PhotoService
import com.velvet.app.core.llm.LlmEngine
import com.velvet.app.core.llm.LlmException
import com.velvet.app.core.llm.ModelManager
import com.velvet.app.core.llm.PromptBuilder
import com.velvet.app.core.llm.ReplyGenerator
import com.velvet.app.core.memory.MemoryRepository
import com.velvet.app.core.memory.MemoryWorker
import com.velvet.app.core.relationship.Notifications
import com.velvet.app.core.relationship.RelationshipEngine
import com.velvet.app.core.safety.HardRule
import com.velvet.app.core.safety.InputVerdict
import com.velvet.app.core.safety.SafetyGate
import com.velvet.app.core.voice.VoiceEngine
import com.velvet.app.core.voice.VoiceRequest
import com.velvet.app.core.voice.VoiceStyle
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

/** What a character is doing right now (shown in the chat header and list). */
data class ChatStatus(
    val typing: Boolean = false,
    val activity: String? = null,
    val error: String? = null,
    val notice: String? = null,
    val quickReplies: List<String> = emptyList(),
)

/**
 * Produces character replies independently of any screen: a reply that has started always
 * finishes, even if the user leaves the chat. Each character has her own queue, so messages
 * sent in a row are answered in order (several unanswered messages get one combined reply).
 */
@Singleton
class ChatController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val characters: CharacterRepository,
    private val chats: ChatRepository,
    private val memories: MemoryRepository,
    private val generator: ReplyGenerator,
    private val engine: LlmEngine,
    private val modelManager: ModelManager,
    private val settingsRepo: SettingsRepository,
    private val safety: SafetyGate,
    private val relationship: RelationshipEngine,
    private val voice: VoiceEngine,
    private val images: ImageEngine,
    private val photos: PhotoService,
) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private sealed interface Request {
        data class Reply(val text: String) : Request
        data class Regenerate(val messageId: Long) : Request
        data class Scenario(val index: Int) : Request
        data object Prefill : Request
    }

    private val queues = HashMap<String, Channel<Request>>()
    private val _status = MutableStateFlow<Map<String, ChatStatus>>(emptyMap())
    val status: StateFlow<Map<String, ChatStatus>> = _status.asStateFlow()

    /** Character whose chat is on screen (no notification / unread for her replies). */
    @Volatile var visibleChat: String? = null

    private fun set(cid: String, block: (ChatStatus) -> ChatStatus) =
        _status.update { it + (cid to block(it[cid] ?: ChatStatus())) }

    fun clearError(cid: String) = set(cid) { it.copy(error = null) }
    fun clearNotice(cid: String) = set(cid) { it.copy(notice = null) }

    // ---- keep the process alive while anything is being made (see ReplyService)
    private val active = java.util.concurrent.atomic.AtomicInteger(0)

    fun beginWork() { if (active.getAndIncrement() == 0) ReplyService.start(context) }
    fun endWork() { if (active.decrementAndGet() <= 0) { active.set(0); ReplyService.stop(context) } }

    /** Suspends until no chat has work waiting (used by the safety-net job). */
    suspend fun awaitIdle(maxMs: Long) {
        val end = System.currentTimeMillis() + maxMs
        while (anyBusy() && System.currentTimeMillis() < end) delay(2000)
    }

    /**
     * After the app was closed or killed mid-reply: his last message is still unanswered,
     * so answer it now (only fairly recent ones).
     */
    fun resumePending() {
        scope.launch {
            runCatching {
                val now = System.currentTimeMillis()
                for (st in chats.observeStates().first()) {
                    val p = characters.get(st.characterId) ?: continue
                    if (isBusy(p.id)) continue
                    val last = chats.recent(p.id, 1).lastOrNull() ?: continue
                    if (last.fromUser && now - last.createdAt < 6 * 3_600_000L) {
                        set(p.id) { it.copy(typing = true) }
                        enqueue(p.id, Request.Reply(last.text))
                    }
                }
            }
        }
    }

    @Synchronized
    private fun queue(cid: String): Channel<Request> = queues.getOrPut(cid) {
        Channel<Request>(Channel.UNLIMITED).also { ch -> scope.launch { worker(cid, ch) } }
    }

    /** Requests waiting or running per chat (prefill excluded). */
    private val inFlight = java.util.concurrent.ConcurrentHashMap<String, Int>()

    fun isBusy(cid: String) = (inFlight[cid] ?: 0) > 0
    fun anyBusy() = inFlight.values.any { it > 0 }

    /**
     * Queues work for a chat. Real work starts the keep-alive service right away (while the app
     * is still open, which Android requires) and schedules a safety-net job that finishes the
     * reply after a restart if Android kills the app anyway.
     */
    private suspend fun enqueue(cid: String, req: Request) {
        if (req !is Request.Prefill) {
            inFlight.merge(cid, 1, Int::plus)
            beginWork()
            ReplyResumeWorker.schedule(context)
        }
        queue(cid).send(req)
    }

    // ------------------------------------------------------------------ public API

    /** Saves his message immediately and queues her reply. */
    fun send(cid: String, text: String) {
        val msg = text.trim()
        if (msg.isEmpty()) return
        scope.launch {
            chats.addUser(cid, msg)
            chats.saveState(relationship.onUserMessage(chats.state(cid), msg))
            rememberQuickFacts(listOf(cid), msg)
            // She "sees" it straight away: typing shows at once, even if the model is still busy.
            set(cid) { it.copy(quickReplies = emptyList(), typing = true) }
            enqueue(cid, Request.Reply(msg))
        }
    }

    /** Instant memories from his message, saved for each of [cids] (several in a group chat). */
    fun rememberQuickFacts(cids: List<String>, msg: String) {
        val facts = com.velvet.app.core.memory.QuickFacts.extract(msg)
        if (facts.isEmpty()) return
        scope.launch {
            for (cid in cids) for (f in facts) runCatching { memories.add(cid, f.text, f.type, f.importance, f.followUpDay) }
        }
    }

    fun regenerate(cid: String, messageId: Long) { scope.launch { enqueue(cid, Request.Regenerate(messageId)) } }
    fun startScenario(cid: String, index: Int) { scope.launch { enqueue(cid, Request.Scenario(index)) } }

    /** Reads the chat into the model while he is typing, so the reply starts quickly. */
    fun prefill(cid: String) { scope.launch { enqueue(cid, Request.Prefill) } }

    fun editAndReply(cid: String, m: MessageEntity, newText: String) {
        scope.launch {
            chats.editText(m, newText.trim())
            chats.deleteAfter(cid, m.id)
            enqueue(cid, Request.Reply(newText.trim()))
        }
    }

    // ------------------------------------------------------------------ worker

    private suspend fun worker(cid: String, ch: Channel<Request>) {
        for (first in ch) {
            // Coalesce: several unanswered messages get one reply; prefill is skipped if real work is waiting.
            var req = first
            var taken = if (first is Request.Prefill) 0 else 1
            while (true) {
                val next = ch.tryReceive().getOrNull() ?: break
                if (next !is Request.Prefill) taken++
                req = when {
                    next is Request.Prefill -> req
                    req is Request.Prefill -> next
                    req is Request.Reply && next is Request.Reply -> next
                    else -> { process(cid, req); next }
                }
            }
            process(cid, req)
            if (taken > 0) {
                inFlight.merge(cid, -taken, Int::plus)
                repeat(taken) { endWork() }
            }
        }
    }

    private suspend fun process(cid: String, req: Request) {
        val p = characters.get(cid) ?: return
        try {
            when (req) {
                is Request.Prefill -> runCatching { generator.prefill(p) }
                is Request.Reply -> reply(p, req.text)
                is Request.Regenerate -> regenerateNow(p, req.messageId)
                is Request.Scenario -> scenario(p, req.index)
            }
        } catch (e: LlmException) {
            set(cid) { it.copy(error = e.message) }
        } catch (e: Exception) {
            set(cid) { it.copy(error = "Something went wrong: ${e.message}") }
        } finally {
            set(cid) { it.copy(typing = false, activity = null) }
        }
    }

    private suspend fun reply(p: Persona, msg: String) {
        val cid = p.id
        val s = settingsRepo.current()
        when (val verdict = safety.checkInput(msg, p, p.petNames.firstOrNull())) {
            is InputVerdict.Crisis -> { deliver(p, verdict.reply); return }
            is InputVerdict.Deflect -> { typingPause(cid, verdict.reply); deliver(p, verdict.reply); return }
            InputVerdict.Allow -> Unit
        }
        if (PhotoRequest.isRequest(msg)) {
            when {
                !images.isSupported() -> set(cid) { it.copy(notice = "Photos need a phone with 6 GB+ RAM and a newer processor.") }
                !images.isInstalled() -> set(cid) { it.copy(notice = "To get photos, download the Photo model in Settings → AI model.") }
                else -> { sendPhoto(p); return }
            }
        }
        val state = chats.state(cid)
        val voiceStyle = when {
            VoiceRequest.isRequest(msg) -> {
                if (!voice.isInstalled()) {
                    set(cid) { it.copy(notice = "To get voice notes, download the Voice model (130 MB) in Settings → AI model.") }
                    null
                } else VoiceStyle.fromText(msg, VoiceStyle.fromMood(state.mood))
            }
            s.spontaneousVoice && voice.isInstalled() && Random.nextFloat() < 0.08f && chats.count(cid) > 6 -> VoiceStyle.fromMood(state.mood)
            else -> null
        }
        answer(p, s, voiceStyle = voiceStyle)
        MemoryWorker.schedule(context, cid, immediate = state.messagesSinceExtraction >= 6)
    }

    private suspend fun answer(p: Persona, s: AppSettings, instruction: String? = null, voiceStyle: VoiceStyle? = null) {
        val cid = p.id
        set(cid) { it.copy(typing = true, error = null) }
        val voiceNote = voiceStyle?.let {
            "Your reply will be sent as a VOICE NOTE: write ONLY the exact words you say out loud, nothing else — " +
                "no descriptions of what you do or feel, no *actions*, no emojis. Sound like a real woman talking: " +
                "natural, with small fillers (umm, hmm, haha) and pauses written as \"...\" where they fit. ${it.instruction} " +
                "1-4 sentences. " + (if (voice.wantsDevanagari()) "If you speak Hindi or Hinglish, write it in Devanagari script." else "Write Hindi/Hinglish in Latin letters.")
        }
        if (voiceNote != null) set(cid) { it.copy(activity = "recording a voice note…") }
        val history = generator.window(cid)
        // Text replies arrive like real texting: a finished first sentence is sent while she keeps
        // typing the rest, so he sees something within seconds of her starting to write.
        val stream = if (voiceStyle == null) BubbleStream(p) else null
        val partials = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.CONFLATED)
        val poster = stream?.let { st -> scope.launch { for (vis in partials) st.offer(vis) } }
        val res = try {
            generator.generate(p, history, listOfNotNull(instruction, voiceNote).joinToString(" ").ifBlank { null },
                onPartial = { if (stream != null) partials.trySend(it) })
        } finally {
            partials.close()
            poster?.join()
        }
        if (res.followUpIds.isNotEmpty()) memories.markFollowedUp(res.followUpIds)
        if (stream != null && stream.posted.isNotEmpty()) {
            if (res.replacedBySafety) {
                stream.posted.forEach { chats.delete(it) }
            } else {
                stream.finish(res)
                notifyIfAway(p, res.text)
                if (s.quickReplies) suggestQuickReplies(p)
                return
            }
        }
        if (voiceStyle != null && !res.replacedBySafety) {
            val clip = voice.speak(p, res.text, voiceStyle, "${cid}_${System.currentTimeMillis()}.wav")
            chats.addVoice(cid, res.text, clip.path, clip.durationMs, promptText = res.promptText)
            notifyIfAway(p, "🎤 Voice message")
            return
        }
        set(cid) { it.copy(typing = false) }
        val bubbles = PromptBuilder.splitBubbles(res.text)
        bubbles.forEachIndexed { i, b ->
            if (i > 0) typingPause(cid, b)
            chats.addReply(cid, b, promptText = if (i == 0) res.promptText else "")
        }
        notifyIfAway(p, res.text)
        if (s.quickReplies) suggestQuickReplies(p)
    }

    /** Posts finished sentences of a reply while the rest is still being written (max 2 early bubbles). */
    private inner class BubbleStream(val p: Persona) {
        val posted = ArrayList<Long>()
        private var consumed = 0
        private var dead = false
        private val boundary = Regex("[.!?…]+[\"')\\]]*\\s+|\\n+")

        suspend fun offer(vis: String) {
            if (dead) return
            if (vis.length < consumed) { dead = true; return } // a retry restarted the text
            if (posted.size >= 2) return
            val rest = vis.substring(consumed)
            val m = boundary.findAll(rest).lastOrNull { it.range.last + 1 < rest.length } ?: return
            val seg = rest.substring(0, m.range.last + 1)
            if (seg.trim().length < 25) return
            val text = PromptBuilder.stripNarration(seg.trim(), p.name)
            consumed += seg.length
            if (text.isBlank() || safety.checkOutput(text) !is com.velvet.app.core.safety.OutputVerdict.Ok) return
            set(p.id) { it.copy(typing = true) }
            posted += chats.addReply(p.id, text, promptText = if (posted.isEmpty()) "" else "")
        }

        suspend fun finish(res: com.velvet.app.core.llm.GenerationResult) {
            // The whole reply is kept once (on the first bubble) for the model's history.
            chats.setPromptText(posted.first(), res.promptText)
            val rest = res.rawVisible.drop(consumed).trim()
            val text = if (rest.isEmpty()) "" else PromptBuilder.stripNarration(rest, p.name)
            set(p.id) { it.copy(typing = false) }
            if (text.isNotBlank()) {
                typingPause(p.id, text)
                chats.addReply(p.id, text, promptText = "")
            }
        }
    }

    private suspend fun sendPhoto(p: Persona) {
        val cid = p.id
        set(cid) { it.copy(activity = "choosing a photo…", error = null) }
        val instruction = "He asked for a photo of you and you are sending one right now. Answer with EXACTLY two lines and nothing else:\n" +
            "CAPTION: the short message you send with the photo, in character, flirty if it fits\n" +
            "PHOTO: comma-separated keywords describing the photo for the camera: what you are wearing (or not wearing, if he asked and you're okay with it), " +
            "pose, facial expression, where you are, lighting, camera angle (selfie / mirror selfie / taken by a friend). " +
            "Describe only yourself, an adult woman. Do not describe your face or hair colour."
        val res = generator.generate(p, generator.window(cid), instruction)
        val (caption, scene) = photos.parse(res.text, p)
        if (safety.checkInput(scene, p, null) is InputVerdict.Deflect) {
            deliver(p, safety.deflect(HardRule.MINORS, p.petNames.firstOrNull()))
            return
        }
        chats.addReply(cid, caption)
        photos.send(p, caption = "", scene = scene)
    }

    private suspend fun regenerateNow(p: Persona, messageId: Long) {
        val cid = p.id
        val m = chats.get(messageId) ?: return
        set(cid) { it.copy(typing = true, error = null) }
        val history = generator.window(cid).takeWhile { it.id < m.id }
        val res = generator.generate(p, history)
        chats.addAlternate(chats.get(m.id) ?: m, res.text)
    }

    private suspend fun scenario(p: Persona, index: Int) {
        val sc = p.scenarios.getOrNull(index) ?: return
        if (!modelManager.hasChatModel()) { chats.addReply(p.id, "*${sc.prompt}* " + p.greeting); return }
        answer(p, settingsRepo.current(), instruction = "Start this roleplay scenario now: \"${sc.title}\" — ${sc.prompt} " +
            "Open the scene in character with a short message, setting the mood.")
    }

    private suspend fun deliver(p: Persona, text: String) {
        chats.addReply(p.id, text)
        notifyIfAway(p, text)
    }

    private suspend fun typingPause(cid: String, reply: String) {
        set(cid) { it.copy(typing = true) }
        delay((400L + reply.length * 18L).coerceAtMost(2200L))
        set(cid) { it.copy(typing = false) }
    }

    /** Reply finished while he was elsewhere: unread badge + notification. */
    private suspend fun notifyIfAway(p: Persona, preview: String) {
        if (visibleChat == p.id) return
        chats.updateState(p.id) { it.copy(unread = it.unread + 1) }
        Notifications.showMessage(context, p.id, p.name, preview.take(80), settingsRepo.current().discreetNotifications)
    }

    private suspend fun suggestQuickReplies(p: Persona) {
        runCatching {
            val last = chats.recent(p.id, 6).joinToString("\n") { (if (it.fromUser) "Him: " else "${p.name}: ") + it.text }
            val raw = generator.complete(
                "Suggest 3 short replies (max 6 words each) he could send next. Output them one per line, no numbering.",
                last, maxTokens = 60, temperature = 0.7f,
            )
            val q = raw.lines().map { it.trim().trim('-', '•', '"', ' ') }.filter { it.isNotBlank() && it.length < 60 }.take(3)
            set(p.id) { it.copy(quickReplies = q) }
        }
    }

    fun stopAll() = engine.stop()
}
