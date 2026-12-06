package com.velvet.app.core.voice

import android.media.AudioAttributes
import android.media.MediaPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

data class PlaybackState(val path: String? = null, val playing: Boolean = false, val progress: Float = 0f)

/** Plays one voice note at a time and exposes progress for the chat bubbles. */
@Singleton
class VoicePlayer @Inject constructor() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var player: MediaPlayer? = null
    private var ticker: Job? = null
    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    fun toggle(path: String) {
        val cur = _state.value
        if (cur.path == path && player != null) {
            val p = player!!
            if (p.isPlaying) { p.pause(); _state.value = cur.copy(playing = false) }
            else { p.start(); _state.value = cur.copy(playing = true); tick() }
        } else play(path)
    }

    fun play(path: String) {
        stop()
        val mp = MediaPlayer()
        runCatching {
            mp.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            mp.setDataSource(path)
            mp.prepare()
            mp.setOnCompletionListener { stop() }
            mp.start()
        }.onFailure { mp.release(); return }
        player = mp
        _state.value = PlaybackState(path, true, 0f)
        tick()
    }

    private fun tick() {
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive) {
                val p = player ?: break
                if (p.duration > 0) _state.value = _state.value.copy(progress = p.currentPosition.toFloat() / p.duration)
                delay(100)
            }
        }
    }

    fun stop() {
        ticker?.cancel()
        player?.let { runCatching { it.stop() }; it.release() }
        player = null
        _state.value = PlaybackState()
    }
}
