package com.velvet.app.feature.create

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.velvet.app.core.data.model.Category
import com.velvet.app.core.data.model.Persona
import com.velvet.app.core.data.model.Schedule
import com.velvet.app.core.data.repo.CharacterRepository
import com.velvet.app.core.safety.SafetyGate
import com.velvet.app.core.voice.VoiceEngine
import com.velvet.app.core.voice.VoicePlayer
import com.velvet.app.core.voice.VoiceStyle
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.random.Random

@HiltViewModel
class CreateCharacterViewModel @Inject constructor(
    handle: SavedStateHandle,
    private val characters: CharacterRepository,
    private val safety: SafetyGate,
    private val voice: VoiceEngine,
    private val player: VoicePlayer,
) : ViewModel() {
    private val editId: String? = handle.get<String>("id")?.takeIf { it.isNotBlank() && it != "new" }
    var existing by mutableStateOf<Persona?>(null)
        private set
    var loaded by mutableStateOf(editId == null)
        private set
    var error by mutableStateOf<String?>(null)

    init {
        if (editId != null) viewModelScope.launch { existing = characters.get(editId); loaded = true }
    }

    fun voiceInstalled() = voice.isInstalled()

    fun preview(voiceName: String, speed: Float) = viewModelScope.launch {
        runCatching {
            val p = Persona(id = "preview", name = "Preview", age = 25, category = "girlfriend", occupation = "", city = "",
                tagline = "", personality = "", speakingStyle = "", backstory = "", relationship = "", greeting = "",
                voice = voiceName, voiceSpeed = speed)
            val clip = voice.speak(p, "Hey you... so, this is how I sound. Do you like it?", VoiceStyle.SEDUCTIVE, "preview.wav")
            player.play(clip.path)
        }.onFailure { error = "Voice preview failed: ${it.message}" }
    }

    /** Validates and saves. Returns the id, or null with [error] set. */
    suspend fun save(p: Persona): String? {
        error = when {
            p.name.isBlank() -> "Give her a name"
            p.age < 21 -> "Characters must be 21 or older"
            p.age > 80 -> "Please enter a realistic age"
            safety.isRealPersonName(p.name) -> "Characters can't be named after real, famous people"
            listOf(p.personality, p.backstory, p.appearance, p.tagline, p.relationship).any { safety.describesMinor(it) } ->
                "Characters must be described as adults"
            p.greeting.isBlank() -> "Write her first message"
            else -> null
        }
        if (error != null) return null
        characters.saveCustom(p)
        return p.id
    }

    fun delete(done: () -> Unit) = viewModelScope.launch { editId?.let { characters.deleteCustom(it) }; done() }
    val isEditing get() = editId != null
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreateCharacterScreen(onBack: () -> Unit, onSaved: (String) -> Unit, vm: CreateCharacterViewModel = hiltViewModel()) {
    if (!vm.loaded) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }; return }
    val e = vm.existing
    var name by remember { mutableStateOf(e?.name ?: "") }
    var age by remember { mutableStateOf(e?.age?.toString() ?: "25") }
    var category by remember { mutableStateOf(e?.categoryEnum ?: Category.GIRLFRIEND) }
    var occupation by remember { mutableStateOf(e?.occupation ?: "") }
    var city by remember { mutableStateOf(e?.city ?: "") }
    var tagline by remember { mutableStateOf(e?.tagline ?: "") }
    var personality by remember { mutableStateOf(e?.personality ?: "") }
    var style by remember { mutableStateOf(e?.speakingStyle ?: "") }
    var backstory by remember { mutableStateOf(e?.backstory ?: "") }
    var interests by remember { mutableStateOf(e?.interests?.joinToString(", ") ?: "") }
    var relationship by remember { mutableStateOf(e?.relationship ?: "") }
    var appearance by remember { mutableStateOf(e?.appearance ?: "") }
    var greeting by remember { mutableStateOf(e?.greeting ?: "") }
    var level by remember { mutableStateOf(e?.contentLevel ?: "romantic") }
    var voiceName by remember { mutableStateOf(e?.voice ?: "af_bella") }
    var voiceSpeed by remember { mutableFloatStateOf(e?.voiceSpeed ?: 1f) }
    var petNames by remember { mutableStateOf(e?.petNames?.joinToString(", ") ?: "") }
    var confirmDelete by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Scaffold(topBar = {
        TopAppBar(
            title = { Text(if (vm.isEditing) "Edit character" else "Create a character") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back") } },
            actions = { if (vm.isEditing) TextButton(onClick = { confirmDelete = true }) { Text("Delete") } },
        )
    }) { pad ->
        Column(Modifier.padding(pad).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("She's an original adult character (21+). Real people's names aren't allowed.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it.take(30) }, Modifier.weight(2f), label = { Text("Name") }, singleLine = true)
                OutlinedTextField(age, { age = it.filter(Char::isDigit).take(2) }, Modifier.weight(1f), label = { Text("Age") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true)
            }
            Text("Type", fontWeight = FontWeight.SemiBold)
            ChoiceRow(Category.entries.map { it.label }, category.label) { l -> category = Category.entries.first { it.label == l } }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(occupation, { occupation = it }, Modifier.weight(1f), label = { Text("Job") }, singleLine = true)
                OutlinedTextField(city, { city = it }, Modifier.weight(1f), label = { Text("City") }, singleLine = true)
            }
            OutlinedTextField(tagline, { tagline = it }, Modifier.fillMaxWidth(), label = { Text("One-line description") })
            OutlinedTextField(personality, { personality = it }, Modifier.fillMaxWidth(), label = { Text("Personality") }, minLines = 2)
            OutlinedTextField(style, { style = it }, Modifier.fillMaxWidth(), label = { Text("How she texts") }, minLines = 2)
            OutlinedTextField(backstory, { backstory = it }, Modifier.fillMaxWidth(), label = { Text("Backstory") }, minLines = 2)
            OutlinedTextField(relationship, { relationship = it }, Modifier.fillMaxWidth(), label = { Text("Her relationship with you") })
            OutlinedTextField(interests, { interests = it }, Modifier.fillMaxWidth(), label = { Text("Interests (comma separated)") })
            OutlinedTextField(petNames, { petNames = it }, Modifier.fillMaxWidth(), label = { Text("What she calls you (comma separated)") })
            OutlinedTextField(appearance, { appearance = it }, Modifier.fillMaxWidth(), minLines = 2,
                label = { Text("Her look (hair, eyes, skin, body, style) — used for her photos") })
            Text("How bold is she?", fontWeight = FontWeight.SemiBold)
            ChoiceRow(listOf("none", "romantic", "flirty", "explicit"), level) { level = it }
            Text("Voice", fontWeight = FontWeight.SemiBold)
            ChoiceRow(VoiceEngine.FEMALE_VOICES, voiceName) { voiceName = it }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Speed ${"%.2f".format(voiceSpeed)}", Modifier.width(96.dp))
                Slider(voiceSpeed, { voiceSpeed = it }, valueRange = 0.8f..1.2f, modifier = Modifier.weight(1f))
                IconButton(onClick = { vm.preview(voiceName, voiceSpeed) }, enabled = vm.voiceInstalled()) {
                    Icon(Icons.Default.PlayArrow, "Preview voice")
                }
            }
            OutlinedTextField(greeting, { greeting = it }, Modifier.fillMaxWidth(), label = { Text("Her first message to you") }, minLines = 2)
            vm.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(onClick = {
                val p = Persona(
                    id = e?.id ?: "custom_${System.currentTimeMillis()}",
                    name = name.trim(), age = age.toIntOrNull() ?: 0, category = category.key,
                    occupation = occupation.trim(), city = city.trim(), tagline = tagline.trim().ifBlank { "Made by you" },
                    personality = personality.trim(), speakingStyle = style.trim(), backstory = backstory.trim(),
                    interests = interests.split(",").map { it.trim() }.filter { it.isNotEmpty() },
                    relationship = relationship.trim().ifBlank { category.label }, contentLevel = level,
                    temperature = if (level == "explicit" || level == "flirty") 0.95f else 0.85f,
                    accentColor = e?.accentColor ?: listOf("#FF6FA3", "#C77DFF", "#F72585", "#4CC9F0", "#FFB347", "#06D6A0").random(),
                    greeting = greeting.trim(), schedule = e?.schedule ?: Schedule(),
                    petNames = petNames.split(",").map { it.trim() }.filter { it.isNotEmpty() },
                    scenarios = e?.scenarios ?: emptyList(),
                    voice = voiceName, voiceSpeed = voiceSpeed,
                    appearance = appearance.trim(), imageSeed = e?.imageSeed ?: Random.nextLong(1, 2_000_000_000),
                    custom = true,
                )
                scope.launch { vm.save(p)?.let(onSaved) }
            }, modifier = Modifier.fillMaxWidth()) { Text("Save") }
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this character?") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; vm.delete(onBack) }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChoiceRow(options: List<String>, selected: String, onPick: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { o -> FilterChip(selected = o == selected, onClick = { onPick(o) }, label = { Text(o) }) }
    }
}
