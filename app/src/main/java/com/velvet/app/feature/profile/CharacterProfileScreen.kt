package com.velvet.app.feature.profile

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.velvet.app.core.data.model.Persona
import com.velvet.app.core.data.repo.CharacterRepository
import com.velvet.app.core.data.repo.ChatRepository
import com.velvet.app.core.relationship.RelationshipEngine
import com.velvet.app.ui.Avatar
import com.velvet.app.ui.rememberPortrait
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ProfileViewModel @Inject constructor(
    handle: SavedStateHandle,
    private val characters: CharacterRepository,
    private val chats: ChatRepository,
    val relationship: RelationshipEngine,
    controller: com.velvet.app.core.chat.ChatController,
) : ViewModel() {
    val id: String = checkNotNull(handle["id"])
    var persona by mutableStateOf<Persona?>(null)
        private set
    val state = chats.observeState(id)

    init {
        viewModelScope.launch { persona = characters.get(id) }
        // Start reading her into the model while he looks at her profile: the first reply is faster.
        controller.prefill(id)
    }
    fun toggleFavourite() = viewModelScope.launch { chats.toggleFavourite(id) }
    fun setProactive(on: Boolean) = viewModelScope.launch { chats.updateState(id) { it.copy(proactiveEnabled = on) } }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CharacterProfileScreen(
    onBack: () -> Unit,
    onChat: (String, Int) -> Unit,
    onMemories: (String) -> Unit,
    onEdit: (String) -> Unit = {},
    vm: ProfileViewModel = hiltViewModel(),
) {
    val p = vm.persona
    val st by vm.state.collectAsState(initial = null)
    Scaffold(topBar = {
        TopAppBar(
            title = {},
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back") } },
            actions = {
                if (p?.custom == true) TextButton(onClick = { onEdit(p.id) }) { Text("Edit") }
                IconButton(onClick = { vm.toggleFavourite() }) {
                    Icon(if (st?.favourite == true) Icons.Default.Favorite else Icons.Default.FavoriteBorder, "Favourite")
                }
            },
        )
    }) { pad ->
        if (p == null) {
            Box(Modifier.padding(pad).fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        } else {
            val accent = Color(p.accent)
            val portrait = rememberPortrait(p)
            var viewing by remember { mutableStateOf(false) }
            if (viewing && portrait != null) com.velvet.app.ui.ImageViewer(portrait, p.name) { viewing = false }
            Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
                if (portrait != null) {
                    Image(portrait, p.name, Modifier.fillMaxWidth().aspectRatio(0.8f).clip(RoundedCornerShape(20.dp))
                        .clickable { viewing = true },
                        contentScale = ContentScale.Crop)
                    Spacer(Modifier.height(16.dp))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Avatar(p, 88.dp, modifier = Modifier.clickable { viewing = true })
                    Spacer(Modifier.width(16.dp))
                    Column {
                        Text("${p.name}, ${p.age}", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        Text("${p.occupation} · ${p.city}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("${p.categoryEnum.label} · ${vm.relationship.availability(p, lastActiveAt = st?.lastUserMessageAt ?: 0L).label}", color = accent)
                    }
                }
                Spacer(Modifier.height(16.dp))
                Text("“${p.tagline}”", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(12.dp))
                Section("Personality", p.personality)
                Section("How she texts", p.speakingStyle)
                Section("Story", p.backstory)
                if (p.interests.isNotEmpty()) {
                    Text("Interests", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        p.interests.forEach { AssistChip(onClick = {}, label = { Text(it) }) }
                    }
                }
                st?.let { s ->
                    if (s.lastInteraction > 0) {
                        Spacer(Modifier.height(8.dp))
                        Text("Your bond: ${vm.relationship.affectionLabel(s.affection)} · mood: ${s.mood}",
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        LinearProgressIndicator(progress = { s.affection / 100f }, color = accent, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                    }
                }
                Spacer(Modifier.height(20.dp))
                Button(onClick = { onChat(p.id, -1) }, modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = accent)) { Text("Chat with ${p.name.substringBefore(' ')}") }
                if (p.scenarios.isNotEmpty()) {
                    Text("Scenarios", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 16.dp, bottom = 4.dp))
                    p.scenarios.forEachIndexed { i, sc ->
                        OutlinedCard(onClick = { onChat(p.id, i) }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                            Column(Modifier.padding(12.dp)) {
                                Text(sc.title, fontWeight = FontWeight.SemiBold)
                                Text(sc.prompt, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { onMemories(p.id) }, modifier = Modifier.fillMaxWidth()) { Text("What ${p.name.substringBefore(' ')} remembers") }
                ListItem(
                    headlineContent = { Text("Messages from ${p.name.substringBefore(' ')}") },
                    supportingContent = { Text("Lets her text you first sometimes") },
                    trailingContent = { Switch(st?.proactiveEnabled ?: true, { vm.setProactive(it) }) },
                )
            }
        }
    }
}

@Composable
private fun Section(title: String, body: String) {
    Text(title, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
    Text(body, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
