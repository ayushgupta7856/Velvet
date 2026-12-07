package com.velvet.app.feature.modelmanager

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import com.velvet.app.core.data.repo.SettingsRepository
import com.velvet.app.core.llm.DownloadProgress
import com.velvet.app.core.llm.LlmEngine
import com.velvet.app.core.llm.ModelManager
import com.velvet.app.core.llm.ModelSpec
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ModelManagerViewModel @Inject constructor(
    val manager: ModelManager,
    private val settingsRepo: SettingsRepository,
    engine: LlmEngine,
    generator: com.velvet.app.core.llm.ReplyGenerator,
) : ViewModel() {
    val timing = generator.lastTiming
    val settings = settingsRepo.settings
    val stats = engine.lastStats
    val device = manager.device
    val specs: List<ModelSpec> = manager.catalog.chat
    val embedSpec: ModelSpec? = manager.catalog.embedding
    val voiceSpec: ModelSpec? = manager.catalog.voice
    val imageSpec: ModelSpec? = manager.catalog.image
    var importing by mutableStateOf<String?>(null)
        private set
    var speedReport by mutableStateOf<String?>(null)
        private set
    var testing by mutableStateOf(false)
        private set
    fun runSpeedTest() {
        if (testing) return
        testing = true
        speedReport = null
        // App-wide scope: leaving this screen doesn't cancel the test.
        manager.launch {
            speedReport = runCatching { manager.speedTest() }.getOrElse { "Speed test failed: ${it.message}" }
            testing = false
        }
    }

    fun progress(spec: ModelSpec): Flow<DownloadProgress?> = manager.progress(spec)
    fun installed(spec: ModelSpec) = manager.isInstalled(spec)
    fun download(spec: ModelSpec, wifiOnly: Boolean, customUrl: String?) = manager.startDownload(spec, wifiOnly, customUrl)
    fun pause(spec: ModelSpec) = manager.pauseDownload(spec)
    fun use(spec: ModelSpec) = viewModelScope.launch { manager.activate(spec) }
    fun delete(spec: ModelSpec) = viewModelScope.launch { manager.delete(spec) }
    fun setWifiOnly(v: Boolean) = viewModelScope.launch { settingsRepo.setWifiOnly(v) }
    fun setCustomUrl(v: String) = viewModelScope.launch { settingsRepo.setCustomUrl(v) }
    fun importFile(uri: Uri) = viewModelScope.launch {
        importing = "Copying…"
        val r = manager.importGguf(uri) { importing = "Copying… ${it / 1_048_576} MB" }
        importing = r.fold({ null }, { "Import failed: ${it.message}" })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelManagerScreen(onBack: () -> Unit) {
    Scaffold(topBar = {
        TopAppBar(title = { Text("AI model") }, navigationIcon = {
            IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back") }
        })
    }) { pad ->
        Column(Modifier.padding(pad).verticalScroll(rememberScrollState()).padding(16.dp)) {
            ModelManagerContent(compact = false)
        }
    }
}

@Composable
fun ModelManagerContent(compact: Boolean, vm: ModelManagerViewModel = hiltViewModel()) {
    val s by vm.settings.collectAsState(initial = null)
    val stats by vm.stats.collectAsState()
    val settings = s ?: return
    val recommended = vm.device.recommendedTier()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) vm.importFile(uri) }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text("Your phone", fontWeight = FontWeight.SemiBold)
            Text("RAM ${"%.1f".format(vm.device.totalRamGb)} GB · free storage ${"%.1f".format(vm.device.freeStorageGb)} GB")
            Text("CPU ${vm.device.describeCpu()}")
            if (!vm.device.supported) Text("This phone is not ARM64; the AI model can't run here.", color = MaterialTheme.colorScheme.error)
            Text("Recommended: ${vm.specs.firstOrNull { it.id == recommended }?.tier ?: recommended}", color = MaterialTheme.colorScheme.primary)
        }
    }
    Spacer(Modifier.height(12.dp))
    ListItem(
        headlineContent = { Text("Download on Wi-Fi only") },
        trailingContent = { Switch(settings.wifiOnly, { vm.setWifiOnly(it) }) },
    )

    vm.specs.forEach { spec ->
        ModelCard(vm, spec, active = settings.modelPath == vm.manager.fileFor(spec).absolutePath,
            recommended = spec.id == recommended, wifiOnly = settings.wifiOnly,
            customUrl = settings.customModelUrl.takeIf { it.isNotBlank() && spec.id == recommended })
    }
    vm.voiceSpec?.let { spec ->
        Text("Voice notes", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 12.dp))
        Text("Lets characters send you voice messages in their own voice. Runs offline.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        ModelCard(vm, spec, active = vm.installed(spec), recommended = true, wifiOnly = settings.wifiOnly, customUrl = null)
    }
    vm.imageSpec?.let { spec ->
        Text("Pictures", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 12.dp))
        Text("Lets characters send you photos of themselves, made on your phone. Needs 6 GB+ RAM.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        ModelCard(vm, spec, active = vm.installed(spec), recommended = vm.device.totalRamGb >= 5.5, wifiOnly = settings.wifiOnly, customUrl = null)
    }
    vm.embedSpec?.let { spec ->
        Text("Memory search", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 12.dp))
        Text("Optional small model that makes memory recall smarter. Without it a simpler built-in search is used.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        ModelCard(vm, spec, active = settings.embedModelPath == vm.manager.fileFor(spec).absolutePath,
            recommended = false, wifiOnly = settings.wifiOnly, customUrl = null)
    }

    if (!compact) {
        Spacer(Modifier.height(16.dp))
        Text("Performance", fontWeight = FontWeight.SemiBold)
        Text(
            if (stats.tokensPerSecond > 0) "Last reply: ${"%.1f".format(stats.tokensPerSecond)} tokens/s · " +
                "first word after ${"%.1f".format(stats.firstTokenMs / 1000)} s · reading ${stats.promptTokens - stats.reusedTokens} new tokens took ${"%.1f".format(stats.promptMs / 1000)} s " +
                "(${stats.reusedTokens}/${stats.promptTokens} reused from cache) · ${stats.generated} tokens written · context ${stats.contextLength}"
            else "Send a message to see speed stats.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val timing by vm.timing.collectAsState()
        if (timing.isNotBlank()) Text(timing, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
        Row {
            OutlinedButton(onClick = { vm.runSpeedTest() }, enabled = !vm.testing) { Text(if (vm.testing) "Testing…" else "Run speed test") }
            Spacer(Modifier.width(8.dp))
            vm.speedReport?.let { r ->
                TextButton(onClick = { clipboard.setText(androidx.compose.ui.text.AnnotatedString(r)) }) { Text("Copy report") }
            }
        }
        if (vm.testing) Text("Testing… this can take a few minutes on a slow phone. The report appears here when done.",
            style = MaterialTheme.typography.bodySmall)
        vm.speedReport?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Spacer(Modifier.height(16.dp))
        Text("Advanced", fontWeight = FontWeight.SemiBold)
        var url by remember(settings.customModelUrl) { mutableStateOf(settings.customModelUrl) }
        OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), label = { Text("Custom download URL for the recommended tier (GGUF)") },
            singleLine = true)
        TextButton(onClick = { vm.setCustomUrl(url.trim()) }) { Text("Save URL") }
        OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) {
            Text("Import a GGUF file from storage")
        }
        vm.importing?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Text("Model storage used: ${vm.manager.storageUsedBytes() / 1_048_576} MB", color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (settings.modelTier == "imported") Text("Using an imported model.", color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun ModelCard(vm: ModelManagerViewModel, spec: ModelSpec, active: Boolean, recommended: Boolean, wifiOnly: Boolean, customUrl: String?) {
    val progressFlow = remember(spec.id) { vm.progress(spec) }
    val progress by progressFlow.collectAsState(initial = null)
    val running = progress?.state == WorkInfo.State.RUNNING || progress?.state == WorkInfo.State.ENQUEUED
    val installed = vm.installed(spec) && !running
    val tooBig = vm.device.totalRamGb + 0.5 < spec.minRamGb

    // Auto-activate the first chat model once its download finishes.
    LaunchedEffect(progress?.state) {
        if (progress?.state == WorkInfo.State.SUCCEEDED && !active) vm.use(spec)
    }

    OutlinedCard(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(spec.title, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                if (active) Icon(Icons.Default.CheckCircle, "In use", tint = MaterialTheme.colorScheme.primary)
            }
            Text("${spec.sizeBytes / 1_000_000} MB" + (if (recommended && spec.archive.isEmpty() && spec.id in vm.specs.map { it.id }) " · recommended for your phone" else "") +
                (if (tooBig) " · may be too large for this phone" else ""),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            progress?.let { p ->
                if (running || p.state == WorkInfo.State.FAILED || p.state == WorkInfo.State.CANCELLED) {
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(progress = { p.fraction }, modifier = Modifier.fillMaxWidth())
                    val err = p.error?.takeIf { p.state == WorkInfo.State.FAILED }
                    Text(
                        when {
                            err != null -> err
                            p.state == WorkInfo.State.ENQUEUED -> "Waiting for ${if (wifiOnly) "Wi-Fi" else "network"}…"
                            p.state == WorkInfo.State.CANCELLED -> "Paused · ${p.downloaded / 1_048_576} MB"
                            else -> "${(p.fraction * 100).toInt()}% · ${p.downloaded / 1_048_576} / ${p.total / 1_048_576} MB"
                        },
                        color = if (err != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    running -> OutlinedButton(onClick = { vm.pause(spec) }) { Text("Pause") }
                    installed && !active -> {
                        Button(onClick = { vm.use(spec) }) { Text("Use") }
                        TextButton(onClick = { vm.delete(spec) }) { Text("Delete") }
                    }
                    installed && active -> TextButton(onClick = { vm.delete(spec) }) { Text("Delete") }
                    else -> Button(onClick = { vm.download(spec, wifiOnly, customUrl) }, enabled = vm.device.supported) {
                        Text(if ((progress?.downloaded ?: 0) > 0) "Resume" else "Download")
                    }
                }
            }
        }
    }
}
