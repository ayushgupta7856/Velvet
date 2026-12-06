package com.velvet.app.core.image

import android.content.Context
import com.velvet.app.core.data.model.Persona
import com.velvet.app.core.data.repo.ChatRepository
import com.velvet.app.core.data.repo.SettingsRepository
import com.velvet.app.core.relationship.Notifications
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.LocalTime
import javax.inject.Inject
import javax.inject.Singleton

/** Makes a photo in the background (survives leaving the chat) and posts it into the chat. */
@Singleton
class PhotoService @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engine: ImageEngine,
    private val chats: ChatRepository,
    private val settings: SettingsRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _errors = MutableStateFlow<Pair<String, String>?>(null)
    val errors: StateFlow<Pair<String, String>?> = _errors.asStateFlow()

    fun clearError() { _errors.value = null }

    /** Parses the model's "CAPTION: … / PHOTO: …" answer. */
    fun parse(reply: String, p: Persona): Pair<String, String> {
        val caption = Regex("(?im)^\\s*caption\\s*:\\s*(.+)$").find(reply)?.groupValues?.get(1)?.trim()
        val photo = Regex("(?im)^\\s*photo\\s*:\\s*(.+)$").find(reply)?.groupValues?.get(1)?.trim()
        val cap = caption ?: reply.lines().firstOrNull { it.isNotBlank() && !it.contains(":") }?.trim() ?: "📸"
        return cap to (photo ?: defaultScene(p))
    }

    fun defaultScene(p: Persona): String {
        val h = LocalTime.now().hour
        return when {
            h in p.schedule.workStart until p.schedule.workEnd -> "mirror selfie at work, ${p.occupation} outfit, smiling at camera"
            h >= 21 || h < 6 -> "selfie in bed at night, cozy, soft bedside lamp light, looking at camera"
            else -> "casual selfie at home, natural daylight, looking at camera, warm smile"
        }
    }

    fun send(p: Persona, caption: String, scene: String, regenerateSalt: Long = 0) {
        scope.launch {
            val s = settings.current()
            runCatching { engine.generate(p, scene, s.adultAllowed, regenerateSalt) }
                .onSuccess { file ->
                    chats.addImage(p.id, caption, file.absolutePath)
                    chats.updateState(p.id) { it.copy(unread = it.unread + 1, lastInteraction = System.currentTimeMillis()) }
                    Notifications.showMessage(context, p.id, p.name, "📷 Photo", s.discreetNotifications)
                }
                .onFailure { _errors.value = p.id to (it.message ?: "Photo failed") }
            engine.release()
        }
    }
}
