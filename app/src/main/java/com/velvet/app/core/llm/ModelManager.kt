package com.velvet.app.core.llm

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.net.Uri
import android.os.PowerManager
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.velvet.app.core.data.repo.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

data class DownloadProgress(val state: WorkInfo.State, val downloaded: Long, val total: Long, val error: String?) {
    val fraction: Float get() = if (total > 0) (downloaded.toFloat() / total).coerceIn(0f, 1f) else 0f
}

/**
 * Owns model files and the engine lifecycle: tier recommendation, download, import, delete,
 * load on demand, unload after 5 min in background or on memory pressure, thermal fallback.
 */
@Singleton
class ModelManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engine: LlmEngine,
    private val settings: SettingsRepository,
) : DefaultLifecycleObserver, ComponentCallbacks2 {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var unloadJob: Job? = null
    private val workManager get() = WorkManager.getInstance(context)

    private val _thermalWarning = MutableStateFlow(false)
    val thermalWarning: StateFlow<Boolean> = _thermalWarning.asStateFlow()
    private var thermalWarned = false

    val device: DeviceInfo by lazy { DeviceInfo.read(context) }
    val catalog get() = ModelCatalog.load(context)
    val modelsDir: File get() = File(context.filesDir, "models").apply { mkdirs() }

    fun init() {
        ProcessLifecycleOwner.get().lifecycle.addObserver(this)
        context.registerComponentCallbacks(this)
        scope.launch { upgradeOldChatModel() }
        scope.launch {
            // Had the old Kokoro voice: fetch the new expressive Pocket voice in the background.
            val v = catalog.voice ?: return@launch
            if (File(File(modelsDir, "voice-kokoro"), ".complete").exists() && !isInstalled(v)) startDownload(v, settings.current().wifiOnly)
        }
    }

    /** Shown on the home screen while an older model file is being replaced by a faster one. */
    val upgradeStatus = MutableStateFlow<String?>(null)

    /**
     * Older app versions used Q4_K_M model files. Q4_0 files read prompts ~1.6x faster on phone
     * CPUs (special ARM kernels), so the same tier is downloaded again in the new format. The old
     * file keeps working until the new one is ready, then it is replaced and deleted.
     */
    private suspend fun upgradeOldChatModel() {
        val s = settings.current()
        // Only built-in tiers whose file was replaced by a newer/better one (not imported models).
        if (!File(s.modelPath).name.startsWith("chat-")) return
        val spec = spec(s.modelTier) ?: return
        if (fileFor(spec).absolutePath == s.modelPath) return
        if (!isInstalled(spec)) {
            upgradeStatus.value = "Downloading the improved AI model (${spec.sizeBytes / 1_048_576} MB). Chat keeps working meanwhile."
            startDownload(spec, s.wifiOnly)
            val done = progress(spec).first { it != null && it.state.isFinished }
            if (done?.state != WorkInfo.State.SUCCEEDED) { upgradeStatus.value = null; return }
        }
        val old = File(s.modelPath)
        activate(spec)
        old.delete()
        File(context.filesDir, "chatstate").deleteRecursively()
        upgradeStatus.value = "Your AI model was upgraded ✓"
    }

    fun spec(id: String): ModelSpec? = (catalog.chat + listOfNotNull(catalog.embedding, catalog.voice, catalog.image, catalog.imageLora)).firstOrNull { it.id == id }
    fun fileFor(spec: ModelSpec) = File(modelsDir, spec.fileName)
    /** Unpacked folder for archive models (voice), or null. */
    fun dirFor(spec: ModelSpec): File? = if (spec.archive.isNotEmpty()) File(modelsDir, spec.dirName) else null
    fun isInstalled(spec: ModelSpec) = dirFor(spec)?.let { File(it, ".complete").exists() }
        ?: fileFor(spec).let { it.exists() && it.length() > 0 }

    suspend fun hasChatModel(): Boolean {
        val p = settings.current().modelPath
        return p.isNotBlank() && File(p).exists()
    }

    // ------------------------------------------------------------------ download
    fun startDownload(spec: ModelSpec, wifiOnly: Boolean, urlOverride: String? = null) {
        val req = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
            .setInputData(workDataOf(
                ModelDownloadWorker.KEY_ID to spec.id,
                ModelDownloadWorker.KEY_URL to (urlOverride?.takeIf { it.isNotBlank() } ?: spec.url),
                ModelDownloadWorker.KEY_FILE to fileFor(spec).absolutePath,
                ModelDownloadWorker.KEY_SHA to spec.sha256,
                ModelDownloadWorker.KEY_SIZE to spec.sizeBytes,
                ModelDownloadWorker.KEY_ARCHIVE_DIR to (dirFor(spec)?.absolutePath ?: ""),
            ))
            .setConstraints(Constraints.Builder()
                .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                .setRequiresStorageNotLow(true)
                .build())
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .addTag(ModelDownloadWorker.TAG)
            .build()
        workManager.enqueueUniqueWork(workName(spec.id), ExistingWorkPolicy.KEEP, req)
    }

    /** Pause = cancel the worker; the partial file stays and the next start resumes it. */
    fun pauseDownload(spec: ModelSpec) = workManager.cancelUniqueWork(workName(spec.id))

    fun progress(spec: ModelSpec): Flow<DownloadProgress?> =
        workManager.getWorkInfosForUniqueWorkFlow(workName(spec.id)).map { list ->
            val info = list.lastOrNull() ?: return@map null
            val data = if (info.state.isFinished) info.outputData else info.progress
            val part = File(fileFor(spec).absolutePath + ".part")
            DownloadProgress(
                info.state,
                data.getLong(ModelDownloadWorker.KEY_DONE, if (part.exists()) part.length() else 0),
                data.getLong(ModelDownloadWorker.KEY_TOTAL, spec.sizeBytes),
                data.getString(ModelDownloadWorker.KEY_ERROR),
            )
        }

    private fun workName(id: String) = "model-download-$id"

    suspend fun activate(spec: ModelSpec) {
        if (spec.id == catalog.voice?.id || spec.id == catalog.image?.id || spec.id == catalog.imageLora?.id) return
        if (spec.id == catalog.embedding?.id) settings.setEmbedModel(fileFor(spec).absolutePath)
        else {
            settings.setModel(spec.id, fileFor(spec).absolutePath)
            engine.unload()
            // Saved chat states belong to the previous model.
            File(context.filesDir, "chatstate").deleteRecursively()
        }
    }

    suspend fun delete(spec: ModelSpec) {
        pauseDownload(spec)
        val f = fileFor(spec)
        val s = settings.current()
        if (s.modelPath == f.absolutePath) {
            engine.unload()
            settings.setModel("", "")
        }
        if (s.embedModelPath == f.absolutePath) settings.setEmbedModel("")
        f.delete()
        File(f.absolutePath + ".part").delete()
        dirFor(spec)?.deleteRecursively()
    }

    /** Advanced: import a GGUF picked with the system file picker. */
    suspend fun importGguf(uri: Uri, onProgress: (Long) -> Unit = {}): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val out = File(modelsDir, "imported-${System.currentTimeMillis()}.gguf")
            context.contentResolver.openInputStream(uri)!!.use { input ->
                val magic = ByteArray(4)
                require(input.read(magic) == 4 && String(magic) == "GGUF") { "This is not a GGUF model file" }
                out.outputStream().use { o ->
                    o.write(magic)
                    val buf = ByteArray(1 shl 20)
                    var total = 4L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                        total += n
                        onProgress(total)
                    }
                }
            }
            settings.setModel("imported", out.absolutePath)
            engine.unload()
            out
        }
    }

    fun storageUsedBytes(): Long = modelsDir.listFiles()?.sumOf { it.length() } ?: 0

    // ------------------------------------------------------------------ engine lifecycle
    suspend fun ensureLoaded(): Boolean {
        unloadJob?.cancel()
        val s = settings.current()
        if (s.modelPath.isBlank() || !File(s.modelPath).exists()) return false
        val spec = spec(s.modelTier)
        var ctx = if (s.contextOverride > 0) s.contextOverride else spec?.contextLength ?: 4096
        if (isThrottling()) {
            ctx = (ctx / 2).coerceAtLeast(2048)
            if (!thermalWarned) { thermalWarned = true; _thermalWarning.value = true }
        }
        val threads = if (s.threads > 0) s.threads else device.recommendedThreads()
        val ready = engine.state.value as? EngineState.Ready
        // Same model already loaded: keep it (reloading costs many seconds), unless he changed the context size.
        if (ready != null && ready.modelPath == s.modelPath && (s.contextOverride <= 0 || ready.contextLength == ctx)) return true
        // Reading prompts is pure number crunching and can use every core; writing works best on the fast ones.
        val batchThreads = if (s.threads > 0) s.threads else device.cpuCores.coerceIn(2, 8)
        return runCatching { engine.load(LoadConfig(s.modelPath, ctx, threads, batchThreads)); true }.getOrDefault(false)
    }

    /** Runs work in the app-wide scope (survives leaving a screen). */
    fun launch(block: suspend () -> Unit) = scope.launch { block() }

    fun dismissThermalWarning() { _thermalWarning.value = false }

    /**
     * Built-in speed test: times model loading, reading a ~500-token prompt and writing 48
     * tokens, and reports the device and the CPU code path llama.cpp picked. The report can be
     * copied, so slow phones can be diagnosed exactly.
     */
    suspend fun speedTest(): String = buildString {
        val s = settings.current()
        val d = device
        appendLine("Device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE}")
        appendLine("RAM ${"%.1f".format(d.totalRamGb)} GB · ${d.describeCpu()} · core max MHz: ${d.coreMaxMhz().joinToString(",")}")
        val threads = if (s.threads > 0) s.threads else d.recommendedThreads()
        appendLine("Model: ${File(s.modelPath).name} (${File(s.modelPath).length() / 1_048_576} MB) · threads $threads · thermal ${thermalName()}")
        val t0 = System.currentTimeMillis()
        val wasLoaded = engine.isLoaded
        if (!ensureLoaded()) { appendLine("Model failed to load."); return@buildString }
        appendLine("Load: ${if (wasLoaded) "already loaded" else "%.1f s".format((System.currentTimeMillis() - t0) / 1000f)} · context ${engine.contextLength}")
        val para = "I just got home after a long day at work, the traffic was terrible and I am so tired, tell me something nice about your day. "
        val prompt = engine.formatPrompt(listOf(ChatTurn(Role.SYSTEM, "You are a friendly woman texting."), ChatTurn(Role.USER, para.repeat(18))), true)
        val g0 = System.currentTimeMillis()
        engine.generate(prompt, SamplingSettings(maxTokens = 48, temperature = 0.7f)).collect { }
        val st = engine.lastStats.value
        val readTps = if (st.promptMs > 0) (st.promptTokens - st.reusedTokens) * 1000f / st.promptMs else 0f
        appendLine("Read ${st.promptTokens - st.reusedTokens} tokens in ${"%.1f".format(st.promptMs / 1000)} s (${"%.0f".format(readTps)} tokens/s)")
        appendLine("Wrote ${st.generated} tokens at ${"%.1f".format(st.tokensPerSecond)} tokens/s · total ${"%.1f".format((System.currentTimeMillis() - g0) / 1000f)} s")
        appendLine("CPU backend: " + runCatching { LlamaNative.nativeSystemInfo() }.getOrDefault("?"))
    }.trim()

    private fun thermalName(): String {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return when (pm.currentThermalStatus) { 0 -> "ok"; 1 -> "light"; 2 -> "moderate"; 3 -> "severe"; else -> "critical" }
    }

    private fun isThrottling(): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE
    }

    override fun onStop(owner: LifecycleOwner) {
        unloadJob?.cancel()
        unloadJob = scope.launch {
            delay(5 * 60_000L)
            engine.unload()
        }
    }

    override fun onStart(owner: LifecycleOwner) {
        unloadJob?.cancel()
    }

    @Deprecated("Deprecated in Java")
    override fun onLowMemory() {
        scope.launch { engine.unload() }
    }

    override fun onTrimMemory(level: Int) {
        // Only free the model when Android is about to kill the app anyway; unloading on lighter
        // memory warnings meant reloading the whole model for the next message.
        if (level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE) {
            scope.launch { engine.unload() }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) = Unit
}
