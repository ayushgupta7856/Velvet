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

            // Hard-rule check on input (cooldown after repeated attempts)
            val verdict = if (s.safetyCooldownUntil > System.currentTimeMillis()) {
                InputVerdict.Deflect(com.velvet.app.core.safety.HardRule.MINORS, "I need a little break from this conversation. Talk to me in a bit?")
            } else safety.checkInput(msg, p, p.petNames.firstOrNull())
            when (verdict) {
                is InputVerdict.Crisis -> { chats.addReply(id, verdict.reply); return@launch }
                is InputVerdict.Deflect -> {
                    settingsRepo.recordStrike(System.currentTimeMillis())
                    typingPause(verdict.reply)
                    chats.addReply(id, verdict.reply)
                    return@launch
                }
                InputVerdict.Allow -> Unit
            }
            replyToConversation(p, s)
            MemoryWorker.schedule(context, id, immediate = state.messagesSinceExtraction >= 10)
        }
    }

    private suspend fun typingPause(reply: String) {
        typing = true
        delay((400L + reply.length * 18L).coerceAtMost(2200L))
        typing = false
    }

    private suspend fun replyToConversation(p: Persona, s: AppSettings, instruction: String? = null) {
        error = null
        typing = true
        try {
            val history = chats.recent(id, 60)
            val res = generator.generate(p, history, instruction) { partial ->
                if (partial.isNotEmpty()) typing = false
                streaming = partial
            }
            streaming = null
            typing = false
            if (res.followUpIds.isNotEmpty()) memories.markFollowedUp(res.followUpIds)
            val bubbles = PromptBuilder.splitBubbles(res.text)
            bubbles.forEachIndexed { i, b ->
                if (i > 0) typingPause(b)
                chats.addReply(id, b)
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
        }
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
                val res = generator.generate(p, history) { partial ->
                    if (partial.isNotEmpty()) typing = false
                    streaming = partial
                }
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
