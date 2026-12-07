package com.velvet.app.feature.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.velvet.app.core.data.db.ChatPreview
import com.velvet.app.core.data.db.ConversationStateEntity
import com.velvet.app.core.data.db.GroupDao
import com.velvet.app.core.update.UpdateChecker
import androidx.compose.ui.platform.LocalUriHandler
import com.velvet.app.core.data.db.GroupEntity
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.velvet.app.core.data.model.Category
import com.velvet.app.core.data.model.Persona
import com.velvet.app.core.data.repo.CharacterRepository
import com.velvet.app.core.data.repo.ChatRepository
import com.velvet.app.core.llm.ModelManager
import com.velvet.app.core.relationship.Availability
import com.velvet.app.core.relationship.RelationshipEngine
import com.velvet.app.feature.settings.SettingsScreen
import com.velvet.app.ui.Avatar
import com.velvet.app.ui.rememberPortrait
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

data class HomeItem(val persona: Persona, val state: ConversationStateEntity?, val availability: Availability)

@HiltViewModel
class HomeViewModel @Inject constructor(
    characters: CharacterRepository,
    private val chats: ChatRepository,
    private val relationship: RelationshipEngine,
    private val modelManager: ModelManager,
    private val groupDao: GroupDao,
    private val updates: UpdateChecker,
    controller: com.velvet.app.core.chat.ChatController,
) : ViewModel() {
    /** Who is typing right now (replies run in the background). */
    val status = controller.status
    var update by mutableStateOf<UpdateChecker.UpdateInfo?>(null)
        private set
    init { viewModelScope.launch { update = updates.check() } }
    fun dismissUpdate() { update = null }

    val groups: StateFlow<List<GroupEntity>> = groupDao.observe().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun createGroup(name: String, ids: List<String>, open: (String) -> Unit) = viewModelScope.launch {
        val id = "group_${System.currentTimeMillis()}"
        groupDao.upsert(GroupEntity(id, name.ifBlank { "Group chat" }, ids.joinToString(",")))
        open(id)
    }

    val items: StateFlow<List<HomeItem>> = combine(characters.visible, chats.observeStates()) { list, states ->
        val byId = states.associateBy { it.characterId }
        list.map { HomeItem(it, byId[it.id], relationship.availability(it, lastActiveAt = byId[it.id]?.lastUserMessageAt ?: 0L)) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val previews: StateFlow<List<Pair<HomeItem, ChatPreview>>> = combine(items, chats.previews()) { items, previews ->
        val byId = items.associateBy { it.persona.id }
        previews.mapNotNull { p -> byId[p.characterId]?.let { it to p } }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val upgradeStatus = modelManager.upgradeStatus
    var hasModel by mutableStateOf(true)
        private set

    fun refreshModel() = viewModelScope.launch { hasModel = modelManager.hasChatModel() }
    fun toggleFavourite(id: String) = viewModelScope.launch { chats.toggleFavourite(id) }
}

@Composable
fun HomeScreen(
    onOpenCharacter: (String) -> Unit,
    onOpenChat: (String) -> Unit,
    onOpenModels: () -> Unit,
    onOpenUserProfile: () -> Unit,
    onDataWiped: () -> Unit,
    onCreateCharacter: () -> Unit,
    onOpenGroup: (String) -> Unit = {},
    vm: HomeViewModel = hiltViewModel(),
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(tab) { vm.refreshModel() }
    Scaffold(
        floatingActionButton = {
            if (tab == 0) ExtendedFloatingActionButton(onClick = onCreateCharacter, icon = { Icon(Icons.Default.Add, null) }, text = { Text("Create") })
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(tab == 0, { tab = 0 }, { Icon(Icons.Default.People, null) }, label = { Text("Characters") })
                NavigationBarItem(tab == 1, { tab = 1 }, {
                    val unread = vm.items.collectAsState().value.sumOf { it.state?.unread ?: 0 }
                    BadgedBox(badge = { if (unread > 0) Badge { Text("$unread") } }) { Icon(Icons.Default.Chat, null) }
                }, label = { Text("Chats") })
                NavigationBarItem(tab == 2, { tab = 2 }, { Icon(Icons.Default.Settings, null) }, label = { Text("Settings") })
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad)) {
            when (tab) {
                0 -> CharactersTab(vm, onOpenCharacter, onOpenModels)
                1 -> ChatsTab(vm, onOpenChat, onOpenGroup)
                else -> SettingsScreen(onOpenModels = onOpenModels, onOpenUserProfile = onOpenUserProfile, onDataWiped = onDataWiped)
            }
        }
    }
}

private sealed class Filter(val label: String) {
    data object All : Filter("All")
    data object Online : Filter("Online now")
    data object Favourites : Filter("Favourites")
    data class Cat(val c: Category) : Filter(c.label)
}

@Composable
private fun CharactersTab(vm: HomeViewModel, onOpen: (String) -> Unit, onOpenModels: () -> Unit) {
    val items by vm.items.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var filterIndex by rememberSaveable { mutableIntStateOf(0) }
    val cats = items.map { it.persona.categoryEnum }.distinct().sortedBy { it.ordinal }
    val filters = listOf(Filter.All, Filter.Online, Filter.Favourites) + cats.map { Filter.Cat(it) }
    val filter = filters.getOrElse(filterIndex) { Filter.All }
    val shown = items.filter { item ->
        val p = item.persona
        val matchQ = query.isBlank() || listOf(p.name, p.tagline, p.occupation, p.city).any { it.contains(query, true) }
        val matchF = when (filter) {
            Filter.All -> true
            Filter.Online -> item.availability == Availability.ONLINE
            Filter.Favourites -> item.state?.favourite == true
            is Filter.Cat -> p.categoryEnum == filter.c
        }
        matchQ && matchF
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Text("Velvet", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 16.dp, top = 12.dp))
        vm.update?.let { u ->
            val uri = LocalUriHandler.current
            Card(Modifier.fillMaxWidth().padding(16.dp, 8.dp).clickable { uri.openUri(u.url); vm.dismissUpdate() }) {
                Text("Update available: ${u.versionName}. Tap to download. ${u.notes}", Modifier.padding(16.dp), fontWeight = FontWeight.SemiBold)
            }
        }
        val upgrade by vm.upgradeStatus.collectAsState()
        upgrade?.let { msg ->
            Card(Modifier.fillMaxWidth().padding(16.dp, 8.dp).clickable(onClick = onOpenModels)) {
                Text(msg, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (!vm.hasModel) {
            Card(Modifier.fillMaxWidth().padding(16.dp, 8.dp).clickable(onClick = onOpenModels),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.15f))) {
                Text("Download the AI model to start chatting →", Modifier.padding(16.dp), fontWeight = FontWeight.SemiBold)
            }
        }
        OutlinedTextField(
            value = query, onValueChange = { query = it }, singleLine = true,
            leadingIcon = { Icon(Icons.Default.Search, null) }, placeholder = { Text("Search characters") },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        )
        ScrollableTabRow(selectedTabIndex = filterIndex.coerceIn(0, filters.lastIndex), edgePadding = 12.dp) {
            filters.forEachIndexed { i, f -> Tab(selected = i == filterIndex, onClick = { filterIndex = i }, text = { Text(f.label) }) }
        }
        if (shown.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(if (filter == Filter.Favourites) "Tap ♥ on a character to add favourites" else "No one here yet",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(160.dp),
                contentPadding = PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(shown, key = { it.persona.id }) { item -> CharacterCard(item, { onOpen(item.persona.id) }, { vm.toggleFavourite(item.persona.id) }) }
            }
        }
    }
}

@Composable
private fun CharacterCard(item: HomeItem, onClick: () -> Unit, onFav: () -> Unit) {
    val p = item.persona
    val accent = Color(p.accent)
    val portrait = rememberPortrait(p)
    Card(onClick = onClick, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        if (portrait != null) {
            Box {
                Image(portrait, p.name, Modifier.fillMaxWidth().aspectRatio(0.8f), contentScale = ContentScale.Crop)
                if (item.availability == Availability.ONLINE) {
                    Box(Modifier.padding(8.dp).size(12.dp).clip(CircleShape).background(Color(0xFF3DDC84)).align(Alignment.TopStart))
                }
                Row(Modifier.align(Alignment.TopEnd)) {
                    val unread = item.state?.unread ?: 0
                    if (unread > 0) Badge(containerColor = accent, modifier = Modifier.padding(top = 10.dp)) { Text("$unread") }
                    IconButton(onClick = onFav) {
                        Icon(Icons.Default.Favorite, "Favourite", tint = if (item.state?.favourite == true) accent else Color.White.copy(alpha = 0.8f))
                    }
                }
            }
        }
        Column(Modifier.padding(12.dp)) {
            if (portrait == null) {
            Row(verticalAlignment = Alignment.Top) {
                Avatar(p, 56.dp, online = item.availability == Availability.ONLINE)
                Spacer(Modifier.weight(1f))
                val unread = item.state?.unread ?: 0
                if (unread > 0) Badge(containerColor = accent) { Text("$unread") }
                IconButton(onClick = onFav, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.Favorite, "Favourite",
                        tint = if (item.state?.favourite == true) accent else MaterialTheme.colorScheme.outline)
                }
            }
            Spacer(Modifier.height(8.dp))
            }
            Text("${p.name}, ${p.age}", fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(p.categoryEnum.label, color = accent, style = MaterialTheme.typography.labelMedium)
            Text(p.tagline, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun ChatsTab(vm: HomeViewModel, onOpenChat: (String) -> Unit, onOpenGroup: (String) -> Unit) {
    val previews by vm.previews.collectAsState()
    val groups by vm.groups.collectAsState()
    val items by vm.items.collectAsState()
    val status by vm.status.collectAsState()
    var newGroup by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Chats", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.padding(16.dp).weight(1f))
            TextButton(onClick = { newGroup = true }) { Text("New group") }
        }
        groups.forEach { g ->
            val members = g.members.mapNotNull { id -> items.firstOrNull { it.persona.id == id }?.persona }
            ListItem(
                modifier = Modifier.clickable { onOpenGroup(g.id) },
                leadingContent = {
                    Box(Modifier.size(48.dp)) {
                        members.take(2).forEachIndexed { i, p -> Avatar(p, 32.dp, modifier = Modifier.offset((i * 16).dp, (i * 16).dp)) }
                    }
                },
                headlineContent = { Text(g.name) },
                supportingContent = { Text(members.joinToString { it.name.substringBefore(' ') }) },
            )
        }
        if (newGroup) NewGroupDialog(items.map { it.persona }, onDismiss = { newGroup = false }) { name, ids ->
            newGroup = false
            vm.createGroup(name, ids, onOpenGroup)
        }
        if (previews.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No conversations yet. Pick a character to start.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
        val fmt = remember { SimpleDateFormat("d MMM, h:mm a", Locale.getDefault()) }
        LazyColumn {
            items(previews, key = { it.first.persona.id }) { (item, preview) ->
                val unread = item.state?.unread ?: 0
                ListItem(
                    modifier = Modifier.clickable { onOpenChat(item.persona.id) },
                    leadingContent = { Avatar(item.persona, 48.dp, online = item.availability == Availability.ONLINE) },
                    headlineContent = { Text(item.persona.name, fontWeight = if (unread > 0) FontWeight.Bold else FontWeight.Normal) },
                    supportingContent = {
                        val st = status[item.persona.id]
                        when {
                            st?.activity != null -> Text(st.activity, color = Color(item.persona.accent), maxLines = 1)
                            st?.typing == true -> Text("typing…", color = Color(item.persona.accent))
                            else -> Text((if (preview.fromUser) "You: " else "") + preview.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    },
                    trailingContent = {
                        Column(horizontalAlignment = Alignment.End) {
                            Text(fmt.format(Date(preview.createdAt)), style = MaterialTheme.typography.labelSmall)
                            if (unread > 0) Badge { Text("$unread") }
                        }
                    },
                )
            }
        }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NewGroupDialog(all: List<Persona>, onDismiss: () -> Unit, onCreate: (String, List<String>) -> Unit) {
    var name by remember { mutableStateOf("") }
    val picked = remember { mutableStateListOf<String>() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New group chat") },
        text = {
            Column {
                OutlinedTextField(name, { name = it }, label = { Text("Group name") }, singleLine = true)
                Text("Pick 2 or 3 characters", Modifier.padding(top = 8.dp))
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        all.forEach { p ->
                            FilterChip(selected = p.id in picked, onClick = {
                                if (p.id in picked) picked.remove(p.id) else if (picked.size < 3) picked.add(p.id)
                            }, label = { Text(p.name.substringBefore(' ')) })
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onCreate(name.trim(), picked.toList()) }, enabled = picked.size in 2..3) { Text("Create") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
