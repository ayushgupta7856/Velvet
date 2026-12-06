package com.velvet.imagegen

/** Called from native code after every sampling step. */
fun interface StepCallback {
    fun onStep(done: Int, total: Int)
}

/** Raw JNI surface of libvelvet_sd.so (stable-diffusion.cpp). Not thread-safe: use one thread. */
object StableDiffusion {
    @Volatile private var loaded = false

    @Synchronized
    fun ensureLoaded() {
        if (!loaded) { System.loadLibrary("velvet_sd"); loaded = true }
    }

    external fun nativeCreate(modelPath: String, vaePath: String, threads: Int, weightType: String): Long
    external fun nativeFree(handle: Long)
    external fun nativeCancel(handle: Long)
    external fun nativeLastError(): String
    external fun nativeGenerate(
        handle: Long,
        prompt: String,
        negative: String,
        width: Int,
        height: Int,
        steps: Int,
        cfg: Float,
        seed: Long,
        sampler: String,
        scheduler: String,
        loraPath: String,
        loraMultiplier: Float,
        progress: StepCallback?,
    ): ByteArray?
}
