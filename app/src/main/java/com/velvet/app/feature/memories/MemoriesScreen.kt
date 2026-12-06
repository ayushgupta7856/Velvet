package com.velvet.app.feature.memories

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.velvet.app.core.data.db.MemoryEntity
import com.velvet.app.core.data.model.Persona
import com.velvet.app.core.data.repo.CharacterRepository
import com.velvet.app.core.data.repo.ChatRepository
import com.velvet.app.core.llm.LlmEngine
import com.velvet.app.core.memory.MemoryRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.util.Date
import java.util.Locale
import javax.inject.Inject

@HiltViewModel
class MemoriesViewModel @Inject constructor(
    handle: SavedStateHandle,
    characters: CharacterRepository,
    private val repo: MemoryRepository,
    private val chats: ChatRepository,
    private val engine: LlmEngine,
) : ViewModel() {
    val id: String = checkNotNull(handle["id"])
    var persona by mutableStateOf<Persona?>(null)
        private set
    val memories = repo.observe(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init { viewModelScope.launch { persona = characters.get(id) } }

    fun add(text: String) = viewModelScope.launch { repo.add(id, text, importance = 4) }
    fun edit(m: MemoryEntity, text: String) = viewModelScope.launch { repo.update(m, text) }
    fun delete(m: MemoryEntity) = viewModelScope.launch { repo.delete(m.id) }
    fun pin(m: MemoryEntity) = viewModelScope.launch { repo.setPinned(m, !m.pinned) }
    fun forgetEverything(done: () -> Unit) = viewModelScope.launch {
        chats.forgetEverything(id)
        engine.resetCache()
        done()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoriesScreen(onBack: () -> Unit, vm: MemoriesViewModel = hiltViewModel()) {
    val list by vm.memories.collectAsState()
    var query by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<MemoryEntity?>(null) }
    var adding by remember { mutableStateOf(false) }
    var confirmForget by remember { mutableStateOf(false) }
    val name = vm.persona?.name?.substringBefore(' ') ?: ""
    val fmt = remember { SimpleDateFormat("d MMM yyyy", Locale.getDefault()) }
    val shown = list.filter { query.isBlank() || it.text.contains(query, true) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("$name remembers") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back") } },
                actions = { TextButton(onClick = { confirmForget = true }) { Text("Forget everything") } },
            )
        },
        floatingActionButton = { FloatingActionButton(onClick = { adding = true }) { Icon(Icons.Default.Add, "Add memory") } },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(16.dp, 8.dp),
                leadingIcon = { Icon(Icons.Default.Search, null) }, placeholder = { Text("Search memories") }, singleLine = true)
            if (shown.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Nothing yet. $name learns about you as you chat.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                LazyColumn(contentPadding = PaddingValues(bottom = 88.dp)) {
                    items(shown, key = { it.id }) { m ->
                        ListItem(
                            headlineContent = { Text(m.text) },
                            supportingContent = {
                                val follow = m.followUpDay?.let { " · follow up ${LocalDate.ofEpochDay(it)}" } ?: ""
                                Text("${m.type} · importance ${m.importance} · ${fmt.format(Date(m.createdAt))}$follow")
                            },
                            trailingContent = {
                                Row {
                                    IconButton(onClick = { vm.pin(m) }) {
                                        Icon(if (m.pinned) Icons.Filled.PushPin else Icons.Outlined.PushPin, "Pin",
                                            tint = if (m.pinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
                                    }
                                    IconButton(onClick = { editing = m }) { Icon(Icons.Default.Edit, "Edit") }
                                    IconButton(onClick = { vm.delete(m) }) { Icon(Icons.Default.Delete, "Delete") }
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    if (adding || editing != null) {
        var text by remember(editing?.id) { mutableStateOf(editing?.text ?: "") }
        AlertDialog(
            onDismissRequest = { adding = false; editing = null },
            title = { Text(if (adding) "Add a memory" else "Edit memory") },
            text = { OutlinedTextField(text, { text = it }, placeholder = { Text("e.g. He loves filter coffee") }) },
            confirmButton = {
                TextButton(onClick = {
                    val e = editing
                    if (e != null) vm.edit(e, text) else vm.add(text)
                    adding = false; editing = null
                }, enabled = text.isNotBlank()) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { adding = false; editing = null }) { Text("Cancel") } },
        )
    }
    if (confirmForget) {
        AlertDialog(
            onDismissRequest = { confirmForget = false },
            title = { Text("Forget everything?") },
            text = { Text("This deletes every message and memory with $name. It can't be undone.") },
            confirmButton = { TextButton(onClick = { confirmForget = false; vm.forgetEverything(onBack) }) { Text("Forget", fontWeight = FontWeight.Bold) } },
            dismissButton = { TextButton(onClick = { confirmForget = false }) { Text("Cancel") } },
        )
    }
}
