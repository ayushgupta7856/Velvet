package com.velvet.app.core.image

import android.content.Context
import android.graphics.Bitmap
import com.velvet.app.core.data.model.Persona
import com.velvet.app.core.llm.LlmEngine
import com.velvet.app.core.llm.ModelManager
import com.velvet.app.core.llm.newLlamaDispatcher
import com.velvet.imagegen.StableDiffusion
import com.velvet.imagegen.StepCallback
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

data class ImageProgress(val characterId: String, val step: Int, val total: Int, val stage: String)

/** Detects "send me a pic", "show me how you look", "selfie", "nude" etc. */
object PhotoRequest {
    private val ask = Regex(
        "\\b(pic|pics|picture|photo|photos|selfie|snap|image|nude|nudes)\\b|show (me )?(how you look|yourself|your (body|face|outfit|dress))|" +
            "what are you wearing|how do you look|let me see you|send (me )?(a )?(pic|photo|selfie)|photo bhej|pic bhej|dikha",
        RegexOption.IGNORE_CASE,
    )
    fun isRequest(t: String) = ask.containsMatchIn(t)
}

/**
 * On-device photo generation (stable-diffusion.cpp, Realistic Vision + LCM-LoRA).
 * Every picture of a character uses her fixed appearance text and her own seed, so her
 * face and body stay recognisable from photo to photo. The chat model is unloaded while
 * a picture is being made so both never sit in RAM together.
 */
@Singleton
class ImageEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val models: ModelManager,
    private val llm: LlmEngine,
) {
    private val dispatcher = newLlamaDispatcher("image-gen")
    private val mutex = Mutex()
    @Volatile private var handle = 0L
    private val _progress = MutableStateFlow<ImageProgress?>(null)
    val progress: StateFlow<ImageProgress?> = _progress.asStateFlow()

    val photoDir: File get() = File(context.filesDir, "photos").apply { mkdirs() }

    fun isInstalled(): Boolean = models.catalog.image?.let { models.isInstalled(it) } ?: false
    fun isSupported(): Boolean = "asimddp" in models.device.cpuFeatures && models.device.totalRamGb >= 5.0

    private fun loraPath(): String = models.catalog.imageLora?.takeIf { models.isInstalled(it) }
        ?.let { models.fileFor(it).absolutePath } ?: ""

    /** Builds the Stable Diffusion prompt from her fixed look plus what this photo shows. */
    fun buildPrompt(p: Persona, scene: String, explicitAllowed: Boolean): Pair<String, String> {
        val look = p.appearance.ifBlank { "Indian woman, long dark hair, brown eyes" }
        val cleanScene = scene.replace(Regex("\\b(girl|teen\\w*|young|little|petite girl|kid\\w*|child\\w*|school\\w*|minor\\w*|loli\\w*)\\b", RegexOption.IGNORE_CASE), "")
        // Pictures always show a clearly adult woman (at least 22 in looks), whatever her stated age.
        val imgAge = maxOf(p.age, 22)
        val prompt = "RAW photo of a gorgeous $imgAge year old adult woman, $look, $cleanScene, " +
            "beautiful glamorous face, professional makeup, smooth flawless glowing skin, soft beauty retouch, " +
            "detailed beautiful eyes, long eyelashes, natural hair strands, well lit, bright exposure, " +
            "vibrant natural colors, sharp focus, realistic photo, shot on Canon EOS R5, 50mm lens"
        val negative = buildString {
            append("(child, children, kid, teen, teenager, underage, minor, young girl, childlike face, loli:1.5), school uniform, flat chest, ")
            append("(dark, underexposed, gloomy:1.2), ugly, plain, old, wrinkles, acne, blemishes, double chin, ")
            append("cgi, 3d render, digital art, cartoon, anime, painting, illustration, doll, plastic skin, waxy skin, oversaturated, ")
            append("deformed, bad anatomy, extra fingers, extra limbs, missing fingers, mutated hands, disfigured face, ")
            append("blurry, lowres, watermark, text, logo, frame, man, male")
            if (!explicitAllowed) append(", (nude, naked, topless, nipples, genitals, nsfw:1.6)")
        }
        return prompt to negative
    }

    /**
     * Generates a photo and saves it as JPEG. [extraSeed] varies the shot (pose/background)
     * while the base seed keeps her identity; pass 0 to reproduce her portrait exactly.
     */
    suspend fun generate(p: Persona, scene: String, explicitAllowed: Boolean, extraSeed: Long): File = mutex.withLock {
        // Free the chat model's RAM first.
        runCatching { llm.unload() }
        withContext(dispatcher) {
            val spec = models.catalog.image ?: error("No image model configured")
            if (!models.isInstalled(spec)) error("Photo model not downloaded")
            StableDiffusion.ensureLoaded()
            _progress.value = ImageProgress(p.id, 0, 0, "waking up the camera…")
            if (handle == 0L) {
                val threads = (Runtime.getRuntime().availableProcessors() - 2).coerceIn(2, 6)
                handle = StableDiffusion.nativeCreate(models.fileFor(spec).absolutePath, "", threads, "")
                if (handle == 0L) error("Could not load the photo model: ${StableDiffusion.nativeLastError()}")
            }
            val (prompt, negative) = buildPrompt(p, scene, explicitAllowed)
            val lora = loraPath()
            val fast = lora.isNotEmpty()
            val seed = (p.imageSeed + extraSeed) and 0x7fffffff
            val rgb = StableDiffusion.nativeGenerate(
                handle, prompt, negative, WIDTH, HEIGHT,
                steps = if (fast) 8 else 22,
                cfg = if (fast) 2.0f else 5.5f,
                seed = seed,
                sampler = if (fast) "lcm" else "dpm++2m",
                scheduler = if (fast) "" else "karras",
                loraPath = lora,
                loraMultiplier = 1.0f,
                progress = StepCallback { done, total -> _progress.value = ImageProgress(p.id, done, total, "taking a photo…") },
            ) ?: run {
                _progress.value = null
                error("Photo failed: ${StableDiffusion.nativeLastError()}")
            }
            val bmp = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
            val px = IntArray(WIDTH * HEIGHT) { i ->
                val r = rgb[i * 3].toInt() and 0xff
                val g = rgb[i * 3 + 1].toInt() and 0xff
                val b = rgb[i * 3 + 2].toInt() and 0xff
                (0xff shl 24) or (r shl 16) or (g shl 8) or b
            }
            bmp.setPixels(px, 0, WIDTH, 0, 0, WIDTH, HEIGHT)
            val out = File(photoDir, "${p.id}_${System.currentTimeMillis()}.jpg")
            out.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            bmp.recycle()
            _progress.value = null
            out
        }
    }

    fun cancel() { val h = handle; if (h != 0L) StableDiffusion.nativeCancel(h) }

    /** Frees the ~2 GB photo model (called after a photo, so chat can reload). */
    suspend fun release() = withContext(dispatcher) {
        if (handle != 0L) { StableDiffusion.nativeFree(handle); handle = 0L }
    }

    companion object {
        const val WIDTH = 512
        const val HEIGHT = 640
    }
}
