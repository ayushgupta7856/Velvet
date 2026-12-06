package com.velvet.app.feature.chat

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.velvet.app.core.data.db.MessageEntity
import com.velvet.app.core.data.model.Persona
import com.velvet.app.core.data.repo.AppSettings
import com.velvet.app.core.data.repo.CharacterRepository
import com.velvet.app.core.data.repo.ChatRepository
import com.velvet.app.core.data.repo.SettingsRepository
import com.velvet.app.core.llm.LlmEngine
import com.velvet.app.core.llm.LlmException
import com.velvet.app.core.llm.ModelManager
import com.velvet.app.core.llm.PromptBuilder
import com.velvet.app.core.llm.ReplyGenerator
import com.velvet.app.core.memory.MemoryRepository
import com.velvet.app.core.memory.MemoryWorker
import com.velvet.app.core.relationship.Availability
import com.velvet.app.core.relationship.RelationshipEngine
import com.velvet.app.core.safety.InputVerdict
import com.velvet.app.core.safety.SafetyGate
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import com.velvet.app.core.voice.VoiceEngine
import com.velvet.app.core.voice.VoicePlayer
import com.velvet.app.core.voice.VoiceRequest
import com.velvet.app.core.voice.VoiceStyle
import kotlin.random.Random
import com.velvet.app.core.image.ImageEngine
import com.velvet.app.core.image.PhotoRequest
import com.velvet.app.core.image.PhotoService
import javax.inject.Inject

@HiltViewModel
class ChatViewModel @Inject constructor(
    handle: SavedStateHandle,
    @ApplicationContext private val context: Context,
    private val characters: CharacterRepository,
    private val chats: ChatRepository,
    private val memories: MemoryRepository,
    private val generator: ReplyGenerator,
    private val engine: LlmEngine,
    private val modelManager: ModelManager,
    private val settingsRepo: SettingsRepository,
    private val safety: SafetyGate,
    val relationship: RelationshipEngine,
    private val voice: VoiceEngine,
    val player: VoicePlayer,
    private val images: ImageEngine,
    private val photos: PhotoService,
) : ViewModel() {

    val id: String = checkNotNull(handle["id"])
    private val scenarioIndex: Int = handle["scenario"] ?: -1

    var persona by mutableStateOf<Persona?>(null)
        private set
    val messages: StateFlow<List<MessageEntity>> = chats.observeMessages(id)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val settings: StateFlow<AppSettings?> = settingsRepo.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val engineState = engine.state
    val thermalWarning = modelManager.thermalWarning

    /** Text of the reply being generated (null when idle). */
    var streaming by mutableStateOf<String?>(null)
        private set
    var typing by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var noModel by mutableStateOf(false)
        private set
    var quickReplies by mutableStateOf<List<String>>(emptyList())
        private set
    /** "recording a voice note…", "taking a photo…" while media is produced. */
    var activity by mutableStateOf<String?>(null)
        private set
    var notice by mutableStateOf<String?>(null)
    val photoProgress = images.progress
    val photoErrors = photos.errors

    private var job: Job? = null
    val busy: Boolean get() = job?.isActive == true

    init {
        viewModelScope.launch {
            val p = characters.get(id) ?: return@launch
            persona = p
            chats.markRead(id)
            chats.saveState(relationship.onOpen(p, chats.state(id)))
            noModel = !modelManager.hasChatModel()
            if (chats.count(id) == 0) {
                if (scenarioIndex >= 0 && scenarioIndex < p.scenarios.size) startScenario(scenarioIndex)
                else chats.addReply(id, p.greeting)
            } else if (scenarioIndex >= 0 && scenarioIndex < p.scenarios.size) {
                startScenario(scenarioIndex)
            }
            // Warm the model up so the first reply is fast.
            if (!noModel) launch { modelManager.ensureLoaded() }
        }
    }

    fun availability(): Availability? = persona?.let { relationship.availability(it) }

    fun send(text: String) {
        val p = persona ?: return
        val msg = text.trim()
        if (msg.isEmpty() || busy) return
        quickReplies = emptyList()
        job = viewModelScope.launch {
            val s = settingsRepo.current()
            chats.addUser(id, msg)
            val state = relationship.onUserMessage(chats.state(id), msg)
            chats.saveState(state)

            // Only the few hard limits are checked; everything else goes straight to the model.
            val verdict = safety.checkInput(msg, p, p.petNames.firstOrNull())
            when (verdict) {
                is InputVerdict.Crisis -> { chats.addReply(id, verdict.reply); return@launch }
                is InputVerdict.Deflect -> {
                    typingPause(verdict.reply)
                    chats.addReply(id, verdict.reply)
                    return@launch
                }
                InputVerdict.Allow -> Unit
            }
            if (PhotoRequest.isRequest(msg)) {
                when {
                    !images.isSupported() -> notice = "Photos need a phone with 6 GB+ RAM and a newer processor."
                    !images.isInstalled() -> notice = "To get photos, download the photo model in Settings → AI model."
                    else -> { sendPhoto(p, s); return@launch }
                }
            }
            val voiceStyle = when {
                VoiceRequest.isRequest(msg) -> {
                    if (!voice.isInstalled()) {
                        notice = "To get voice notes, download the voice model in Settings → AI model."
                        null
                    } else VoiceStyle.fromText(msg, VoiceStyle.fromMood(state.mood))
                }
                s.spontaneousVoice && voice.isInstalled() && Random.nextFloat() < 0.08f && chats.count(id) > 6 ->
                    VoiceStyle.fromMood(state.mood)
                else -> null
            }
            replyToConversation(p, s, voiceStyle = voiceStyle)
            MemoryWorker.schedule(context, id, immediate = state.messagesSinceExtraction >= 10)
        }
    }

    private suspend fun typingPause(reply: String) {
        typing = true
        delay((400L + reply.length * 18L).coerceAtMost(2200L))
        typing = false
    }

    private suspend fun replyToConversation(
        p: Persona,
        s: AppSettings,
        instruction: String? = null,
        voiceStyle: VoiceStyle? = null,
    ) {
        error = null
        typing = true
        try {
            val history = chats.recent(id, 60)
            val voiceNote = voiceStyle?.let {
                "Your reply will be sent as a VOICE NOTE, so write exactly what you say out loud, like a real woman " +
                    "recording a voice message: natural, unscripted, with little hesitations (umm, mmm), pauses (...), " +
                    "breaths and small laughs where they fit. ${it.instruction} No emojis, no *actions* except sounds " +
                    "like *giggles*, *moans*, *sighs*. 1-4 sentences. If you speak Hindi or Hinglish, write it in Devanagari script."
            }
            if (voiceNote != null) activity = "recording a voice note…"
            // Like a real person texting: show "typing…" until the whole message is ready.
            val res = generator.generate(p, history, listOfNotNull(instruction, voiceNote).joinToString(" ").ifBlank { null })
            streaming = null
            typing = false
            if (res.followUpIds.isNotEmpty()) memories.markFollowedUp(res.followUpIds)
            if (voiceStyle != null && !res.replacedBySafety) {
                val clip = voice.speak(p, res.text, voiceStyle, "${id}_${System.currentTimeMillis()}.wav")
                activity = null
                chats.addVoice(id, res.text, clip.path, clip.durationMs, promptText = res.promptText)
                return
            }
            activity = null
            val bubbles = PromptBuilder.splitBubbles(res.text)
            bubbles.forEachIndexed { i, b ->
                if (i > 0) typingPause(b)
                // The first bubble carries the exact model output for the next prompt; the rest are skipped.
                chats.addReply(id, b, promptText = if (i == 0) res.promptText else "")
            }
            if (s.quickReplies) suggestQuickReplies(p)
        } catch (e: CancellationException) {
            streaming?.takeIf { it.isNotBlank() }?.let { chats.addReply(id, it) }
            throw e
        } catch (e: LlmException) {
            error = e.message
            noModel = !modelManager.hasChatModel()
        } catch (e: Exception) {
            error = "Something went wrong: ${e.message}"
        } finally {
            streaming = null
            typing = false
            activity = null
        }
    }

    /** Asks the model what photo she sends (caption + scene), then renders it on-device. */
    private suspend fun sendPhoto(p: Persona, s: AppSettings) {
        error = null
        activity = "choosing a photo…"
        try {
            val history = chats.recent(id, 40)
            val instruction = "He asked for a photo of you and you are sending one right now. Answer with EXACTLY two lines and nothing else:\n" +
                "CAPTION: the short message you send with the photo, in character, flirty if it fits\n" +
                "PHOTO: comma-separated keywords describing the photo for the camera: what you are wearing (or not wearing, if he asked and you're okay with it), " +
                "pose, facial expression, where you are, lighting, camera angle (selfie / mirror selfie / taken by a friend). " +
                "Describe only yourself, an adult woman. Do not describe your face or hair colour."
            val res = generator.generate(p, history, instruction) { }
            val (caption, scene) = photos.parse(res.text, p)
            if (safety.checkInput(scene, p, null) is InputVerdict.Deflect) {
                chats.addReply(id, safety.deflect(com.velvet.app.core.safety.HardRule.MINORS, p.petNames.firstOrNull()))
                return
            }
            chats.addReply(id, caption, promptText = res.promptText)
            photos.send(p, caption = "", scene = scene)
        } catch (e: LlmException) {
            error = e.message
        } finally {
            activity = null
        }
    }

    fun dismissPhotoError() = photos.clearError()

    /** Long-press → "Hear her say it": speaks an existing text message in her voice. */
    fun playAsVoice(m: MessageEntity) {
        val p = persona ?: return
        if (!voice.isInstalled()) { notice = "Download the voice model in Settings → AI model first."; return }
        viewModelScope.launch {
            activity = "recording a voice note…"
            try {
                val style = VoiceStyle.fromMood(chats.state(id).mood)
                val clip = voice.speak(p, m.text, style, "replay_${m.id}.wav")
                player.play(clip.path)
            } catch (e: Exception) {
                error = "Voice failed: ${e.message}"
            } finally { activity = null }
        }
    }

    fun dismissNotice() { notice = null }

    override fun onCleared() {
        player.stop()
        super.onCleared()
    }

    fun stop() {
        engine.stop()
        job?.cancel()
    }

    /** Re-generates the given character message as a new alternate (keeps up to 3). */
    fun regenerate(m: MessageEntity) {
        val p = persona ?: return
        if (m.fromUser || busy) return
        job = viewModelScope.launch {
            error = null
            typing = true
            try {
                val history = chats.recent(id, 60).takeWhile { it.id < m.id }
                val res = generator.generate(p, history)
                chats.addAlternate(chats.get(m.id) ?: m, res.text)
            } catch (e: LlmException) {
                error = e.message
            } finally {
                streaming = null
                typing = false
            }
        }
    }

    fun showAlternate(m: MessageEntity, delta: Int) = viewModelScope.launch {
        chats.selectAlternate(m, m.selectedAlternate + delta)
    }

    fun alternates(m: MessageEntity) = chats.alternates(m)

    /** Editing a user message removes everything after it and regenerates the reply. */
    fun editUserMessage(m: MessageEntity, newText: String) {
        val p = persona ?: return
        if (!m.fromUser || busy || newText.isBlank()) return
        job = viewModelScope.launch {
            chats.editText(m, newText.trim())
            chats.deleteAfter(id, m.id)
            val v = safety.checkInput(newText, p, p.petNames.firstOrNull())
            if (v is InputVerdict.Allow) replyToConversation(p, settingsRepo.current())
            else chats.addReply(id, if (v is InputVerdict.Crisis) v.reply else (v as InputVerdict.Deflect).reply)
        }
    }

    fun delete(m: MessageEntity) = viewModelScope.launch { chats.delete(m.id) }

    fun remember(m: MessageEntity) = viewModelScope.launch {
        val who = if (m.fromUser) "He said: " else "I told him: "
        memories.add(id, who + m.text.take(240), type = "fact", importance = 4, pinned = true)
    }

    fun clearChat(keepMemories: Boolean) = viewModelScope.launch {
        stop()
        chats.clearChat(id, keepMemories)
        engine.resetCache()
        persona?.let { chats.addReply(id, it.greeting) }
    }

    fun dismissError() { error = null }
    fun dismissThermal() { modelManager.dismissThermalWarning() }

    private fun startScenario(i: Int) {
        val p = persona ?: return
        val sc = p.scenarios[i]
        job = viewModelScope.launch {
            val s = settingsRepo.current()
            if (!modelManager.hasChatModel()) {
                chats.addReply(id, "*${sc.prompt}* " + p.greeting)
                return@launch
            }
            replyToConversation(p, s, instruction = "Start this roleplay scenario now: \"${sc.title}\" — ${sc.prompt} " +
                "Open the scene in character with a short message, setting the mood.")
        }
    }

    private suspend fun suggestQuickReplies(p: Persona) {
        runCatching {
            val last = chats.recent(id, 6).joinToString("\n") { (if (it.fromUser) "Him: " else "${p.name}: ") + it.text }
            val raw = generator.complete(
                "Suggest 3 short replies (max 6 words each) he could send next. Output them one per line, no numbering.",
                last, maxTokens = 60, temperature = 0.7f,
            )
            quickReplies = raw.lines().map { it.trim().trim('-', '•', '"', ' ') }.filter { it.isNotBlank() && it.length < 60 }.take(3)
        }
    }
}
