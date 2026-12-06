package com.velvet.app.core.memory

import android.content.Context
import com.velvet.app.core.data.repo.SettingsRepository
import com.velvet.app.core.llm.LlamaNative
import com.velvet.app.core.llm.newLlamaDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.sqrt

/**
 * Text embeddings for memory search. Uses a small GGUF embedding model through llama.cpp
 * when one is installed; otherwise a deterministic hashing embedder (works offline with no
 * download, lower quality). Vectors carry a tag so the two kinds are never compared.
 */
@Singleton
class Embedder @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsRepository,
) {
    private val dispatcher = newLlamaDispatcher("llama-embed")
    private val mutex = Mutex()
    private var handle = 0L
    private var loadedPath = ""

    suspend fun embed(text: String): FloatArray = mutex.withLock {
        val path = settings.current().embedModelPath
        if (path.isNotBlank() && File(path).exists()) {
            val v = withContext(dispatcher) {
                if (handle == 0L || loadedPath != path) {
                    LlamaNative.ensureLoaded(context.applicationInfo.nativeLibraryDir)
                    if (handle != 0L) LlamaNative.nativeFree(handle)
                    handle = LlamaNative.nativeLoad(path, 512, 2, true)
                    loadedPath = path
                }
                if (handle != 0L) LlamaNative.nativeEmbed(handle, text.toByteArray()) else FloatArray(0)
            }
            if (v.isNotEmpty()) return@withLock floatArrayOf(MODEL_TAG) + v
        }
        floatArrayOf(HASH_TAG) + hashEmbed(text)
    }

    suspend fun release() = mutex.withLock {
        withContext(dispatcher) {
            if (handle != 0L) LlamaNative.nativeFree(handle)
            handle = 0L
        }
    }

    companion object {
        const val MODEL_TAG = 1f
        const val HASH_TAG = 2f
        private const val DIM = 384

        fun hashEmbed(text: String): FloatArray {
            val v = FloatArray(DIM)
            val words = text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 1 && it !in STOP }
            fun add(token: String, w: Float) {
                val h = token.hashCode()
                val idx = Math.floorMod(h, DIM)
                v[idx] += if ((h ushr 31) == 0) w else -w
            }
            words.forEach { add(it, 1f); if (it.length > 4) add(it.take(4), 0.5f) }
            words.zipWithNext().forEach { (a, b) -> add("$a $b", 0.7f) }
            val n = sqrt(v.fold(0f) { s, x -> s + x * x })
            if (n > 0) for (i in v.indices) v[i] /= n
            return v
        }

        private val STOP = setOf("the", "and", "you", "are", "was", "for", "that", "this", "with", "have", "but", "not",
            "what", "how", "his", "her", "him", "she", "they", "about", "just", "like", "your", "from", "hai", "kya", "aur")

        fun cosine(a: FloatArray, b: FloatArray): Float {
            if (a.isEmpty() || b.isEmpty() || a.size != b.size || a[0] != b[0]) return 0f
            var dot = 0f; var na = 0f; var nb = 0f
            for (i in 1 until a.size) { dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
            return if (na == 0f || nb == 0f) 0f else dot / (sqrt(na) * sqrt(nb))
        }

        fun toBytes(v: FloatArray): ByteArray =
            ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply { v.forEach { putFloat(it) } }.array()

        fun fromBytes(b: ByteArray?): FloatArray {
            if (b == null || b.isEmpty()) return FloatArray(0)
            val buf = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
            return FloatArray(b.size / 4) { buf.getFloat() }
        }
    }
}
