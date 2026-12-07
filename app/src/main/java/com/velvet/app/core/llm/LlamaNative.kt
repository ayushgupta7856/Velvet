package com.velvet.app.core.llm

/** Called from native code for every decoded UTF-8 chunk. Return false to stop generation. */
fun interface TokenCallback {
    fun onToken(bytes: ByteArray): Boolean
}

/** Raw JNI surface of libvelvet_llama.so. Use [LlamaCppEngine] instead of calling this directly. */
object LlamaNative {
    @Volatile private var loaded = false

    @Synchronized
    fun ensureLoaded(nativeLibDir: String) {
        if (loaded) return
        System.loadLibrary("velvet_llama")
        nativeInit(nativeLibDir)
        loaded = true
    }

    external fun nativeInit(libDir: String)
    external fun nativeSystemInfo(): String
    external fun nativeLoad(path: String, nCtx: Int, nThreads: Int, embedding: Boolean, nThreadsBatch: Int = 0): Long
    external fun nativeFree(handle: Long)
    external fun nativeContextSize(handle: Long): Int
    external fun nativeTokenCount(handle: Long, text: ByteArray): Int
    external fun nativeApplyTemplate(handle: Long, roles: Array<ByteArray>, contents: Array<ByteArray>, addAssistant: Boolean): ByteArray?
    external fun nativeAssistantPrefix(handle: Long): ByteArray
    external fun nativeStop(handle: Long)
    external fun nativeClearCache(handle: Long)
    external fun nativeGenerate(
        handle: Long,
        stable: ByteArray,
        prompt: ByteArray,
        temperature: Float,
        topP: Float,
        minP: Float,
        repeatPenalty: Float,
        repeatLastN: Int,
        maxTokens: Int,
        callback: TokenCallback,
    ): Int
    external fun nativeStats(handle: Long): FloatArray
    external fun nativeSaveCheckpoint(handle: Long, path: String): Boolean
    external fun nativeLoadCheckpoint(handle: Long, path: String): Boolean
    external fun nativeEmbed(handle: Long, text: ByteArray): FloatArray
}
