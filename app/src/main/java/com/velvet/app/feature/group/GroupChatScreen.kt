package com.velvet.app.feature.group

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.velvet.app.core.data.db.GroupDao
import com.velvet.app.core.data.db.GroupEntity
import com.velvet.app.core.data.db.MessageEntity
import com.velvet.app.core.data.model.Persona
import com.velvet.app.core.data.repo.CharacterRepository
import com.velvet.app.core.data.repo.ChatRepository
import com.velvet.app.core.llm.LlmEngine
import com.velvet.app.core.llm.LlmException
import com.velvet.app.core.llm.ReplyGenerator
import com.velvet.app.core.safety.InputVerdict
import com.velvet.app.core.safety.SafetyGate
import com.velvet.app.ui.Avatar
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.random.Random

@HiltViewModel
class GroupChatViewModel @Inject constructor(
    handle: SavedStateHandle,
    private val groups: GroupDao,
    private val characters: CharacterRepository,
    private val chats: ChatRepository,
    private val generator: ReplyGenerator,
    private val engine: LlmEngine,
    private val safety: SafetyGate,
    private val controller: com.velvet.app.core.chat.ChatController,
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context,
) : ViewModel() {
    val id: String = checkNotNull(handle["id"])
    var group by mutableStateOf<GroupEntity?>(null)
        private set
    var members by mutableStateOf<List<Persona>>(emptyList())
        private set
    val messages = chats.observeMessages(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    var typingId by mutableStateOf<String?>(null)
        private set
    var streaming by mutableStateOf<String?>(null)
        private set
    var error by mutableStateOf<String?>(null)
    private var job: Job? = null
    val busy get() = job?.isActive == true

    init {
        viewModelScope.launch {
            val g = groups.get(id) ?: return@launch
            group = g
            members = g.members.mapNotNull { characters.get(it) }
            if (chats.count(id) == 0) {
                members.firstOrNull()?.let { chats.addGroupReply(id, it.id, "Hiii! So we're all here now 😄 what's the plan?") }
            }
        }
    }

    fun persona(id: String?) = members.firstOrNull { it.id == id }

    /** Who answers him first: anyone named in the message, otherwise most of the group. */
    private fun responders(msg: String): List<Persona> {
        val named = members.filter { msg.contains(it.name.substringBefore(' '), ignoreCase = true) }
        if (named.isNotEmpty()) return named
        val shuffled = members.shuffled()
        return if (shuffled.size >= 3 && Random.nextFloat() < 0.5f) shuffled else shuffled.take(minOf(2, shuffled.size))
    }

    /** Set when he sends more while the girls are still answering: they answer again afterwards. */
    @Volatile private var again = false
    var sending by mutableStateOf(false)
        private set

    /** He can always send; messages sent while they reply are answered in the next round. */
    fun send(text: String) {
        val msg = text.trim()
        if (msg.isEmpty() || members.isEmpty()) return
        controller.scope.launch {
            chats.addUser(id, msg)
            controller.rememberQuickFacts(members.map { it.id }, msg)
        }
        if (job?.isActive == true) { again = true; return }
        // Runs in the app-wide scope (kept alive by a foreground service): replies finish even
        // if he leaves the group or closes the app.
        controller.beginWork()
        job = controller.scope.launch {
            sending = true
            try {
                do {
                    again = false
                    round(chats.recent(id, 6).lastOrNull { it.fromUser }?.text ?: msg)
                } while (again)
                com.velvet.app.core.memory.MemoryWorker.schedule(appContext, id, immediate = false)
            } catch (e: LlmException) {
                error = e.message
            } catch (e: Exception) {
                error = "Something went wrong: ${e.message}"
            } finally {
                typingId = null
                streaming = null
                sending = false
                controller.endWork()
            }
        }
    }

    private suspend fun round(msg: String) {
        delay(300)
        val v = safety.checkInput(msg, members.first(), null)
        if (v !is InputVerdict.Allow) {
            val reply = if (v is InputVerdict.Crisis) v.reply else (v as InputVerdict.Deflect).reply
            chats.addGroupReply(id, members.first().id, reply)
            return
        }
        var lastSpeaker: Persona? = null
        var count = 0
        for (p in responders(msg)) {
            typingId = p.id
            val reply = generator.generateGroup(id, p, members, generator.window(id), reactTo = "him")
            if (reply.isNotBlank()) { chats.addGroupReply(id, p.id, reply); lastSpeaker = p; count++ }
            if (again) return
        }
        // The girls also talk to each other: sometimes one reacts to what another just said.
        while (members.size > 1 && count < 4 && lastSpeaker != null && !again && Random.nextFloat() < 0.45f) {
            val other = members.filter { it.id != lastSpeaker!!.id }.random()
            typingId = other.id
            delay(600)
            val reply = generator.generateGroup(id, other, members, generator.window(id), reactTo = lastSpeaker!!.name.substringBefore(' '))
            if (reply.isBlank()) break
            chats.addGroupReply(id, other.id, reply)
            lastSpeaker = other
            count++
        }
    }

    fun stop() { engine.stop(); job?.cancel() }

    fun delete(done: () -> Unit) = viewModelScope.launch {
        chats.clearChat(id, keepMemories = true)
        groups.delete(id)
        done()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupChatScreen(onBack: () -> Unit, vm: GroupChatViewModel = hiltViewModel()) {
    val messages by vm.messages.collectAsState()
    var input by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    LaunchedEffect(messages.size, vm.streaming?.length) {
        val n = messages.size + if (vm.typingId != null) 1 else 0
        if (n > 0) list.animateScrollToItem(n - 1)
    }
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back") } },
                title = {
                    Column {
                        Text(vm.group?.name ?: "Group")
                        val typing = vm.persona(vm.typingId)?.name?.substringBefore(' ')
                        Text(typing?.let { "$it is typing…" } ?: vm.members.joinToString { it.name.substringBefore(' ') },
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                },
                actions = {
                    TextButton(onClick = { menu = true }) { Text("Delete") }
                },
            )
        },
        bottomBar = {
            Row(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(8.dp), verticalAlignment = Alignment.Bottom) {
                OutlinedTextField(input, { input = it }, Modifier.weight(1f), maxLines = 5, shape = RoundedCornerShape(24.dp),
                    placeholder = { Text("Message the group") })
                Spacer(Modifier.width(8.dp))
                FilledIconButton(onClick = { vm.send(input); input = "" }, enabled = input.isNotBlank(), modifier = Modifier.size(52.dp)) {
                    Icon(Icons.Default.Send, "Send")
                }
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            vm.error?.let { Text(it, Modifier.padding(12.dp), color = MaterialTheme.colorScheme.error) }
            LazyColumn(state = list, modifier = Modifier.weight(1f), contentPadding = PaddingValues(12.dp)) {
                items(messages, key = { it.id }) { m -> GroupBubble(m, vm.persona(m.speakerId)) }
                vm.typingId?.let { tid ->
                    item {
                        val p = vm.persona(tid)
                        GroupBubble(MessageEntity(id = -1, characterId = vm.id, fromUser = false, text = vm.streaming?.ifBlank { null } ?: "…", speakerId = tid), p)
                    }
                }
            }
        }
    }
    if (menu) {
        AlertDialog(
            onDismissRequest = { menu = false },
            title = { Text("Delete this group?") },
            confirmButton = { TextButton(onClick = { menu = false; vm.delete(onBack) }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { menu = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun GroupBubble(m: MessageEntity, p: Persona?) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = if (m.fromUser) Arrangement.End else Arrangement.Start) {
        if (!m.fromUser && p != null) { Avatar(p, 32.dp); Spacer(Modifier.width(6.dp)) }
        val accent = p?.let { Color(it.accent) } ?: MaterialTheme.colorScheme.primary
        Column(
            Modifier.widthIn(max = 280.dp).clip(RoundedCornerShape(16.dp))
                .background(if (m.fromUser) MaterialTheme.colorScheme.primary.copy(alpha = 0.85f) else MaterialTheme.colorScheme.surfaceVariant)
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            if (!m.fromUser && p != null) Text(p.name.substringBefore(' '), color = accent, fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.labelMedium)
            Text(m.text, color = if (m.fromUser) Color.White else MaterialTheme.colorScheme.onSurface)
        }
    }
}
