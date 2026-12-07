package com.velvet.app.core.llm

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton

/** Creates a dedicated single thread: llama contexts are not thread-safe. */
internal fun newLlamaDispatcher(name: String): CoroutineDispatcher =
    Executors.newSingleThreadExecutor { r -> Thread(r, name) }.asCoroutineDispatcher()

/** Chat model backed by llama.cpp through JNI. Fully offline. */
@Singleton
class LlamaCppEngine @Inject constructor(
    @ApplicationContext private val context: Context,
) : LlmEngine {

    private val dispatcher = newLlamaDispatcher("llama-chat")
    private val mutex = Mutex()
    @Volatile private var handle: Long = 0L
    private var loadedPath: String? = null

    private val _state = MutableStateFlow<EngineState>(EngineState.Unloaded)
    override val state: StateFlow<EngineState> = _state.asStateFlow()
    private val _stats = MutableStateFlow(GenerationStats())
    override val lastStats: StateFlow<GenerationStats> = _stats.asStateFlow()

    override val isLoaded: Boolean get() = handle != 0L
    override val contextLength: Int
        get() = (state.value as? EngineState.Ready)?.contextLength ?: 0

    private fun ensureNative() = LlamaNative.ensureLoaded(context.applicationInfo.nativeLibraryDir)

    override suspend fun load(config: LoadConfig): Unit = mutex.withLock {
        withContext(dispatcher) {
            if (handle != 0L && loadedPath == config.path && contextLength == config.contextLength) return@withContext
            if (!File(config.path).exists()) {
                _state.value = EngineState.Failed("Model file not found")
                throw LlmException("Model file not found: ${config.path}")
            }
            _state.value = EngineState.Loading
            ensureNative()
            if (handle != 0L) {
                LlamaNative.nativeFree(handle)
                handle = 0L
            }
            ckptKey = null
            val h = LlamaNative.nativeLoad(config.path, config.contextLength, config.threads, false, config.batchThreads)
            if (h == 0L) {
                _state.value = EngineState.Failed("Could not load the model (file damaged or not enough memory)")
                throw LlmException("nativeLoad failed")
            }
            handle = h
            loadedPath = config.path
            _state.value = EngineState.Ready(config.path, LlamaNative.nativeContextSize(h))
            Log.i(TAG, "Loaded ${config.path} ctx=${config.contextLength} threads=${config.threads}")
            Unit
        }
    }

    override suspend fun unload(): Unit = mutex.withLock {
        withContext(dispatcher) {
            if (handle != 0L) {
                ckptKey?.let { runCatching { LlamaNative.nativeSaveCheckpoint(handle, ckptFile(it).absolutePath) } }
                LlamaNative.nativeFree(handle)
                handle = 0L
                loadedPath = null
            }
            ckptKey = null
            _state.value = EngineState.Unloaded
        }
    }

    override suspend fun formatPrompt(turns: List<ChatTurn>, addAssistantPrefix: Boolean): String =
        withContext(dispatcher) {
            val h = requireHandle()
            val roles = turns.map { it.role.wire.toByteArray() }.toTypedArray()
            val contents = turns.map { it.content.toByteArray() }.toTypedArray()
            val bytes = LlamaNative.nativeApplyTemplate(h, roles, contents, addAssistantPrefix)
                ?: throw LlmException("Chat template failed")
            String(bytes, Charsets.UTF_8)
        }

    override suspend fun countTokens(text: String): Int = withContext(dispatcher) {
        if (handle == 0L) text.length / 4 else LlamaNative.nativeTokenCount(handle, text.toByteArray())
    }

    override suspend fun assistantPrefix(): String = withContext(dispatcher) {
        if (handle == 0L) "" else String(LlamaNative.nativeAssistantPrefix(handle), Charsets.UTF_8)
    }

    /** Chat whose checkpoint is currently in the engine's memory. */
    private var ckptKey: String? = null

    private fun ckptFile(key: String): File {
        val model = File(loadedPath ?: "m").nameWithoutExtension.take(40)
        val dir = File(context.filesDir, "chatstate").apply { mkdirs() }
        return File(dir, "${model}_${key.replace(Regex("[^A-Za-z0-9_-]"), "_")}.bin")
    }

    override fun generate(prompt: String, sampling: SamplingSettings, stable: String, chatKey: String?): Flow<String> = callbackFlow {
        val h = requireHandle()
        var cancelled = false
        if (chatKey != null && stable.isNotEmpty() && chatKey != ckptKey) {
            // Switching chats: park the current chat's state on disk, bring the other one back
            // (a missing file just means that chat is read in full once).
            ckptKey?.let { runCatching { LlamaNative.nativeSaveCheckpoint(h, ckptFile(it).absolutePath) } }
            LlamaNative.nativeLoadCheckpoint(h, ckptFile(chatKey).absolutePath)
            ckptKey = chatKey
        }
        val rc = LlamaNative.nativeGenerate(
            h, (if (chatKey != null) stable else "").toByteArray(), prompt.toByteArray(),
            sampling.temperature, sampling.topP, sampling.minP,
            sampling.repeatPenalty, sampling.repeatLastN, sampling.maxTokens,
        ) { bytes ->
            if (cancelled) return@nativeGenerate false
            val r = trySend(String(bytes, Charsets.UTF_8))
            if (r.isClosed) cancelled = true
            !cancelled
        }
        val s = LlamaNative.nativeStats(h)
        _stats.value = GenerationStats(s[0], s[1], s[2].toInt(), s[3].toInt(), s[4].toInt(), s.getOrElse(5) { 0f }, s.getOrElse(6) { 0f }.toInt(), s.getOrElse(7) { 0f } > 0f)

        when {
            rc == -3 -> close(LlmException("Prompt too long for the context window"))
            rc < 0 -> close(LlmException("Generation failed ($rc)"))
            else -> close()
        }
        awaitClose { cancelled = true; LlamaNative.nativeStop(h) }
    }.buffer(Channel.UNLIMITED).flowOn(dispatcher)

    override suspend fun hasCheckpoint(chatKey: String): Boolean = withContext(dispatcher) {
        handle != 0L && (chatKey == ckptKey || ckptFile(chatKey).exists())
    }

    override suspend fun saveCheckpoint(): Unit = withContext(dispatcher) {
        val h = handle
        val k = ckptKey
        if (h != 0L && k != null) runCatching { LlamaNative.nativeSaveCheckpoint(h, ckptFile(k).absolutePath) }
    }

    override fun stop() {
        val h = handle
        if (h != 0L) LlamaNative.nativeStop(h)
    }

    override suspend fun resetCache(): Unit = withContext(dispatcher) {
        if (handle != 0L) LlamaNative.nativeClearCache(handle)
        ckptKey?.let { ckptFile(it).delete() }
        ckptKey = null
    }

    private fun requireHandle(): Long {
        val h = handle
        if (h == 0L) throw LlmException("Model not loaded")
        return h
    }

    companion object { private const val TAG = "LlamaCppEngine" }
}
