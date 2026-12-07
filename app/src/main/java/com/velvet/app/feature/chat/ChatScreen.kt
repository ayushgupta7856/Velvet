package com.velvet.app.feature.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.velvet.app.core.voice.PlaybackState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.velvet.app.core.data.db.MessageEntity
import com.velvet.app.core.llm.EngineState
import com.velvet.app.ui.Avatar
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ChatScreen(
    onBack: () -> Unit,
    onProfile: (String) -> Unit,
    onMemories: (String) -> Unit,
    onModels: () -> Unit,
    vm: ChatViewModel = hiltViewModel(),
) {
    val p = vm.persona
    val messages by vm.messages.collectAsState()
    val settings by vm.settings.collectAsState()
    val engineState by vm.engineState.collectAsState()
    val thermal by vm.thermalWarning.collectAsState()
    var input by rememberSaveable { mutableStateOf("") }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var askBackground by remember { mutableStateOf(false) }
    // After his first message: one-time ask to let replies finish when the app is closed.
    val sendAndMaybeAsk: (String) -> Unit = { t ->
        vm.send(t)
        if (!com.velvet.app.core.chat.BackgroundAccess.asked(ctx) && !com.velvet.app.core.chat.BackgroundAccess.isUnrestricted(ctx)) askBackground = true
    }
    if (askBackground) {
        val ba = com.velvet.app.core.chat.BackgroundAccess
        AlertDialog(
            onDismissRequest = { askBackground = false; ba.markAsked(ctx) },
            title = { Text("Get replies with the app closed") },
            text = {
                Text("You can close the app while she's typing — her reply arrives as a notification. " +
                    "For this, allow Velvet to run in the background" +
                    (if (ba.isXiaomi) ". On Xiaomi/Redmi phones also turn on Autostart and set Battery saver to \"No restrictions\"." else "."))
            },
            confirmButton = {
                TextButton(onClick = { ba.markAsked(ctx); askBackground = false; ba.open(ctx, ba.batteryIntent(ctx)) }) { Text("Allow") }
            },
            dismissButton = {
                if (ba.isXiaomi) TextButton(onClick = { ba.markAsked(ctx); askBackground = false; ba.open(ctx, ba.autostartIntent(ctx)) }) { Text("Open Autostart") }
                else TextButton(onClick = { ba.markAsked(ctx); askBackground = false }) { Text("Later") }
            },
        )
    }
    var menu by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<MessageEntity?>(null) }
    val listState = rememberLazyListState()
    val playback by vm.player.state.collectAsState()
    val photoProgress by vm.photoProgress.collectAsState()
    val photoError by vm.photoErrors.collectAsState()
    val photoLabel = photoProgress?.takeIf { it.characterId == vm.id }?.let {
        if (it.total > 0) "${it.stage} ${it.step}/${it.total}" else it.stage
    }
    val speech = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { said ->
            input = if (input.isBlank()) said else "$input $said"
        }
    }
    val accent = p?.let { Color(it.accent) } ?: MaterialTheme.colorScheme.primary
    val italics = settings?.italicActions ?: true

    val shown = if (searching && search.isNotBlank()) messages.filter { it.text.contains(search, true) } else messages
    val lastReplyId = messages.lastOrNull { !it.fromUser }?.id

    val st by vm.status.collectAsState()
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) vm.onVisible(true)
            if (e == Lifecycle.Event.ON_PAUSE) vm.onVisible(false)
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs); vm.onVisible(false) }
    }
    val busy = st.typing || st.activity != null
    LaunchedEffect(messages.size, busy) {
        val count = shown.size + (if (busy) 1 else 0)
        if (count > 0) listState.animateScrollToItem(count - 1)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back") } },
                title = {
                    if (searching) {
                        TextField(search, { search = it }, singleLine = true, placeholder = { Text("Search this chat") },
                            colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent))
                    } else if (p != null) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.combinedClickableNoRipple { onProfile(p.id) }) {
                            Avatar(p, 38.dp)
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text(p.name, style = MaterialTheme.typography.titleMedium)
                                val status = when {
                                    st.activity != null -> st.activity!!
                                    photoLabel != null -> photoLabel
                                    st.typing -> "typing…"
                                    engineState is EngineState.Loading -> "waking up…"
                                    else -> vm.availability()?.label ?: ""
                                }
                                Text(status, style = MaterialTheme.typography.labelSmall, color = accent)
                            }
                        }
                    }
                },
                actions = {
                    if (searching) IconButton(onClick = { searching = false; search = "" }) { Icon(Icons.Default.Close, "Close search") }
                    else IconButton(onClick = { searching = true }) { Icon(Icons.Default.Search, "Search") }
                    IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Menu") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(text = { Text("Profile") }, onClick = { menu = false; p?.let { onProfile(it.id) } })
                        DropdownMenuItem(text = { Text("Memories") }, onClick = { menu = false; onMemories(vm.id) })
                        DropdownMenuItem(text = { Text("Clear chat") }, onClick = { menu = false; confirmClear = true })
                    }
                },
            )
        },
        bottomBar = {
            Column(Modifier.navigationBarsPadding().imePadding()) {
                if (st.quickReplies.isNotEmpty() && !busy) {
                    FlowRow(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        st.quickReplies.forEach { q -> SuggestionChip(onClick = { sendAndMaybeAsk(q) }, label = { Text(q) }) }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.Bottom) {
                    OutlinedTextField(
                        value = input, onValueChange = { input = it },
                        modifier = Modifier.weight(1f), maxLines = 5,
                        placeholder = { Text("Message ${p?.name?.substringBefore(' ') ?: ""}") },
                        shape = RoundedCornerShape(24.dp),
                        trailingIcon = {
                            IconButton(onClick = {
                                val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                    .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
                                    .putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to ${p?.name ?: "her"}")
                                runCatching { speech.launch(i) }
                            }) { Icon(Icons.Default.Mic, "Speak") }
                        },
                    )
                    Spacer(Modifier.width(8.dp))
                    // No stop button: like a real chat, you can keep sending and she answers in order.
                    FilledIconButton(
                        onClick = { sendAndMaybeAsk(input); input = "" },
                        enabled = input.isNotBlank() && !vm.noModel,
                        colors = IconButtonDefaults.filledIconButtonColors(containerColor = accent),
                        modifier = Modifier.size(52.dp),
                    ) { Icon(Icons.Default.Send, "Send") }
                }
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (vm.noModel) {
                Banner("No AI model installed yet. Download one to chat.", "Download", onModels)
            }
            if (thermal) Banner("Your phone is hot, so replies use a shorter memory for now.", "OK", { vm.dismissThermal() })
            (vm.localError ?: st.error)?.let { Banner(it, "Dismiss", { vm.dismissError() }) }
            (vm.localNotice ?: st.notice)?.let { Banner(it, "OK", { vm.dismissNotice() }) }
            photoError?.takeIf { it.first == vm.id }?.let { Banner(it.second, "OK", { vm.dismissPhotoError() }) }
            LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(12.dp)) {
                items(shown, key = { it.id }) { m ->
                    MessageBubble(
                        m = m, accent = accent, italics = italics,
                        alternates = if (!m.fromUser && m.id == lastReplyId) vm.alternates(m).size else 1,
                        onCopy = {}, vm = vm, onEdit = { editing = m }, playback = playback,
                    )
                }
                if (busy || photoLabel != null) {
                    item { TypingIndicator(accent, st.activity ?: photoLabel) }
                }
            }
        }
    }

    if (confirmClear) {
        var keep by remember { mutableStateOf(true) }
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear this chat?") },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(keep, { keep = it }); Text("Keep what she remembers about you")
                }
            },
            confirmButton = { TextButton(onClick = { vm.clearChat(keep); confirmClear = false }) { Text("Clear") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }
    editing?.let { m ->
        var text by remember(m.id) { mutableStateOf(m.text) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("Edit message") },
            text = { OutlinedTextField(text, { text = it }) },
            confirmButton = { TextButton(onClick = { vm.editUserMessage(m, text); editing = null }) { Text("Save & regenerate") } },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Banner(text: String, action: String, onAction: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = onAction) { Text(action) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.combinedClickableNoRipple(onClick: () -> Unit): Modifier =
    this.combinedClickable(onClick = onClick)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageBubble(
    m: MessageEntity,
    accent: Color,
    italics: Boolean,
    alternates: Int,
    onCopy: () -> Unit,
    vm: ChatViewModel,
    onEdit: () -> Unit,
    playback: PlaybackState,
) {
    var menu by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val context = androidx.compose.ui.platform.LocalContext.current
    var dragTotal by remember { mutableFloatStateOf(0f) }
    Column(
        Modifier.fillMaxWidth().padding(vertical = 3.dp),
        horizontalAlignment = if (m.fromUser) Alignment.End else Alignment.Start,
    ) {
        Box {
            Box(
                Modifier
                    .combinedClickable(onClick = {}, onLongClick = { menu = true })
                    .then(
                        if (alternates > 1) Modifier.pointerInput(m.id, m.selectedAlternate) {
                            detectHorizontalDragGestures(
                                onDragEnd = {
                                    if (dragTotal < -80) vm.showAlternate(m, +1) else if (dragTotal > 80) vm.showAlternate(m, -1)
                                    dragTotal = 0f
                                },
                            ) { _, amount -> dragTotal += amount }
                        } else Modifier
                    )
            ) {
                when {
                    m.isVoice && m.mediaPath != null -> VoiceBubble(m, accent, playback, onToggle = { vm.player.toggle(m.mediaPath) })
                    m.isImage && m.mediaPath != null -> ImageBubble(m, accent)
                    else -> Bubble(m.text, m.fromUser, accent, italics, m.createdAt)
                }
            }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem(text = { Text("Copy") }, onClick = { clipboard.setText(AnnotatedString(m.text)); onCopy(); menu = false })
                if (m.fromUser) DropdownMenuItem(text = { Text("Edit") }, onClick = { menu = false; onEdit() })
                else DropdownMenuItem(text = { Text("Regenerate") }, onClick = { menu = false; vm.regenerate(m) })
                if (!m.fromUser && !m.isVoice && !m.isImage) {
                    DropdownMenuItem(text = { Text("Hear her say it") }, onClick = { menu = false; vm.playAsVoice(m) })
                }
                if (m.mediaPath != null) DropdownMenuItem(text = { Text("Share") }, onClick = {
                    menu = false
                    runCatching {
                        val f = java.io.File(m.mediaPath)
                        val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".files", f)
                        val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                            type = if (m.isVoice) "audio/*" else "image/*"
                            putExtra(android.content.Intent.EXTRA_STREAM, uri)
                            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(android.content.Intent.createChooser(send, "Share"))
                    }
                })
                DropdownMenuItem(text = { Text("Remember this") }, onClick = { menu = false; vm.remember(m) })
                DropdownMenuItem(text = { Text("Delete") }, onClick = { menu = false; vm.delete(m) })
            }
        }
        if (alternates > 1) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { vm.showAlternate(m, -1) }, enabled = m.selectedAlternate > 0, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Default.ChevronLeft, "Previous")
                }
                Text("${m.selectedAlternate + 1}/$alternates", style = MaterialTheme.typography.labelSmall)
                IconButton(onClick = { vm.showAlternate(m, +1) }, enabled = m.selectedAlternate < alternates - 1, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Default.ChevronRight, "Next")
                }
            }
        }
    }
}

private val timeFmt = SimpleDateFormat("h:mm a", Locale.getDefault())

@Composable
private fun Bubble(text: String, fromUser: Boolean, accent: Color, italics: Boolean, time: Long?) {
    val shape = if (fromUser) RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp) else RoundedCornerShape(18.dp, 18.dp, 18.dp, 4.dp)
    val bg = if (fromUser) accent.copy(alpha = 0.85f) else MaterialTheme.colorScheme.surfaceVariant
    Column(
        Modifier.widthIn(max = 300.dp).clip(shape).background(bg).padding(horizontal = 14.dp, vertical = 9.dp)
    ) {
        Text(styled(text, italics), color = if (fromUser) Color.White else MaterialTheme.colorScheme.onSurface)
        if (time != null) {
            Text(timeFmt.format(Date(time)), style = MaterialTheme.typography.labelSmall,
                color = (if (fromUser) Color.White else MaterialTheme.colorScheme.onSurfaceVariant).copy(alpha = 0.7f),
                modifier = Modifier.align(Alignment.End))
        }
    }
}

/** *actions* in italics (or removed when the setting is off). */
private val actionRegex = Regex("\\*([^*]+)\\*")

private fun styled(text: String, italics: Boolean): AnnotatedString {
    if (!italics) return AnnotatedString(text.replace(actionRegex, "").replace(Regex("\\s{2,}"), " ").trim())
    return buildAnnotatedString {
        var last = 0
        for (m in actionRegex.findAll(text)) {
            append(text.substring(last, m.range.first))
            withStyle(SpanStyle(fontStyle = FontStyle.Italic, color = Color(0xFFD9C4E6))) { append(m.groupValues[1]) }
            last = m.range.last + 1
        }
        append(text.substring(last))
    }
}

@Composable
private fun TypingIndicator(accent: Color, label: String? = null) {
    val t = rememberInfiniteTransition(label = "typing")
    val a by t.animateFloat(0.3f, 1f, infiniteRepeatable(tween(600), RepeatMode.Reverse), label = "dot")
    Row(
        Modifier.padding(vertical = 6.dp).clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(3) { i -> Box(Modifier.size(8.dp).alpha((if (i == 1) 1.3f - a else a).coerceIn(0.2f, 1f)).clip(CircleShape).background(accent)) }
        if (label != null) Text(label, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(start = 6.dp))
    }
}

@Composable
private fun VoiceBubble(m: MessageEntity, accent: Color, playback: PlaybackState, onToggle: () -> Unit) {
    var showText by remember { mutableStateOf(false) }
    val mine = playback.path == m.mediaPath
    val playing = mine && playback.playing
    Column(
        Modifier.widthIn(min = 220.dp, max = 300.dp).clip(RoundedCornerShape(18.dp, 18.dp, 18.dp, 4.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant).padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilledIconButton(onClick = onToggle, colors = IconButtonDefaults.filledIconButtonColors(containerColor = accent),
                modifier = Modifier.size(40.dp)) {
                Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (playing) "Pause" else "Play")
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Waveform(seed = m.id, progress = if (mine) playback.progress else 0f, accent = accent)
                val secs = (m.durationMs / 1000).toInt()
                Text("%d:%02d".format(secs / 60, secs % 60), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        TextButton(onClick = { showText = !showText }, contentPadding = PaddingValues(0.dp)) {
            Text(if (showText) "Hide text" else "Show text", style = MaterialTheme.typography.labelSmall)
        }
        if (showText) Text(m.text, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun Waveform(seed: Long, progress: Float, accent: Color) {
    val bars = remember(seed) {
        val r = kotlin.random.Random(seed)
        List(32) { 0.25f + r.nextFloat() * 0.75f }
    }
    Row(Modifier.height(26.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
        bars.forEachIndexed { i, h ->
            val played = i.toFloat() / bars.size < progress
            Box(Modifier.weight(1f).fillMaxHeight(h).clip(RoundedCornerShape(2.dp))
                .background(if (played) accent else MaterialTheme.colorScheme.outline))
        }
    }
}

@Composable
private fun ImageBubble(m: MessageEntity, accent: Color) {
    var full by remember { mutableStateOf(false) }
    val bmp = remember(m.mediaPath) { m.mediaPath?.let { android.graphics.BitmapFactory.decodeFile(it) }?.asImageBitmap() }
    Column(Modifier.widthIn(max = 280.dp).clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
        if (bmp != null) {
            Image(bmp, m.text, Modifier.fillMaxWidth().aspectRatio(bmp.width.toFloat() / bmp.height).clickable { full = true },
                contentScale = ContentScale.Crop)
        } else Text("Picture unavailable", Modifier.padding(12.dp))
        if (m.text.isNotBlank()) Text(m.text, Modifier.padding(horizontal = 12.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall)
    }
    if (full && bmp != null) com.velvet.app.ui.ImageViewer(bmp, m.text) { full = false }
}
