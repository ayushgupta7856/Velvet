package com.velvet.app.feature.onboarding

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.velvet.app.BuildConfig
import com.velvet.app.core.data.model.UserProfile
import com.velvet.app.core.data.repo.Intensity
import com.velvet.app.feature.modelmanager.ModelManagerContent
import kotlinx.coroutines.delay

@Composable
fun SplashScreen(onReady: (Boolean) -> Unit, vm: OnboardingViewModel = hiltViewModel()) {
    LaunchedEffect(Unit) {
        delay(350)
        onReady(vm.onboarded())
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Velvet", style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
            Text("private · offline · 18+", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private val INTERESTS = listOf("Movies", "Music", "Cricket", "Gym", "Gaming", "Travel", "Food", "Books", "Tech", "Anime", "Cars", "Business", "Dance", "Fashion")
private val WANTS = listOf("Companionship", "Flirting", "Adult fun", "Health help", "Daily motivation", "Someone to talk to")

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun OnboardingScreen(onFinished: () -> Unit, vm: OnboardingViewModel = hiltViewModel()) {
    var step by rememberSaveable { mutableIntStateOf(0) }
    val steps = 6
    Scaffold { pad ->
        Column(Modifier.padding(pad).fillMaxSize().padding(horizontal = 24.dp)) {
            LinearProgressIndicator(progress = { (step + 1f) / steps }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 24.dp)) {
                when (step) {
                    0 -> WelcomeStep { step = 1 }
                    1 -> AgeStep(vm) { step = 2 }
                    2 -> ProfileStep(vm) { step = 3 }
                    3 -> ContentStep(vm) { step = 4 }
                    4 -> LockStep(vm) { step = 5 }
                    else -> ModelStep { vm.finish(onFinished) }
                }
            }
        }
    }
}

@Composable
private fun WelcomeStep(next: () -> Unit) {
    Text("Welcome to Velvet", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(16.dp))
    Bullet(Icons.Default.Lock, "Private", "Every chat is generated and stored on your phone. Nothing is uploaded, ever.")
    Bullet(Icons.Default.WifiOff, "Offline", "After a one-time model download, Velvet works in airplane mode.")
    Bullet(Icons.Default.Favorite, "Adults only", "Velvet is for verified adults aged 18 or older.")
    Spacer(Modifier.height(32.dp))
    Button(onClick = next, modifier = Modifier.fillMaxWidth()) { Text("Get started") }
}

@Composable
private fun Bullet(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, body: String) {
    Row(Modifier.padding(vertical = 10.dp)) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(12.dp))
        Column {
            Text(title, fontWeight = FontWeight.SemiBold)
            Text(body, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun AgeStep(vm: OnboardingViewModel, next: () -> Unit) {
    var d by remember { mutableStateOf("") }
    var m by remember { mutableStateOf("") }
    var y by remember { mutableStateOf("") }
    var confirmed by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var showTerms by remember { mutableStateOf(false) }
    Text("Confirm your age", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
    Text("Enter your date of birth. We only store that you are verified, never the date itself.",
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(16.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val num = KeyboardOptions(keyboardType = KeyboardType.Number)
        OutlinedTextField(d, { if (it.length <= 2) d = it.filter(Char::isDigit) }, Modifier.weight(1f), label = { Text("DD") }, keyboardOptions = num, singleLine = true)
        OutlinedTextField(m, { if (it.length <= 2) m = it.filter(Char::isDigit) }, Modifier.weight(1f), label = { Text("MM") }, keyboardOptions = num, singleLine = true)
        OutlinedTextField(y, { if (it.length <= 4) y = it.filter(Char::isDigit) }, Modifier.weight(1.5f), label = { Text("YYYY") }, keyboardOptions = num, singleLine = true)
    }
    Spacer(Modifier.height(12.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(confirmed, { confirmed = it })
        Text("I am 18 or older and I accept the ")
        TextButton(onClick = { showTerms = true }, contentPadding = PaddingValues(0.dp)) { Text("terms") }
    }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    Spacer(Modifier.height(24.dp))
    Button(
        onClick = {
            error = vm.verifyAge(d.toIntOrNull(), m.toIntOrNull(), y.toIntOrNull(), confirmed)
            if (error == null) next()
        },
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Verify") }
    if (showTerms) LegalDialog(TERMS_TEXT) { showTerms = false }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfileStep(vm: OnboardingViewModel, next: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var age by remember { mutableStateOf("") }
    var city by remember { mutableStateOf("") }
    val interests = remember { mutableStateListOf<String>() }
    val wants = remember { mutableStateListOf<String>() }
    Text("About you", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
    Text("Characters use this to know you. You can change it any time.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(16.dp))
    OutlinedTextField(name, { name = it.take(30) }, Modifier.fillMaxWidth(), label = { Text("Name or nickname") }, singleLine = true)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(age, { age = it.filter(Char::isDigit).take(3) }, Modifier.weight(1f), label = { Text("Age") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true)
        OutlinedTextField(city, { city = it.take(40) }, Modifier.weight(2f), label = { Text("City (optional)") }, singleLine = true)
    }
    Spacer(Modifier.height(16.dp))
    Text("Interests", fontWeight = FontWeight.SemiBold)
    ChipGroup(INTERESTS, interests)
    Spacer(Modifier.height(12.dp))
    Text("What are you looking for?", fontWeight = FontWeight.SemiBold)
    ChipGroup(WANTS.filter { BuildConfig.ADULT_ENABLED || it != "Adult fun" }, wants)
    Spacer(Modifier.height(24.dp))
    Button(
        onClick = {
            vm.saveProfile(UserProfile(name = name.trim(), age = age.toIntOrNull()?.takeIf { it >= 18 }, city = city.trim(),
                interests = interests.toList(), wants = wants.toList()))
            next()
        },
        enabled = name.isNotBlank(),
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Continue") }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChipGroup(options: List<String>, selected: MutableList<String>) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { o ->
            FilterChip(
                selected = o in selected,
                onClick = { if (o in selected) selected.remove(o) else selected.add(o) },
                label = { Text(o) },
            )
        }
    }
}

@Composable
private fun ContentStep(vm: OnboardingViewModel, next: () -> Unit) {
    var adult by remember { mutableStateOf(false) }
    var intensity by remember { mutableStateOf(Intensity.ROMANTIC) }
    Text("Content preferences", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(16.dp))
    if (BuildConfig.ADULT_ENABLED) {
        ListItem(
            headlineContent = { Text("Adult content") },
            supportingContent = { Text("Unlocks adult partners and explicit conversation. You can change this later in Settings.") },
            trailingContent = { Switch(adult, { adult = it }) },
        )
        if (adult) {
            Text("Intensity", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 12.dp))
            IntensityPicker(intensity) { intensity = it }
        }
    } else {
        Text("This version of Velvet contains companion characters only.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Spacer(Modifier.height(24.dp))
    Button(onClick = { vm.saveContent(adult, intensity); next() }, modifier = Modifier.fillMaxWidth()) { Text("Continue") }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IntensityPicker(value: Intensity, onChange: (Intensity) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        Intensity.entries.forEachIndexed { i, it ->
            SegmentedButton(
                selected = value == it,
                onClick = { onChange(it) },
                shape = SegmentedButtonDefaults.itemShape(i, Intensity.entries.size),
            ) { Text(it.name.lowercase().replaceFirstChar(Char::uppercase)) }
        }
    }
}

@Composable
private fun LockStep(vm: OnboardingViewModel, next: () -> Unit) {
    var pin by remember { mutableStateOf("") }
    var pin2 by remember { mutableStateOf("") }
    var bio by remember { mutableStateOf(true) }
    Text("Lock the app", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
    Text("Strongly recommended: keeps your chats private if someone else picks up your phone.",
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(16.dp))
    val opts = KeyboardOptions(keyboardType = KeyboardType.NumberPassword)
    OutlinedTextField(pin, { if (it.length <= 8) pin = it.filter(Char::isDigit) }, Modifier.fillMaxWidth(),
        label = { Text("PIN (4–8 digits)") }, visualTransformation = PasswordVisualTransformation(), keyboardOptions = opts, singleLine = true)
    OutlinedTextField(pin2, { if (it.length <= 8) pin2 = it.filter(Char::isDigit) }, Modifier.fillMaxWidth(),
        label = { Text("Repeat PIN") }, visualTransformation = PasswordVisualTransformation(), keyboardOptions = opts, singleLine = true,
        isError = pin2.isNotEmpty() && pin2 != pin)
    ListItem(headlineContent = { Text("Also unlock with fingerprint / face") }, trailingContent = { Switch(bio, { bio = it }) })
    Spacer(Modifier.height(24.dp))
    Button(onClick = { vm.savePin(pin, bio); next() }, enabled = pin.length >= 4 && pin == pin2, modifier = Modifier.fillMaxWidth()) {
        Text("Set PIN")
    }
    TextButton(onClick = next, modifier = Modifier.fillMaxWidth()) { Text("Skip for now") }
}

@Composable
private fun ModelStep(finish: () -> Unit) {
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    Text("Download the AI", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
    Text("One-time download. The model runs on your phone, so chats never leave it. You can browse characters while it downloads.",
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(12.dp))
    ModelManagerContent(compact = true)
    Spacer(Modifier.height(16.dp))
    Button(onClick = finish, modifier = Modifier.fillMaxWidth()) { Text("Meet the characters") }
}

@Composable
fun LegalDialog(text: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { Text(text, textAlign = TextAlign.Start) } },
    )
}

const val TERMS_TEXT = """Terms of use (summary)

• You must be 18 or older to use Velvet.
• All characters are fictional adults aged 21+. Any resemblance to real people is unintended.
• Content involving minors, real identifiable people, or instructions for real-world harm is not allowed and is blocked.
• Replies are generated by an AI model on your phone and can be wrong. Health information is general, not medical advice: see a doctor for symptoms.
• If you are in crisis, call Tele-MANAS 14416 (India) or your local emergency number.
• You are responsible for keeping your device and backups secure.

Grievance officer / reports: see the website you downloaded Velvet from."""

const val PRIVACY_TEXT = """Privacy policy (summary)

• Velvet makes no network requests while you chat. Messages, memories and your profile are generated and stored only on this phone, in an encrypted database.
• The only network access is downloading model files (and, if enabled, licence checks). No analytics or crash-reporting SDKs are included.
• Age verification stores only "verified: yes" and the date, never your birth date.
• Backups are encrypted with your password and saved where you choose.
• "Delete all data" removes chats, memories, your profile and the encryption key."""
