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
import kotlinx.coroutines.flow.map
import com.velvet.app.core.chat.ChatController
import com.velvet.app.core.chat.ChatStatus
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
    private val characters: CharacterRepository,
    private val chats: ChatRepository,
    private val memories: MemoryRepository,
    private val engine: LlmEngine,
    private val modelManager: ModelManager,
    private val settingsRepo: SettingsRepository,
    val relationship: RelationshipEngine,
    private val voice: VoiceEngine,
    val player: VoicePlayer,
    private val images: ImageEngine,
    private val photos: PhotoService,
    private val controller: ChatController,
) : ViewModel() {

    val id: String = checkNotNull(handle["id"])
    private val scenarioIndex: Int = handle["scenario"] ?: -1

    var persona by mutableStateOf<Persona?>(null)
        private set
    val messages: StateFlow<List<MessageEntity>> = chats.observeMessages(id)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val settings: StateFlow<AppSettings?> = settingsRepo.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    /** Typing / activity / errors come from the app-wide controller, so they survive leaving the chat. */
    val status: StateFlow<ChatStatus> = controller.status.map { it[id] ?: ChatStatus() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, ChatStatus())
    val engineState = engine.state
    val thermalWarning = modelManager.thermalWarning
    val photoProgress = images.progress
    val photoErrors = photos.errors

    var noModel by mutableStateOf(false)
        private set
    var localNotice by mutableStateOf<String?>(null)
    var localError by mutableStateOf<String?>(null)

    init {
        controller.visibleChat = id
        viewModelScope.launch {
            val p = characters.get(id) ?: return@launch
            persona = p
            chats.markRead(id)
            chats.saveState(relationship.onOpen(p, chats.state(id)))
            noModel = !modelManager.hasChatModel()
            if (chats.count(id) == 0) {
                if (scenarioIndex >= 0 && scenarioIndex < p.scenarios.size) controller.startScenario(id, scenarioIndex)
                else chats.addReply(id, p.greeting)
            } else if (scenarioIndex >= 0 && scenarioIndex < p.scenarios.size) {
                controller.startScenario(id, scenarioIndex)
            }
            // Load the model and read the chat now, so his first message gets a quick reply.
            if (!noModel) controller.prefill(id)
        }
    }

    private var lastActive = 0L
    fun availability(): Availability? = persona?.let { relationship.availability(it, lastActiveAt = maxOf(lastActive, messages.value.lastOrNull { m -> m.fromUser }?.createdAt ?: 0L)) }

    fun send(text: String) = controller.send(id, text)

    fun dismissPhotoError() = photos.clearError()

    /** Long-press → "Hear her say it": speaks an existing text message in her voice. */
    fun playAsVoice(m: MessageEntity) {
        val p = persona ?: return
        if (!voice.isInstalled()) { localNotice = "Download the Voice model in Settings → AI model first."; return }
        viewModelScope.launch {
            try {
                val style = VoiceStyle.fromMood(chats.state(id).mood)
                val clip = voice.speak(p, m.text, style, "replay_${m.id}.wav")
                player.play(clip.path)
            } catch (e: Exception) {
                localError = "Voice failed: ${e.message}"
            }
        }
    }

    fun dismissNotice() { localNotice = null; controller.clearNotice(id) }
    fun dismissError() { localError = null; controller.clearError(id) }
    fun dismissThermal() { modelManager.dismissThermalWarning() }

    override fun onCleared() {
        if (controller.visibleChat == id) controller.visibleChat = null
        player.stop()
        super.onCleared()
    }

    fun onVisible(visible: Boolean) {
        controller.visibleChat = if (visible) id else controller.visibleChat.takeIf { it != id }
        if (visible) viewModelScope.launch { chats.markRead(id) }
    }

    fun regenerate(m: MessageEntity) { if (!m.fromUser) controller.regenerate(id, m.id) }

    fun showAlternate(m: MessageEntity, delta: Int) = viewModelScope.launch {
        chats.selectAlternate(m, m.selectedAlternate + delta)
    }

    fun alternates(m: MessageEntity) = chats.alternates(m)

    /** Editing a user message removes everything after it and regenerates the reply. */
    fun editUserMessage(m: MessageEntity, newText: String) {
        if (m.fromUser && newText.isNotBlank()) controller.editAndReply(id, m, newText)
    }

    fun delete(m: MessageEntity) = viewModelScope.launch { chats.delete(m.id) }

    fun remember(m: MessageEntity) = viewModelScope.launch {
        val who = if (m.fromUser) "He said: " else "I told him: "
        memories.add(id, who + m.text.take(240), type = "fact", importance = 4, pinned = true)
    }

    fun clearChat(keepMemories: Boolean) = viewModelScope.launch {
        chats.clearChat(id, keepMemories)
        engine.resetCache()
        persona?.let { chats.addReply(id, it.greeting) }
    }
}
