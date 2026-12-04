@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package ai.pranavpadidala.jarvisphone.ui

import ai.pranavpadidala.jarvisphone.Attachments
import ai.pranavpadidala.jarvisphone.ChatMessage
import ai.pranavpadidala.jarvisphone.ChatThread
import ai.pranavpadidala.jarvisphone.ChatViewModel
import ai.pranavpadidala.jarvisphone.FileAttachment
import ai.pranavpadidala.jarvisphone.MessageStatus
import ai.pranavpadidala.jarvisphone.Role
import ai.pranavpadidala.jarvisphone.Speaker
import ai.pranavpadidala.jarvisphone.UiState
import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import kotlinx.coroutines.launch
import java.util.Calendar

/** Actions the screen needs from the host Activity. */
class PlatformActions(
    val speaker: Speaker,
    val speak: (String) -> Unit,
    val share: (String) -> Unit,
    val shareImage: (Uri) -> Unit,
    val startVoiceInput: () -> Unit
)

@Composable
fun JarvisApp(
    viewModel: ChatViewModel,
    platform: PlatformActions,
    input: String,
    onInputChange: (String) -> Unit
) {
    val state by viewModel.state.collectAsState()
    when (state.screen) {
        ai.pranavpadidala.jarvisphone.Screen.Settings -> SettingsScreen(state, viewModel)
        ai.pranavpadidala.jarvisphone.Screen.Chat -> ChatShell(state, viewModel, platform, input, onInputChange)
    }
}

@Composable
private fun ChatShell(
    state: UiState,
    viewModel: ChatViewModel,
    platform: PlatformActions,
    input: String,
    onInputChange: (String) -> Unit
) {
    val context = LocalContext.current
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var renameTarget by remember { mutableStateOf<ChatThread?>(null) }
    var deleteTarget by remember { mutableStateOf<ChatThread?>(null) }
    var editing by remember { mutableStateOf<ChatMessage?>(null) }
    var voiceMode by remember { mutableStateOf(false) }
    var viewerImage by remember { mutableStateOf<String?>(null) }

    // No app limit on how many photos or files you attach.
    val pickImages = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        uris.forEach(viewModel::attachImage)
    }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        uris.forEach(viewModel::attachFile)
    }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) voiceMode = true
        else scope.launch { snackbar.showSnackbar("Voice mode needs microphone permission.") }
    }

    LaunchedEffect(state.notice) {
        state.notice?.let {
            snackbar.showSnackbar(it)
            viewModel.clearNotice()
        }
    }
    LaunchedEffect(state.currentThreadId) { editing = null }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ChatDrawer(
                state = state,
                onNewChat = { viewModel.newChat(); scope.launch { drawerState.close() } },
                onOpen = { viewModel.openThread(it.id); scope.launch { drawerState.close() } },
                onPin = { viewModel.togglePin(it.id) },
                onRename = { renameTarget = it },
                onDelete = { deleteTarget = it },
                onSettings = { viewModel.openSettings(); scope.launch { drawerState.close() } }
            )
        }
    ) {
        Scaffold(
            containerColor = JarvisColors.Background,
            snackbarHost = { SnackbarHost(snackbar) },
            topBar = {
                ChatTopBar(
                    state = state,
                    onMenu = { scope.launch { drawerState.open() } },
                    onNewChat = { viewModel.newChat() },
                    onSettings = viewModel::openSettings,
                    onSelectModel = viewModel::selectModel,
                    onToggleTemporary = viewModel::toggleTemporary,
                    onShareChat = { state.currentThread?.let { platform.share(viewModel.exportMarkdown(it.id)) } },
                    onRename = { renameTarget = state.currentThread },
                    onDelete = { deleteTarget = state.currentThread }
                )
            },
            bottomBar = {
                Column(
                    Modifier
                        .background(JarvisColors.Background)
                        .navigationBarsPadding()
                        .imePadding()
                ) {
                    if (state.currentThread?.messages.isNullOrEmpty() && editing == null) {
                        SuggestionRow { prompt -> viewModel.send(prompt) }
                    }
                    Composer(
                        state = state,
                        viewModel = viewModel,
                        value = input,
                        editing = editing,
                        onCancelEdit = { editing = null; onInputChange("") },
                        onValueChange = onInputChange,
                        onSend = {
                            viewModel.send(input, editOf = editing?.id)
                            editing = null
                            onInputChange("")
                        },
                        onMic = platform.startVoiceInput,
                        onVoiceMode = {
                            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                voiceMode = true
                            } else {
                                micPermission.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        },
                        onPickImages = { pickImages.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                        onPickFile = { pickFile.launch(arrayOf("*/*")) },
                        onQuickCommand = { command, sendNow ->
                            if (sendNow) viewModel.send(command) else onInputChange(command)
                        }
                    )
                }
            }
        ) { padding ->
            Box(
                Modifier
                    .padding(padding)
                    .fillMaxSize()
            ) {
                val thread = state.currentThread
                if (thread == null || thread.messages.isEmpty()) {
                    EmptyState(state.isTemporary)
                } else {
                    MessageList(
                        thread = thread,
                        viewModel = viewModel,
                        platform = platform,
                        generating = state.generating,
                        onOpenImage = { viewerImage = it },
                        onEdit = { message ->
                            editing = message
                            onInputChange(message.text)
                        }
                    )
                }
            }
        }
    }

    viewerImage?.let { id ->
        ImageViewer(
            id = id,
            viewModel = viewModel,
            onSave = { viewModel.saveImage(id, platform.shareImage) },
            onShare = { viewModel.shareImage(id, platform.shareImage) },
            onEdit = { viewModel.editImage(id); viewerImage = null },
            onClose = { viewerImage = null }
        )
    }

    if (voiceMode) {
        VoiceModeOverlay(viewModel = viewModel, speaker = platform.speaker, onClose = { voiceMode = false })
    }

    renameTarget?.let { thread ->
        var name by remember(thread.id) { mutableStateOf(thread.title) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            containerColor = JarvisColors.Surface,
            title = { Text("Rename chat") },
            text = {
                OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true)
            },
            confirmButton = {
                TextButton(onClick = { viewModel.renameThread(thread.id, name); renameTarget = null }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Cancel") } }
        )
    }

    deleteTarget?.let { thread ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            containerColor = JarvisColors.Surface,
            title = { Text("Delete chat?") },
            text = { Text("This deletes \"${thread.title}\" from this phone.") },
            confirmButton = {
                TextButton(onClick = { viewModel.deleteThread(thread.id); deleteTarget = null }) {
                    Text("Delete", color = JarvisColors.Danger)
                }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("Cancel") } }
        )
    }
}

// ------------------------------------------------------------------ top bar

@Composable
private fun ChatTopBar(
    state: UiState,
    onMenu: () -> Unit,
    onNewChat: () -> Unit,
    onSettings: () -> Unit,
    onSelectModel: (String) -> Unit,
    onToggleTemporary: () -> Unit,
    onShareChat: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit
) {
    var modelMenu by remember { mutableStateOf(false) }
    var moreMenu by remember { mutableStateOf(false) }
    val hasMessages = state.currentThread?.messages?.isNotEmpty() == true
    CenterAlignedTopAppBar(
        colors = TopAppBarDefaults.centerAlignedTopAppBarColors(containerColor = JarvisColors.Background),
        navigationIcon = {
            IconButton(onClick = onMenu) { Icon(Icons.Outlined.Menu, contentDescription = "Chats") }
        },
        title = {
            Box {
                Row(
                    Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { modelMenu = true }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("JARVIS", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                        state.config?.let {
                            Text(it.model, fontSize = 11.sp, color = JarvisColors.TextSecondary, maxLines = 1)
                        }
                    }
                    Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = "Switch model", tint = JarvisColors.TextSecondary)
                }
                DropdownMenu(
                    expanded = modelMenu,
                    onDismissRequest = { modelMenu = false },
                    containerColor = JarvisColors.Surface
                ) {
                    Text(
                        state.config?.provider?.label ?: "No AI configured",
                        fontSize = 12.sp,
                        color = JarvisColors.TextTertiary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                    )
                    state.config?.allModels?.forEach { model ->
                        DropdownMenuItem(
                            text = { Text(model) },
                            leadingIcon = { Icon(Icons.Outlined.AutoAwesome, contentDescription = null) },
                            trailingIcon = {
                                if (model == state.config?.model) Icon(Icons.Outlined.Check, contentDescription = "Selected", tint = JarvisColors.Accent)
                            },
                            onClick = { modelMenu = false; onSelectModel(model) }
                        )
                    }
                    HorizontalDivider(color = JarvisColors.Border)
                    DropdownMenuItem(
                        text = { Text("Models & provider…") },
                        leadingIcon = { Icon(Icons.Outlined.Settings, contentDescription = null) },
                        onClick = { modelMenu = false; onSettings() }
                    )
                }
            }
        },
        actions = {
            if (!hasMessages) {
                IconButton(onClick = onToggleTemporary) {
                    Icon(
                        if (state.isTemporary) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                        contentDescription = if (state.isTemporary) "Turn off temporary chat" else "Temporary chat",
                        tint = if (state.isTemporary) JarvisColors.Accent else JarvisColors.TextPrimary
                    )
                }
            } else {
                Box {
                    IconButton(onClick = { moreMenu = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = "Chat options") }
                    DropdownMenu(expanded = moreMenu, onDismissRequest = { moreMenu = false }, containerColor = JarvisColors.Surface) {
                        DropdownMenuItem(
                            text = { Text("Share chat") },
                            leadingIcon = { Icon(Icons.Outlined.Share, contentDescription = null) },
                            onClick = { moreMenu = false; onShareChat() }
                        )
                        if (state.currentThread?.temporary == false) {
                            DropdownMenuItem(
                                text = { Text("Rename") },
                                leadingIcon = { Icon(Icons.Outlined.Edit, contentDescription = null) },
                                onClick = { moreMenu = false; onRename() }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Delete", color = JarvisColors.Danger) },
                            leadingIcon = { Icon(Icons.Outlined.Delete, contentDescription = null, tint = JarvisColors.Danger) },
                            onClick = { moreMenu = false; onDelete() }
                        )
                    }
                }
            }
            IconButton(onClick = onNewChat) { Icon(Icons.Outlined.EditNote, contentDescription = "New chat") }
        }
    )
}

// ------------------------------------------------------------------ drawer

@Composable
private fun ChatDrawer(
    state: UiState,
    onNewChat: () -> Unit,
    onOpen: (ChatThread) -> Unit,
    onPin: (ChatThread) -> Unit,
    onRename: (ChatThread) -> Unit,
    onDelete: (ChatThread) -> Unit,
    onSettings: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    ModalDrawerSheet(
        drawerContainerColor = JarvisColors.Drawer,
        drawerShape = RoundedCornerShape(topEnd = 0.dp, bottomEnd = 0.dp),
        modifier = Modifier.width(310.dp)
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 12.dp)
        ) {
            Spacer(Modifier.height(12.dp))
            // Search
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(JarvisColors.Surface)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Outlined.Search, contentDescription = null, tint = JarvisColors.TextSecondary, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) Text("Search", color = JarvisColors.TextTertiary, fontSize = 15.sp)
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = TextStyle(color = JarvisColors.TextPrimary, fontSize = 15.sp),
                        cursorBrush = SolidColor(JarvisColors.Accent),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            DrawerRow(Icons.Outlined.EditNote, "New chat", onNewChat)

            val filtered = state.historyThreads.filter { thread ->
                query.isBlank() || thread.title.contains(query, ignoreCase = true) ||
                    thread.messages.any { it.text.contains(query, ignoreCase = true) }
            }
            LazyColumn(Modifier.weight(1f)) {
                if (filtered.isEmpty()) {
                    item {
                        Text(
                            if (query.isBlank()) "Your chats will appear here." else "No chats match your search.",
                            color = JarvisColors.TextTertiary,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
                var lastGroup: String? = null
                for (thread in filtered) {
                    val group = groupFor(thread)
                    if (group != lastGroup) {
                        val header = group
                        item(key = "header-$header") {
                            Text(
                                header,
                                color = JarvisColors.TextTertiary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(start = 12.dp, top = 18.dp, bottom = 6.dp)
                            )
                        }
                        lastGroup = group
                    }
                    item(key = thread.id) {
                        ThreadRow(
                            thread = thread,
                            selected = thread.id == state.currentThreadId,
                            onOpen = { onOpen(thread) },
                            onPin = { onPin(thread) },
                            onRename = { onRename(thread) },
                            onDelete = { onDelete(thread) }
                        )
                    }
                }
            }

            HorizontalDivider(color = JarvisColors.Border)
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onSettings)
                    .padding(horizontal = 8.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                JarvisAvatar(size = 34)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Settings", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text(
                        state.config?.let { "${it.provider.label} · ${it.model}" } ?: "Choose an AI provider",
                        fontSize = 12.sp,
                        color = JarvisColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Icon(Icons.Outlined.Settings, contentDescription = "Settings", tint = JarvisColors.TextSecondary)
            }
        }
    }
}

@Composable
private fun DrawerRow(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Text(label, fontSize = 15.sp)
    }
}

@Composable
private fun ThreadRow(
    thread: ChatThread,
    selected: Boolean,
    onOpen: () -> Unit,
    onPin: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit
) {
    var menu by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(if (selected) JarvisColors.Surface else Color.Transparent)
                .combinedClickable(onClick = onOpen, onLongClick = { menu = true })
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (thread.pinned) {
                Icon(Icons.Outlined.PushPin, contentDescription = "Pinned", tint = JarvisColors.TextSecondary, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(thread.title, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (thread.messages.any { it.status == MessageStatus.Streaming }) {
                Spacer(Modifier.width(8.dp))
                PulsingDot()
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = JarvisColors.Surface) {
            DropdownMenuItem(
                text = { Text(if (thread.pinned) "Unpin" else "Pin") },
                leadingIcon = { Icon(Icons.Outlined.PushPin, contentDescription = null) },
                onClick = { menu = false; onPin() }
            )
            DropdownMenuItem(
                text = { Text("Rename") },
                leadingIcon = { Icon(Icons.Outlined.Edit, contentDescription = null) },
                onClick = { menu = false; onRename() }
            )
            DropdownMenuItem(
                text = { Text("Delete", color = JarvisColors.Danger) },
                leadingIcon = { Icon(Icons.Outlined.Delete, contentDescription = null, tint = JarvisColors.Danger) },
                onClick = { menu = false; onDelete() }
            )
        }
    }
}

private fun groupFor(thread: ChatThread): String {
    if (thread.pinned) return "Pinned"
    val today = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    val day = 24L * 60 * 60 * 1000
    return when {
        thread.updatedAt >= today -> "Today"
        thread.updatedAt >= today - day -> "Yesterday"
        thread.updatedAt >= today - 7 * day -> "Previous 7 days"
        thread.updatedAt >= today - 30 * day -> "Previous 30 days"
        else -> "Older"
    }
}

// ------------------------------------------------------------------ conversation

@Composable
private fun EmptyState(temporary: Boolean) {
    val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    val greeting = when {
        hour < 5 -> "Working late?"
        hour < 12 -> "Good morning"
        hour < 17 -> "Good afternoon"
        else -> "Good evening"
    }
    Column(
        Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        JarvisAvatar(size = 52)
        Spacer(Modifier.height(18.dp))
        Text(greeting, fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text(
            if (temporary) "Temporary chat" else "What can I help with?",
            fontSize = 16.sp,
            color = JarvisColors.TextSecondary
        )
        if (temporary) {
            Spacer(Modifier.height(8.dp))
            Text(
                "This chat won't appear in your history or be saved on this phone.",
                fontSize = 13.sp,
                color = JarvisColors.TextTertiary,
                style = TextStyle(textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            )
        }
    }
}

@Composable
fun JarvisAvatar(size: Int) {
    Box(
        Modifier
            .size(size.dp)
            .clip(CircleShape)
            .background(JarvisColors.AvatarGradient),
        contentAlignment = Alignment.Center
    ) {
        Text("J", fontSize = (size * 0.46f).sp, fontWeight = FontWeight.Bold, color = Color(0xFF0D0D0D))
    }
}

@Composable
private fun SuggestionRow(onPick: (String) -> Unit) {
    val suggestions = listOf(
        Triple("Plan my day", "with my tasks and deadlines", "Help me plan my day. Ask me for my tasks and deadlines, then build a prioritised schedule."),
        Triple("Explain a concept", "simply, with an example", "Explain a concept to me simply, with a worked example. Ask me which concept first."),
        Triple("Write a message", "polite and to the point", "Help me write a short, polite message. Ask me who it's for and what it should say."),
        Triple("What do you remember", "about me?", "/memories")
    )
    LazyRow(
        contentPadding = PaddingValues(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(bottom = 10.dp)
    ) {
        items(suggestions) { (title, subtitle, prompt) ->
            Column(
                Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(JarvisColors.Surface)
                    .clickable { onPick(prompt) }
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(subtitle, fontSize = 13.sp, color = JarvisColors.TextSecondary)
            }
        }
    }
}


// ------------------------------------------------------------------ conversation

@Composable
private fun MessageList(
    thread: ChatThread,
    viewModel: ChatViewModel,
    platform: PlatformActions,
    generating: Boolean,
    onOpenImage: (String) -> Unit,
    onEdit: (ChatMessage) -> Unit
) {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val messages = thread.messages
    val lastLength = messages.lastOrNull()?.text?.length ?: 0
    LaunchedEffect(thread.id, messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size - 1)
    }
    LaunchedEffect(lastLength) {
        // Keep the streaming reply in view.
        if (generating && messages.isNotEmpty()) listState.scrollToItem(messages.size - 1, Int.MAX_VALUE / 2)
    }
    val lastAssistant = messages.indexOfLast { it.role == Role.Assistant }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            itemsIndexed(messages, key = { _, message -> message.id }) { index, message ->
                if (message.role == Role.User) {
                    UserMessage(message, viewModel, onEdit = if (generating) null else ({ onEdit(message) }))
                } else {
                    AssistantMessage(
                        message = message,
                        viewModel = viewModel,
                        platform = platform,
                        onOpenImage = onOpenImage,
                        onRegenerate = if (index == lastAssistant && !generating && message.model != ChatViewModel.ON_DEVICE) viewModel::regenerate else null
                    )
                }
            }
        }
        if (listState.canScrollForward && !generating) {
            SmallFloatingActionButton(
                onClick = { scope.launch { listState.animateScrollToItem(messages.size - 1, Int.MAX_VALUE / 2) } },
                containerColor = JarvisColors.Surface,
                contentColor = JarvisColors.TextPrimary,
                shape = CircleShape,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 8.dp)
            ) {
                Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = "Scroll to latest")
            }
        }
    }
}

@Composable
private fun UserMessage(message: ChatMessage, viewModel: ChatViewModel, onEdit: (() -> Unit)?) {
    val clipboard = LocalClipboardManager.current
    var menu by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 10.dp, bottom = 8.dp),
        horizontalAlignment = Alignment.End
    ) {
        if (message.images.isNotEmpty()) {
            Row(
                Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                message.images.forEach { id -> AttachedImage(id, viewModel, size = 120) }
            }
        }
        message.files.forEach { file -> FileChip(file, onRemove = null, modifier = Modifier.padding(bottom = 6.dp)) }
        if (message.text.isNotBlank()) {
            Box {
                Box(
                    Modifier
                        .widthIn(max = 300.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .background(JarvisColors.UserBubble)
                        .combinedClickable(onClick = {}, onLongClick = { menu = true })
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    Text(message.text, fontSize = 16.sp, lineHeight = 23.sp)
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = JarvisColors.Surface) {
                    DropdownMenuItem(
                        text = { Text("Copy") },
                        leadingIcon = { Icon(Icons.Outlined.ContentCopy, contentDescription = null) },
                        onClick = { menu = false; clipboard.setText(AnnotatedString(message.text)) }
                    )
                    if (onEdit != null) {
                        DropdownMenuItem(
                            text = { Text("Edit message") },
                            leadingIcon = { Icon(Icons.Outlined.Edit, contentDescription = null) },
                            onClick = { menu = false; onEdit() }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AttachedImage(id: String, viewModel: ChatViewModel, size: Int, onRemove: (() -> Unit)? = null) {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, id) {
        value = viewModel.loadImage(id)?.let { bytes ->
            runCatching { Attachments.decodeSampled(bytes, size * 3)?.asImageBitmap() }.getOrNull()
        }
    }
    Box(
        Modifier
            .size(size.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(JarvisColors.Surface)
    ) {
        bitmap?.let {
            Image(it, contentDescription = "Attached image", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        if (onRemove != null) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(Color(0xCC000000))
                    .clickable(onClick = onRemove),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Outlined.Close, contentDescription = "Remove", modifier = Modifier.size(14.dp))
            }
        }
    }
}

@Composable
private fun FileChip(
    file: FileAttachment,
    onRemove: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onSave: (() -> Unit)? = null,
    onShare: (() -> Unit)? = null
) {
    Row(
        modifier
            .widthIn(max = if (onSave != null) 320.dp else 260.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(JarvisColors.Surface)
            .border(1.dp, JarvisColors.Border, RoundedCornerShape(14.dp))
            .padding(start = 10.dp, end = if (onRemove == null && onSave == null) 12.dp else 2.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(JarvisColors.AccentDeep),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                when {
                    file.isPdf -> Icons.Outlined.PictureAsPdf
                    file.mime.startsWith("audio/") -> Icons.Outlined.Audiotrack
                    file.mime.startsWith("video/") -> Icons.Outlined.Movie
                    else -> Icons.Outlined.Description
                },
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f, fill = false)) {
            Text(file.name, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
            Text(fileSubtitle(file), fontSize = 11.sp, color = JarvisColors.TextSecondary)
        }
        if (onSave != null) {
            IconButton(onClick = onSave, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Outlined.Download, contentDescription = "Save", modifier = Modifier.size(18.dp))
            }
        }
        if (onShare != null) {
            IconButton(onClick = onShare, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Outlined.Share, contentDescription = "Share", modifier = Modifier.size(18.dp))
            }
        }
        if (onRemove != null) {
            IconButton(onClick = onRemove, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Outlined.Close, contentDescription = "Remove", modifier = Modifier.size(16.dp))
            }
        }
    }
}

private fun fileSubtitle(file: FileAttachment): String {
    fun bytes(n: Long) = when {
        n >= 1024L * 1024 -> String.format(java.util.Locale.US, "%.1f MB", n / (1024.0 * 1024))
        n >= 1024 -> "${n / 1024} KB"
        else -> "$n B"
    }
    return when {
        file.isPdf -> "PDF · ${bytes(file.size)}"
        file.mime.startsWith("audio/") -> "Audio · ${bytes(file.size)}"
        file.mime.startsWith("video/") -> "Video · ${bytes(file.size)}"
        else -> "%,d characters".format(file.size)
    }
}

// ------------------------------------------------------------------ composer

@Composable
private fun Composer(
    state: UiState,
    viewModel: ChatViewModel,
    value: String,
    editing: ChatMessage?,
    onCancelEdit: () -> Unit,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit,
    onMic: () -> Unit,
    onVoiceMode: () -> Unit,
    onPickImages: () -> Unit,
    onPickFile: () -> Unit,
    onQuickCommand: (String, Boolean) -> Unit
) {
    var plusMenu by remember { mutableStateOf(false) }
    val hasDraft = (value.isNotBlank() || state.draftImages.isNotEmpty() || state.draftFiles.isNotEmpty()) && state.attaching == 0
    Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp)) {
        if (editing != null) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp, start = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Outlined.Edit, contentDescription = null, tint = JarvisColors.Accent, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text("Editing message — the chat continues from here", fontSize = 12.sp, color = JarvisColors.TextSecondary, modifier = Modifier.weight(1f))
                IconButton(onClick = onCancelEdit, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Outlined.Close, contentDescription = "Cancel edit", modifier = Modifier.size(16.dp))
                }
            }
        }
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(26.dp))
                .background(JarvisColors.Surface)
                .padding(horizontal = 6.dp, vertical = 4.dp)
        ) {
            if (state.draftImages.isNotEmpty() || state.draftFiles.isNotEmpty() || state.attaching > 0) {
                LazyRow(
                    contentPadding = PaddingValues(start = 8.dp, top = 8.dp, end = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (state.attaching > 0) {
                        item(key = "attaching") {
                            Row(
                                Modifier
                                    .height(64.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(JarvisColors.Background)
                                    .padding(horizontal = 14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = JarvisColors.Accent)
                                Spacer(Modifier.width(10.dp))
                                Text("Adding ${state.attaching}…", fontSize = 13.sp, color = JarvisColors.TextSecondary)
                            }
                        }
                    }
                    items(state.draftImages, key = { it }) { id ->
                        AttachedImage(id, viewModel, size = 64, onRemove = { viewModel.removeDraftImage(id) })
                    }
                    items(state.draftFiles, key = { it.blobId ?: (it.name + it.size) }) { file ->
                        FileChip(file, onRemove = { viewModel.removeDraftFile(file) })
                    }
                }
                val total = state.draftImages.size + state.draftFiles.size
                if (total > 3) {
                    Text(
                        "$total attachments",
                        fontSize = 11.sp,
                        color = JarvisColors.TextTertiary,
                        modifier = Modifier.padding(start = 16.dp, top = 4.dp)
                    )
                }
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 4.dp)
            ) {
                if (value.isEmpty()) {
                    Text(
                        when {
                            state.imageMode && state.draftImages.isNotEmpty() -> "Describe how to change the image"
                            state.imageMode -> "Describe an image"
                            else -> "Message JARVIS"
                        },
                        color = JarvisColors.TextTertiary,
                        fontSize = 16.sp
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = { onValueChange(it.take(20_000)) },
                    textStyle = TextStyle(color = JarvisColors.TextPrimary, fontSize = 16.sp, lineHeight = 22.sp),
                    cursorBrush = SolidColor(JarvisColors.Accent),
                    maxLines = 8,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box {
                    IconButton(onClick = { plusMenu = true }) {
                        Icon(Icons.Outlined.Add, contentDescription = "Attach and commands", tint = JarvisColors.TextSecondary)
                    }
                    DropdownMenu(expanded = plusMenu, onDismissRequest = { plusMenu = false }, containerColor = JarvisColors.Surface) {
                        DropdownMenuItem(
                            text = { Text("Photos") },
                            leadingIcon = { Icon(Icons.Outlined.Image, contentDescription = null) },
                            onClick = { plusMenu = false; onPickImages() }
                        )
                        DropdownMenuItem(
                            text = { Text("Files") },
                            leadingIcon = { Icon(Icons.Outlined.AttachFile, contentDescription = null) },
                            onClick = { plusMenu = false; onPickFile() }
                        )
                        DropdownMenuItem(
                            text = { Text(if (state.imageMode) "Stop creating images" else "Create image") },
                            leadingIcon = { Icon(Icons.Outlined.Brush, contentDescription = null) },
                            onClick = { plusMenu = false; viewModel.toggleImageMode() }
                        )
                        HorizontalDivider(color = JarvisColors.Border)
                        DropdownMenuItem(
                            text = { Text("Remember something") },
                            leadingIcon = { Icon(Icons.Outlined.Bookmark, contentDescription = null) },
                            onClick = { plusMenu = false; onQuickCommand("/remember ", false) }
                        )
                        DropdownMenuItem(
                            text = { Text("Show my memories") },
                            leadingIcon = { Icon(Icons.Outlined.Psychology, contentDescription = null) },
                            onClick = { plusMenu = false; onQuickCommand("/memories", true) }
                        )
                        DropdownMenuItem(
                            text = { Text("Help") },
                            leadingIcon = { Icon(Icons.AutoMirrored.Outlined.HelpOutline, contentDescription = null) },
                            onClick = { plusMenu = false; onQuickCommand("/help", true) }
                        )
                    }
                }
                if (state.canSearchWeb) {
                    FilterChip(
                        selected = state.webSearch,
                        onClick = viewModel::toggleWebSearch,
                        label = { Text("Search", fontSize = 13.sp) },
                        leadingIcon = { Icon(Icons.Outlined.Language, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        shape = RoundedCornerShape(18.dp),
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = Color.Transparent,
                            labelColor = JarvisColors.TextSecondary,
                            iconColor = JarvisColors.TextSecondary,
                            selectedContainerColor = JarvisColors.Accent.copy(alpha = 0.18f),
                            selectedLabelColor = JarvisColors.Accent,
                            selectedLeadingIconColor = JarvisColors.Accent
                        )
                    )
                }
                if (state.imageMode) {
                    FilterChip(
                        selected = true,
                        onClick = viewModel::toggleImageMode,
                        label = { Text("Image", fontSize = 13.sp) },
                        leadingIcon = { Icon(Icons.Outlined.Brush, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        trailingIcon = { Icon(Icons.Outlined.Close, contentDescription = "Stop creating images", modifier = Modifier.size(14.dp)) },
                        shape = RoundedCornerShape(18.dp),
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = JarvisColors.Accent.copy(alpha = 0.18f),
                            selectedLabelColor = JarvisColors.Accent,
                            selectedLeadingIconColor = JarvisColors.Accent,
                            selectedTrailingIconColor = JarvisColors.Accent
                        ),
                        modifier = Modifier.padding(start = 4.dp)
                    )
                }
                Spacer(Modifier.weight(1f))
                when {
                    state.generating -> RoundButton(Icons.Filled.Stop, "Stop", viewModel::stop)
                    hasDraft -> RoundButton(Icons.Filled.ArrowUpward, "Send", onSend)
                    else -> {
                        IconButton(onClick = onMic) {
                            Icon(Icons.Outlined.Mic, contentDescription = "Dictate", tint = JarvisColors.TextSecondary)
                        }
                        RoundButton(Icons.Outlined.GraphicEq, "Voice mode", onVoiceMode)
                    }
                }
            }
        }
        Text(
            if (state.isTemporary) "Temporary chat · not saved" else "JARVIS can make mistakes. Check important info.",
            fontSize = 11.sp,
            color = JarvisColors.TextTertiary,
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .padding(top = 6.dp)
        )
    }
}

@Composable
private fun RoundButton(icon: ImageVector, description: String, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .padding(end = 2.dp)
            .size(38.dp)
            .clip(CircleShape)
            .background(JarvisColors.TextPrimary)
    ) {
        Icon(icon, contentDescription = description, tint = Color(0xFF0D0D0D), modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun AssistantMessage(
    message: ChatMessage,
    viewModel: ChatViewModel,
    platform: PlatformActions,
    onOpenImage: (String) -> Unit,
    onRegenerate: (() -> Unit)?
) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            kotlinx.coroutines.delay(1500)
            copied = false
        }
    }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 8.dp, bottom = 14.dp)
    ) {
        when {
            message.creatingImage -> CreatingImagePlaceholder()
            message.status == MessageStatus.Streaming && message.text.isEmpty() -> Row(
                Modifier.padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PulsingDot(size = 12)
            }
            message.status == MessageStatus.Error -> Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(JarvisColors.Danger.copy(alpha = 0.10f))
                    .padding(12.dp)
            ) {
                Text(message.text, fontSize = 15.sp, color = JarvisColors.Danger)
            }
            message.text.isBlank() && message.images.isNotEmpty() -> Unit
            else -> SelectionContainer {
                MarkdownText(message.text + if (message.status == MessageStatus.Streaming) " ●" else "")
            }
        }
        message.images.forEach { id ->
            CreatedImage(id, viewModel, onClick = { onOpenImage(id) })
        }
        message.files.forEach { file ->
            FileChip(
                file,
                onRemove = null,
                modifier = Modifier.padding(top = 8.dp),
                onSave = { viewModel.saveFile(file, platform.shareImage) },
                onShare = { viewModel.shareFile(file, platform.shareImage) }
            )
        }
        if (message.status == MessageStatus.Stopped) {
            Text("Stopped", fontSize = 12.sp, color = JarvisColors.TextTertiary, modifier = Modifier.padding(top = 4.dp))
        }
        if (message.status != MessageStatus.Streaming) {
            Row(Modifier.padding(top = 4.dp).offset(x = (-12).dp)) {
                if (message.status != MessageStatus.Error) {
                    ActionIcon(if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy, "Copy") {
                        clipboard.setText(AnnotatedString(message.text)); copied = true
                    }
                    if (message.images.isNotEmpty()) {
                        ActionIcon(Icons.Outlined.Download, "Save image") {
                            message.images.forEach { viewModel.saveImage(it, platform.shareImage) }
                        }
                        ActionIcon(Icons.Outlined.Share, "Share image") { viewModel.shareImage(message.images.last(), platform.shareImage) }
                    } else {
                        ActionIcon(Icons.AutoMirrored.Outlined.VolumeUp, "Read aloud") { platform.speak(message.text) }
                        ActionIcon(Icons.Outlined.Share, "Share") { platform.share(message.text) }
                    }
                }
                if (onRegenerate != null) ActionIcon(Icons.Outlined.Refresh, "Regenerate") { onRegenerate() }
            }
        }
    }
}

@Composable
private fun ActionIcon(icon: ImageVector, description: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(40.dp)) {
        Icon(icon, contentDescription = description, tint = JarvisColors.TextSecondary, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun PulsingDot(size: Int = 8) {
    val transition = rememberInfiniteTransition(label = "pulse")
    val alpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse),
        label = "pulseAlpha"
    )
    Box(
        Modifier
            .size(size.dp)
            .alpha(alpha)
            .clip(CircleShape)
            .background(JarvisColors.Accent)
    )
}

// ------------------------------------------------------------------ created images

@Composable
private fun CreatingImagePlaceholder() {
    val transition = rememberInfiniteTransition(label = "creating")
    val alpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.8f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "creatingAlpha"
    )
    Box(
        Modifier
            .padding(top = 4.dp)
            .fillMaxWidth(0.85f)
            .aspectRatio(1f)
            .clip(RoundedCornerShape(18.dp))
            .background(JarvisColors.AvatarGradient)
            .alpha(alpha),
        contentAlignment = Alignment.Center
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Brush, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Creating image…", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun CreatedImage(id: String, viewModel: ChatViewModel, onClick: () -> Unit) {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, id) {
        value = viewModel.loadImage(id)?.let { bytes ->
            runCatching { Attachments.decodeSampled(bytes, 1400)?.asImageBitmap() }.getOrNull()
        }
    }
    val image = bitmap
    Box(
        Modifier
            .padding(top = 8.dp)
            .fillMaxWidth(0.85f)
            .then(if (image != null) Modifier.aspectRatio(image.width.toFloat() / image.height.coerceAtLeast(1)) else Modifier.aspectRatio(1f))
            .clip(RoundedCornerShape(18.dp))
            .background(JarvisColors.Surface)
            .clickable(onClick = onClick)
    ) {
        if (image != null) {
            Image(image, contentDescription = "Created image", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        }
    }
}

/** Full-screen view of an image, with Save, Share and Edit, like ChatGPT/Claude. */
@Composable
private fun ImageViewer(
    id: String,
    viewModel: ChatViewModel,
    onSave: () -> Unit,
    onShare: () -> Unit,
    onEdit: () -> Unit,
    onClose: () -> Unit
) {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, id) {
        value = viewModel.loadImage(id)?.let { bytes ->
            runCatching { Attachments.decodeSampled(bytes, 2048)?.asImageBitmap() }.getOrNull()
        }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black)
                .systemBarsPadding()
        ) {
            bitmap?.let {
                Image(it, contentDescription = "Image", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            }
            IconButton(onClick = onClose, modifier = Modifier.align(Alignment.TopStart).padding(8.dp)) {
                Icon(Icons.Outlined.Close, contentDescription = "Close", tint = Color.White)
            }
            Row(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 20.dp)
                    .clip(RoundedCornerShape(28.dp))
                    .background(Color(0xCC2F2F2F))
                    .padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                ViewerAction(Icons.Outlined.Download, "Save", onSave)
                ViewerAction(Icons.Outlined.Share, "Share", onShare)
                ViewerAction(Icons.Outlined.Brush, "Edit", onEdit)
            }
        }
    }
}

@Composable
private fun ViewerAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, color = Color.White)
    }
}
