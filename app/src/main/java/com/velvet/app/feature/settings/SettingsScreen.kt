package com.velvet.app.feature.settings

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.velvet.app.BuildConfig
import com.velvet.app.core.data.repo.AppSettings
import com.velvet.app.core.data.repo.BackupManager
import com.velvet.app.core.data.repo.Intensity
import com.velvet.app.core.data.repo.SettingsRepository
import com.velvet.app.core.llm.ModelManager
import com.velvet.app.core.security.DecoyIcon
import com.velvet.app.core.security.PasswordCrypto
import com.velvet.app.feature.onboarding.IntensityPicker
import com.velvet.app.feature.onboarding.LegalDialog
import com.velvet.app.feature.onboarding.PRIVACY_TEXT
import com.velvet.app.feature.onboarding.TERMS_TEXT
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    val repo: SettingsRepository,
    private val backup: BackupManager,
    private val models: ModelManager,
) : ViewModel() {
    val settings = repo.settings
    var message by mutableStateOf<String?>(null)
    fun update(block: suspend SettingsRepository.() -> Unit) { viewModelScope.launch { repo.block() } }

    fun setPin(pin: String) = update { setAppLock(true, PasswordCrypto.hashPin(pin)) }
    fun setDecoy(key: String) = viewModelScope.launch {
        repo.setDecoy(key)
        DecoyIcon.apply(context, key)
        message = "Icon changed. It may take a few seconds to update on your home screen."
    }
    fun export(uri: Uri, password: String) = viewModelScope.launch {
        message = backup.export(uri, password).fold({ "Backup saved ($it messages)" }, { "Backup failed: ${it.message}" })
    }
    fun restore(uri: Uri, password: String) = viewModelScope.launch {
        message = backup.restore(uri, password).fold({ "Restored $it messages" }, { "Restore failed: ${it.message}" })
    }
    fun deleteAll(alsoModels: Boolean) = viewModelScope.launch { backup.deleteAllData(alsoModels) }
    fun dbSizeMb() = backup.databaseSizeBytes() / 1_048_576.0
    fun modelSizeMb() = models.storageUsedBytes() / 1_048_576
}

@Composable
fun SettingsScreen(
    onOpenModels: () -> Unit,
    onOpenUserProfile: () -> Unit,
    onDataWiped: () -> Unit,
    vm: SettingsViewModel = hiltViewModel(),
) {
    val st by vm.settings.collectAsState(initial = null)
    val s = st ?: return
    var adultConfirm by remember { mutableStateOf(false) }
    var pinDialog by remember { mutableStateOf(false) }
    var limitsDialog by remember { mutableStateOf(false) }
    var passwordFor by remember { mutableStateOf<Pair<String, Uri>?>(null) }
    var deleteDialog by remember { mutableStateOf(false) }
    var legal by remember { mutableStateOf<String?>(null) }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        uri?.let { passwordFor = "export" to it }
    }
    val restoreLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { passwordFor = "restore" to it }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState())) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.padding(16.dp))
        vm.message?.let { msg ->
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).clickable { vm.message = null }) { Text(msg, Modifier.padding(12.dp)) }
        }

        Header("Profile")
        Nav("Edit your profile", "Name, age, city, interests", onOpenUserProfile)

        Header("Content")
        run {
            Toggle("Adult content", "Explicit characters and conversation (18+)", s.adultContent) { on ->
                if (on) adultConfirm = true else vm.update { setAdult(false) }
            }
            if (s.adultContent) {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    Text("Intensity", style = MaterialTheme.typography.labelLarge)
                    IntensityPicker(s.intensity) { v -> vm.update { setIntensity(v) } }
                }
                Toggle("Hide adult characters", "Useful when others might see your screen", s.hideAdultCharacters) { v -> vm.update { setHideAdult(v) } }
            }
        }
        Nav("Topics to never bring up", if (s.limits.isEmpty()) "None" else s.limits.joinToString()) { limitsDialog = true }
        Toggle("Show *actions* in italics", null, s.italicActions) { v -> vm.update { setItalics(v) } }
        val bctx = androidx.compose.ui.platform.LocalContext.current
        val ba = com.velvet.app.core.chat.BackgroundAccess
        Nav("Replies with the app closed", if (ba.isUnrestricted(bctx)) "Allowed ✓" else "Tap to allow running in the background") {
            ba.open(bctx, ba.batteryIntent(bctx))
        }
        if (ba.isXiaomi) Nav("Xiaomi Autostart", "Turn on Autostart for Velvet so replies finish when it's closed") {
            ba.open(bctx, ba.autostartIntent(bctx))
        }
        Toggle("Surprise voice notes", "Characters sometimes reply with a voice message", s.spontaneousVoice) { v -> vm.update { setSpontaneousVoice(v) } }
        Toggle("Quick-reply suggestions", "Suggested replies under the chat", s.quickReplies) { v -> vm.update { setQuickReplies(v) } }
        Toggle("Characters know each other", "Off: each character only knows what you told her", s.charactersKnowEachOther) { v -> vm.update { setKnowEachOther(v) } }

        Header("AI model")
        Nav("Model, download and performance", "Tier: ${s.modelTier.ifBlank { "none installed" }}", onOpenModels)
        SliderRow("Creativity", "%+.2f".format(s.temperatureOffset), s.temperatureOffset, -0.4f..0.4f) { v -> vm.update { setTemperatureOffset(v) } }
        SliderRow("Max reply length", "${s.maxReplyTokens} tokens", s.maxReplyTokens.toFloat(), 80f..400f) { v -> vm.update { setMaxTokens(v.toInt()) } }
        SliderRow("Context length", if (s.contextOverride == 0) "auto" else "${s.contextOverride}", s.contextOverride.toFloat(), 0f..8192f) { v ->
            vm.update { setContextOverride(if (v < 1024) 0 else (v.toInt() / 512) * 512) }
        }

        Header("Notifications")
        Toggle("Characters can text first", "Up to 2 messages a day, generated on your phone", s.proactiveMessages) { v -> vm.update { setProactive(v) } }
        SliderRow("Quiet hours start", "${s.quietStart}:00", s.quietStart.toFloat(), 0f..23f) { v -> vm.update { setQuietHours(v.toInt(), s.quietEnd) } }
        SliderRow("Quiet hours end", "${s.quietEnd}:00", s.quietEnd.toFloat(), 0f..23f) { v -> vm.update { setQuietHours(s.quietStart, v.toInt()) } }
        Toggle("Discreet notifications", "Show only \"New message\"", s.discreetNotifications) { v -> vm.update { setDiscreet(v) } }

        Header("Privacy & security")
        Toggle("App lock", if (s.appLockEnabled) "PIN set" else "Lock with a PIN", s.appLockEnabled) { on ->
            if (on) pinDialog = true else vm.update { setAppLock(false, null) }
        }
        if (s.appLockEnabled) {
            Toggle("Unlock with fingerprint / face", null, s.biometricUnlock) { v -> vm.update { setBiometric(v) } }
            Toggle("Lock every time I leave the app", null, s.lockOnExit) { v -> vm.update { setLockOnExit(v) } }
            if (!s.lockOnExit) SliderRow("Auto-lock after", "${s.autoLockSeconds}s", s.autoLockSeconds.toFloat(), 15f..600f) { v -> vm.update { setAutoLock(v.toInt()) } }
        }
        Toggle("Block screenshots", "Hides the app in recents and blocks screen capture", s.blockScreenshots) { v -> vm.update { setBlockScreenshots(v) } }
        DecoyPicker(s) { vm.setDecoy(it) }
        Nav("Export encrypted backup", "Saves chats and memories to a password-protected file") { exportLauncher.launch("velvet-backup.vbk") }
        Nav("Restore from backup", "Replaces chats and memories on this phone") { restoreLauncher.launch(arrayOf("*/*")) }
        Nav("Delete all data", "Chats, memories, profile and the encryption key") { deleteDialog = true }

        Header("Storage")
        Text("AI models: ${vm.modelSizeMb()} MB · chat database: ${"%.1f".format(vm.dbSizeMb())} MB",
            Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)

        Header("About")
        Text("Velvet ${BuildConfig.VERSION_NAME}", Modifier.padding(horizontal = 16.dp))
        Nav("Terms of use", null) { legal = TERMS_TEXT }
        Nav("Privacy policy", null) { legal = PRIVACY_TEXT }
        Nav("Licences", null) { legal = LICENCES }
        var updateUrl by remember(s.updateUrl) { mutableStateOf(s.updateUrl) }
        OutlinedTextField(updateUrl, { updateUrl = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), singleLine = true,
            label = { Text("Update check URL (optional, https)") })
        TextButton(onClick = { vm.update { setUpdateUrl(updateUrl) } }, modifier = Modifier.padding(horizontal = 8.dp)) { Text("Save update URL") }
        Spacer(Modifier.height(32.dp))
    }

    if (adultConfirm) {
        AlertDialog(
            onDismissRequest = { adultConfirm = false },
            title = { Text("Confirm you are 18+") },
            text = { Text("Adult content includes explicit sexual conversation between adults. Confirm you are 18 or older and want to turn it on.") },
            confirmButton = { TextButton(onClick = { adultConfirm = false; vm.update { setAgeVerified(); setAdult(true) } }) { Text("I'm 18+, turn on") } },
            dismissButton = { TextButton(onClick = { adultConfirm = false }) { Text("Cancel") } },
        )
    }
    if (pinDialog) {
        var pin by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { pinDialog = false },
            title = { Text("Set a PIN") },
            text = {
                OutlinedTextField(pin, { if (it.length <= 8) pin = it.filter(Char::isDigit) }, label = { Text("4–8 digits") },
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword))
            },
            confirmButton = { TextButton(onClick = { vm.setPin(pin); pinDialog = false }, enabled = pin.length >= 4) { Text("Save") } },
            dismissButton = { TextButton(onClick = { pinDialog = false }) { Text("Cancel") } },
        )
    }
    if (limitsDialog) {
        var text by remember { mutableStateOf(s.limits.joinToString("\n")) }
        AlertDialog(
            onDismissRequest = { limitsDialog = false },
            title = { Text("Never bring up") },
            text = { OutlinedTextField(text, { text = it }, label = { Text("One topic per line") }, minLines = 4) },
            confirmButton = { TextButton(onClick = { vm.update { setLimits(text.lines()) }; limitsDialog = false }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { limitsDialog = false }) { Text("Cancel") } },
        )
    }
    passwordFor?.let { (mode, uri) ->
        var pw by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { passwordFor = null },
            title = { Text(if (mode == "export") "Backup password" else "Enter backup password") },
            text = {
                Column {
                    if (mode == "export") Text("You'll need this password to restore. It can't be recovered.")
                    OutlinedTextField(pw, { pw = it }, visualTransformation = PasswordVisualTransformation(), label = { Text("Password") })
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (mode == "export") vm.export(uri, pw) else vm.restore(uri, pw)
                    passwordFor = null
                }, enabled = pw.length >= 6) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { passwordFor = null }) { Text("Cancel") } },
        )
    }
    if (deleteDialog) {
        var models by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { deleteDialog = false },
            title = { Text("Delete all data?") },
            text = {
                Column {
                    Text("All chats, memories, your profile, settings and the database key are erased. This cannot be undone.")
                    Row { Checkbox(models, { models = it }); Text("Also delete downloaded AI models", Modifier.padding(top = 12.dp)) }
                }
            },
            confirmButton = { TextButton(onClick = { deleteDialog = false; vm.deleteAll(models); onDataWiped() }) { Text("Delete everything") } },
            dismissButton = { TextButton(onClick = { deleteDialog = false }) { Text("Cancel") } },
        )
    }
    legal?.let { LegalDialog(it) { legal = null } }
}

@Composable
private fun Header(t: String) {
    Text(t, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.padding(start = 16.dp, top = 20.dp, bottom = 4.dp))
}

@Composable
private fun Toggle(title: String, sub: String?, value: Boolean, onChange: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = if (sub != null) { { Text(sub) } } else null,
        trailingContent = { Switch(value, onChange) },
        modifier = Modifier.clickable { onChange(!value) },
    )
}

@Composable
private fun Nav(title: String, sub: String?, onClick: () -> Unit) {
    ListItem(headlineContent = { Text(title) }, supportingContent = if (sub != null) { { Text(sub) } } else null, modifier = Modifier.clickable(onClick = onClick))
}

@Composable
private fun SliderRow(title: String, valueLabel: String, value: Float, range: ClosedFloatingPointRange<Float>, onDone: (Float) -> Unit) {
    var v by remember(value) { mutableFloatStateOf(value) }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row { Text(title, Modifier.weight(1f)); Text(valueLabel, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Slider(value = v, onValueChange = { v = it }, valueRange = range, onValueChangeFinished = { onDone(v) })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DecoyPicker(s: AppSettings, onPick: (String) -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text("App icon and name")
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            DecoyIcon.options.entries.forEachIndexed { i, (key, label) ->
                SegmentedButton(selected = s.decoyIcon == key, onClick = { onPick(key) },
                    shape = SegmentedButtonDefaults.itemShape(i, DecoyIcon.options.size)) { Text(label) }
            }
        }
    }
}

private const val LICENCES = """Open-source software used by Velvet:

• llama.cpp / ggml — MIT License
• Qwen models — Apache License 2.0 (see the model card of the file you downloaded)
• MiniLM embedding model — Apache License 2.0
• SQLCipher for Android — BSD-style licence (Zetetic LLC)
• AndroidX, Jetpack Compose, Room, WorkManager, Hilt/Dagger — Apache License 2.0
• Kotlin, kotlinx.coroutines, kotlinx.serialization — Apache License 2.0"""
