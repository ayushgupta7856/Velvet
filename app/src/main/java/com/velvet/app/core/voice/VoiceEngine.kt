package com.velvet.app.core.voice

import android.content.Context
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.velvet.app.core.data.model.Persona
import com.velvet.app.core.llm.ModelManager
import com.velvet.app.core.llm.newLlamaDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.random.Random

/** How the character should sound. Chosen from what the user asked for, or the mood. */
enum class VoiceStyle(val label: String, val speed: Float, val gapMs: IntRange, val instruction: String) {
    NORMAL("normal", 1.0f, 180..380, "Speak naturally and warmly, like a real voice note to someone you're close to."),
    HAPPY("happy", 1.06f, 140..300, "Sound excited and bubbly, laugh a little (haha), talk a bit fast."),
    SEDUCTIVE("seductive", 0.86f, 380..750, "Speak slowly and seductively, soft and breathy, with long pauses (...), little 'mmm's and teasing."),
    DIRTY("dirty", 0.9f, 300..650, "Talk dirty: explicit, breathy, hungry, with pauses (...), 'mmm', 'ahh' and heavy breathing between phrases."),
    WHISPER("whisper", 0.82f, 420..800, "Whisper it: very soft, slow, intimate, close to the mic, lots of '...'."),
    SAD("sad", 0.9f, 400..800, "Sound a little sad and vulnerable, slow, with hesitations."),
    ANGRY("annoyed", 1.04f, 150..320, "Sound annoyed and sassy, short sharp sentences.");

    companion object {
        private val words = listOf(
            WHISPER to Regex("whisper|softly|dheere", RegexOption.IGNORE_CASE),
            DIRTY to Regex("dirty|naughty|filthy|nasty|moan|horny|sexy talk|gandi", RegexOption.IGNORE_CASE),
            SEDUCTIVE to Regex("seduct|sultry|sexy|flirt|romantic|sensual|tease|husky", RegexOption.IGNORE_CASE),
            HAPPY to Regex("happy|excited|cheerful|cute|bubbly|laugh", RegexOption.IGNORE_CASE),
            SAD to Regex("sad|cry|emotional", RegexOption.IGNORE_CASE),
            ANGRY to Regex("angry|annoyed|gussa|mad at", RegexOption.IGNORE_CASE),
        )

        fun fromText(t: String, fallback: VoiceStyle = NORMAL): VoiceStyle =
            words.firstOrNull { it.second.containsMatchIn(t) }?.first ?: fallback

        fun fromMood(mood: String): VoiceStyle = when {
            mood.contains("playful") -> SEDUCTIVE
            mood.contains("happy") -> HAPPY
            mood.contains("annoyed") -> ANGRY
            mood.contains("hurt") || mood.contains("sad") -> SAD
            else -> NORMAL
        }
    }
}

/** Detects "send me a voice note", "say it", "bol ke sunao" etc. */
object VoiceRequest {
    private val ask = Regex(
        "voice ?(note|message|msg|memo)|audio|send (me )?(a )?voice|say (it|that|this|something|my name)|" +
            "in your voice|let me hear|i want to hear|speak to me|talk to me in|record (a|it)|bol ?(ke|kar|na)|sunao|awaaz",
        RegexOption.IGNORE_CASE,
    )
    fun isRequest(t: String) = ask.containsMatchIn(t)
}

data class VoiceClip(val path: String, val durationMs: Long)

/**
 * Offline neural text-to-speech (Kokoro via sherpa-onnx). Each character has her own voice.
 * To sound like a real person rather than a reader, text is split into phrases, each phrase is
 * synthesized with slight speed variation, and natural-length pauses/breaths are inserted between
 * them. Stage directions like *giggles* become sounds ("hehe").
 */
@Singleton
class VoiceEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val models: ModelManager,
) {
    private val dispatcher = newLlamaDispatcher("tts")
    private val mutex = Mutex()
    private var english: OfflineTts? = null
    private var hindi: OfflineTts? = null
    private var pocket: OfflineTts? = null

    val voiceDir: File get() = File(context.filesDir, "voice").apply { mkdirs() }

    fun isInstalled(): Boolean = (models.catalog.voice?.let { models.isInstalled(it) } ?: false) ||
        File(File(models.modelsDir, "voice-kokoro"), ".complete").exists()

    /** Pocket TTS (expressive, copies the emotion of a reference clip). */
    private fun pocketDir(): File? = models.catalog.voice?.let { models.dirFor(it) }?.takeIf { File(it, ".complete").exists() }

    /** Older Kokoro install (kept only to read Hindi written in Devanagari). */
    private fun modelDir(): File? = File(models.modelsDir, "voice-kokoro").takeIf { File(it, ".complete").exists() }

    /** True when Hindi should be written in Devanagari for the voice (only the old Kokoro voice can read it). */
    fun wantsDevanagari(): Boolean = pocketDir() == null && modelDir() != null

    private fun findIn(d: File, prefix: String): String =
        d.walkTopDown().filter { it.isFile && it.name.startsWith(prefix) }.sortedBy { it.name.length }.firstOrNull()?.absolutePath ?: ""

    private fun createPocket(): OfflineTts {
        val d = pocketDir() ?: error("Voice model not installed")
        val cfg = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                pocket = com.k2fsa.sherpa.onnx.OfflineTtsPocketModelConfig(
                    lmFlow = findIn(d, "lm_flow"), lmMain = findIn(d, "lm_main"), encoder = findIn(d, "encoder"),
                    decoder = findIn(d, "decoder"), textConditioner = findIn(d, "text_conditioner"),
                    vocabJson = findIn(d, "vocab"), tokenScoresJson = findIn(d, "token_scores"),
                ),
                numThreads = if (Runtime.getRuntime().availableProcessors() >= 8) 4 else 2,
            ),
        )
        return OfflineTts(null, cfg)
    }

    /** Reference recording for a style: two speakers, so characters don't all sound the same. */
    private fun reference(p: Persona, style: VoiceStyle, text: String): Pair<FloatArray, Int>? {
        val speaker = if ((p.id.hashCode() and 1) == 0) "ex04" else "ex02"
        val refStyle = when {
            Regex("(?i)\\b(haha+|hehe+|lol|lmao)\\b").containsMatchIn(text) && style != VoiceStyle.SAD -> "laughing"
            style == VoiceStyle.HAPPY -> "happy"
            style == VoiceStyle.SAD -> "sad"
            style == VoiceStyle.SEDUCTIVE || style == VoiceStyle.WHISPER || style == VoiceStyle.DIRTY -> "whisper"
            else -> "default"
        }
        for (name in listOf("${speaker}_$refStyle", "ex04_$refStyle", "${speaker}_default", "ex04_default")) {
            val r = runCatching { context.assets.open("voice_refs/$name.wav").use { readWav(it.readBytes()) } }.getOrNull()
            if (r != null) return r
        }
        return null
    }

    /** 16-bit PCM WAV → floats + sample rate. */
    private fun readWav(b: ByteArray): Pair<FloatArray, Int> {
        val bb = java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        var rate = 24000; var channels = 1
        while (pos + 8 <= b.size) {
            val id = String(b, pos, 4); val len = bb.getInt(pos + 4)
            if (id == "fmt ") { channels = bb.getShort(pos + 10).toInt(); rate = bb.getInt(pos + 12) }
            if (id == "data") {
                val n = len / 2 / channels
                val out = FloatArray(n) { i -> bb.getShort(pos + 8 + i * 2 * channels) / 32768f }
                return out to rate
            }
            pos += 8 + len + (len and 1)
        }
        error("bad wav")
    }

    /** Per-character pitch: a small resample makes each girl sound a bit different. */
    private fun pitchFactor(p: Persona): Float = 0.95f + ((p.id.hashCode() ushr 3) % 11) / 100f   // 0.95..1.05

    private fun resample(a: FloatArray, factor: Float): FloatArray {
        if (kotlin.math.abs(factor - 1f) < 0.005f) return a
        val n = (a.size / factor).toInt()
        return FloatArray(n) { i ->
            val x = i * factor; val j = x.toInt(); val f = x - j
            val s0 = a.getOrElse(j) { 0f }; val s1 = a.getOrElse(j + 1) { s0 }
            s0 + (s1 - s0) * f
        }
    }

    private fun speakPocket(p: Persona, text: String, style: VoiceStyle, fileName: String): VoiceClip {
        val tts = pocket ?: createPocket().also { pocket = it }
        val rate = tts.sampleRate()
        val spoken = spokenText(text, style)
        val pitch = pitchFactor(p)
        val ref = reference(p, style, spoken)
        // Long notes are made a few sentences at a time with a natural breath in between.
        val chunks = ArrayList<String>()
        val sb = StringBuilder()
        for (s in Regex("(?<=[.!?…])\\s+").split(spoken)) {
            if (sb.length + s.length > 220 && sb.isNotEmpty()) { chunks += sb.toString(); sb.clear() }
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append(s)
        }
        if (sb.isNotEmpty()) chunks += sb.toString()
        val out = ArrayList<FloatArray>()
        chunks.forEachIndexed { i, c ->
            val gc = com.k2fsa.sherpa.onnx.GenerationConfig(
                speed = (style.speed * p.voiceSpeed / pitch).coerceIn(0.7f, 1.3f),
                referenceAudio = ref?.first, referenceSampleRate = ref?.second ?: 0,
            )
            val audio = tts.generateWithConfig(c, gc).samples
            out.add(resample(trimSilence(audio), pitch))
            if (i < chunks.lastIndex) out.add(breath(rate, style.gapMs.random(), style))
        }
        val all = concat(out)
        val f = File(voiceDir, fileName)
        writeWav(f, all, rate)
        return VoiceClip(f.absolutePath, all.size * 1000L / rate)
    }

    private fun create(lang: String): OfflineTts {
        val d = modelDir() ?: error("Voice model not installed")
        val lexicons = listOf("lexicon-us-en.txt", "lexicon-zh.txt").map { File(d, it) }.filter { it.exists() }
            .joinToString(",") { it.absolutePath }
        val cfg = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                kokoro = OfflineTtsKokoroModelConfig(
                    model = File(d, "model.int8.onnx").takeIf { it.exists() }?.absolutePath ?: File(d, "model.onnx").absolutePath,
                    voices = File(d, "voices.bin").absolutePath,
                    tokens = File(d, "tokens.txt").absolutePath,
                    dataDir = File(d, "espeak-ng-data").absolutePath,
                    dictDir = File(d, "dict").absolutePath,
                    lexicon = lexicons,
                    lang = lang,
                ),
                numThreads = if (Runtime.getRuntime().availableProcessors() >= 8) 4 else 2,
            ),
            maxNumSentences = 1,
            silenceScale = 0.2f,
        )
        return OfflineTts(null, cfg)
    }

    /** Synthesizes [text] in the character's voice and returns a WAV file. */
    suspend fun speak(p: Persona, text: String, style: VoiceStyle, fileName: String): VoiceClip = mutex.withLock {
        withContext(dispatcher) {
            val devanagari = text.any { it in 'ऀ'..'ॿ' }
            if (pocketDir() != null && !(devanagari && modelDir() != null)) {
                return@withContext speakPocket(p, text.filterNot { it in 'ऀ'..'ॿ' }.ifBlank { text }, style, fileName)
            }
            val tts = if (devanagari) (hindi ?: create("hi").also { hindi = it }) else (english ?: create("en-us").also { english = it })
            val sid = if (devanagari) speakerId(p.hindiVoice.ifBlank { "hf_alpha" }) else speakerId(bestVoice(p.voice))
            val rate = tts.sampleRate()
            val out = ArrayList<FloatArray>()
            val phrases = phrases(spokenText(text, style))
            phrases.forEachIndexed { i, ph ->
                val speed = (style.speed * p.voiceSpeed * (1f + Random.nextFloat() * 0.08f - 0.04f)).coerceIn(0.6f, 1.4f)
                val audio = tts.generate(ph.text, sid, speed).samples
                out.add(trimSilence(audio))
                if (i < phrases.lastIndex) {
                    val gap = style.gapMs.random() + (if (ph.longPause) 350 else 0)
                    out.add(breath(rate, gap, style))
                }
            }
            val all = concat(out)
            val f = File(voiceDir, fileName)
            writeWav(f, all, rate)
            VoiceClip(f.absolutePath, all.size * 1000L / rate)
        }
    }

    fun release() {
        pocket?.release(); pocket = null
        english?.release(); english = null
        hindi?.release(); hindi = null
    }

    // ---------------------------------------------------------------- text shaping

    private data class Phrase(val text: String, val longPause: Boolean)

    /** Turns chat text into something that sounds spoken. */
    fun spokenText(raw: String, style: VoiceStyle): String {
        var t = raw
        val sounds = mapOf(
            "giggl" to "hehe...", "laugh" to "haha...", "chuckl" to "heh...", "sigh" to "hhh...",
            "moan" to "mmmh... ahh...", "gasp" to "ah!", "bites lip" to "mmm...", "whisper" to "...",
            "kiss" to "mwah...", "smirk" to "hmm...", "blush" to "umm...", "purr" to "mmmm...", "breath" to "hhh...",
        )
        t = Regex("\\*([^*]+)\\*").replace(t) { m ->
            val a = m.groupValues[1].lowercase()
            sounds.entries.firstOrNull { a.contains(it.key) }?.value ?: " "
        }
        // Never read out narration ("she leans closer and whispers…"): only the words she says.
        t = com.velvet.app.core.llm.PromptBuilder.stripNarration(t, "")
        t = t.replace(Regex("[\\p{So}\\p{Cn}\\uFE0F\\u200D]"), "") // emoji
        t = t.replace(Regex("(?i)\\blol\\b"), "haha").replace(Regex("(?i)\\bomg\\b"), "oh my god")
        t = t.replace(Regex("(?i)\\bu\\b"), "you").replace(Regex("(?i)\\bur\\b"), "your")
        t = t.replace("…", "...").replace(Regex("\\s+"), " ").trim()
        if (style == VoiceStyle.SEDUCTIVE || style == VoiceStyle.WHISPER || style == VoiceStyle.DIRTY) {
            // Slow, breathy delivery: soften sentence ends into trailing pauses.
            t = t.replace(Regex("\\.(\\s|$)"), "...$1")
        }
        return t
    }

    private fun phrases(t: String): List<Phrase> {
        val parts = Regex("(?<=[.!?…])\\s+|(?<=,)\\s+(?=\\S{12,})").split(t)
            .map { it.trim() }.filter { it.isNotEmpty() && it.any(Char::isLetterOrDigit) }
        return parts.map { Phrase(it, it.endsWith("...")) }.ifEmpty { listOf(Phrase(t.ifBlank { "mm" }, false)) }
    }

    // ---------------------------------------------------------------- audio helpers

    private fun trimSilence(a: FloatArray): FloatArray {
        val th = 0.01f
        var s = 0; var e = a.size - 1
        while (s < e && abs(a[s]) < th) s++
        while (e > s && abs(a[e]) < th) e--
        val pad = 1200
        return a.copyOfRange((s - pad).coerceAtLeast(0), (e + pad).coerceAtMost(a.size))
    }

    /** A pause with a faint, filtered-noise breath for intimate styles. */
    private fun breath(rate: Int, ms: Int, style: VoiceStyle): FloatArray {
        val n = rate * ms / 1000
        val out = FloatArray(n)
        val breathy = style == VoiceStyle.SEDUCTIVE || style == VoiceStyle.DIRTY || style == VoiceStyle.WHISPER
        if (breathy && ms > 300) {
            val len = (n * 0.55).toInt()
            val start = (n - len) / 2
            var lp = 0f
            for (i in 0 until len) {
                val env = kotlin.math.sin(Math.PI * i / len).toFloat()
                lp = lp * 0.92f + (Random.nextFloat() * 2 - 1) * 0.08f
                out[start + i] = lp * env * 0.18f
            }
        }
        return out
    }

    private fun concat(parts: List<FloatArray>): FloatArray {
        val all = FloatArray(parts.sumOf { it.size })
        var p = 0
        parts.forEach { System.arraycopy(it, 0, all, p, it.size); p += it.size }
        return all
    }

    private fun writeWav(f: File, samples: FloatArray, rate: Int) {
        val dataLen = samples.size * 2
        RandomAccessFile(f, "rw").use { r ->
            r.setLength(0)
            val b = java.nio.ByteBuffer.allocate(44 + dataLen).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            b.put("RIFF".toByteArray()).putInt(36 + dataLen).put("WAVE".toByteArray())
            b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
            b.put("data".toByteArray()).putInt(dataLen)
            samples.forEach { b.putShort((it.coerceIn(-1f, 1f) * 32767).toInt().toShort()) }
            r.write(b.array())
        }
    }

    companion object {
        /** Speaker order of kokoro-multi-lang-v1_0 (model metadata "speaker_names"). */
        val SPEAKERS = ("af_alloy,af_aoede,af_bella,af_heart,af_jessica,af_kore,af_nicole,af_nova,af_river,af_sarah,af_sky," +
            "am_adam,am_echo,am_eric,am_fenrir,am_liam,am_michael,am_onyx,am_puck,am_santa,bf_alice,bf_emma,bf_isabella," +
            "bf_lily,bm_daniel,bm_fable,bm_george,bm_lewis,ef_dora,em_alex,ff_siwis,hf_alpha,hf_beta,hm_omega,hm_psi,if_sara," +
            "im_nicola,jf_alpha,jf_gongitsune,jf_nezumi,jf_tebukuro,jm_kumo,pf_dora,pm_alex,pm_santa,zf_xiaobei,zf_xiaoni," +
            "zf_xiaoxiao,zf_xiaoyi,zm_yunjian,zm_yunxi,zm_yunxia,zm_yunyang,em_santa").split(",")

        /**
         * Kokoro's voices differ a lot in quality: the low-graded ones sound robotic. Characters
         * that were given one of those speak with the closest natural-sounding voice instead.
         */
        private val upgrade = mapOf(
            "af_river" to "af_sarah", "af_jessica" to "af_nicole", "af_sky" to "af_aoede", "af_nova" to "af_bella",
            "af_alloy" to "af_heart", "bf_alice" to "bf_emma", "bf_lily" to "af_kore", "bf_isabella" to "bf_emma",
        )
        fun bestVoice(name: String): String = upgrade[name] ?: name

        val FEMALE_VOICES = SPEAKERS.filter { it[1] == 'f' && it[0] in "abh" }

        fun speakerId(name: String) = SPEAKERS.indexOf(name).takeIf { it >= 0 } ?: 3
    }
}
