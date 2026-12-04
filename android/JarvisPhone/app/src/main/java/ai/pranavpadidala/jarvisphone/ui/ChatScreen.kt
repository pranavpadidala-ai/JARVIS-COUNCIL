@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package ai.pranavpadidala.jarvisphone.ui

import ai.pranavpadidala.jarvisphone.ChatMessage
import ai.pranavpadidala.jarvisphone.ChatThread
import ai.pranavpadidala.jarvisphone.ChatViewModel
import ai.pranavpadidala.jarvisphone.ConnectionState
import ai.pranavpadidala.jarvisphone.DeliveryStatus
import ai.pranavpadidala.jarvisphone.Role
import ai.pranavpadidala.jarvisphone.UiState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import java.util.Calendar

/** Actions the screen needs from the host Activity (speech, sharing). */
class PlatformActions(
    val speak: (String) -> Unit,
    val share: (String) -> Unit,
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
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var renameTarget by remember { mutableStateOf<ChatThread?>(null) }
    var deleteTarget by remember { mutableStateOf<ChatThread?>(null) }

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
            topBar = {
                ChatTopBar(
                    state = state,
                    onMenu = { scope.launch { drawerState.open() } },
                    onNewChat = viewModel::newChat,
                    onRefresh = viewModel::refresh,
                    onSettings = viewModel::openSettings
                )
            },
            bottomBar = {
                Column(
                    Modifier
                        .background(JarvisColors.Background)
                        .navigationBarsPadding()
                        .imePadding()
                ) {
                    if (state.currentThread?.messages.isNullOrEmpty()) {
                        SuggestionRow { prompt -> viewModel.send(prompt) }
                    }
                    Composer(
                        value = input,
                        onValueChange = onInputChange,
                        onSend = {
                            viewModel.send(input)
                            onInputChange("")
                        },
                        onMic = platform.startVoiceInput,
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
                    EmptyState(state)
                } else {
                    MessageList(thread, viewModel, platform)
                }
            }
        }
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
            text = { Text("This deletes \"${thread.title}\" from this phone. Your laptop's JARVIS memory is not affected.") },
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
    onRefresh: () -> Unit,
    onSettings: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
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
                        .clickable { menuOpen = true }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("JARVIS", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.width(8.dp))
                    StatusDot(state.connection)
                    Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = null, tint = JarvisColors.TextSecondary)
                }
                DropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false },
                    containerColor = JarvisColors.Surface
                ) {
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(connectionLabel(state.connection), fontWeight = FontWeight.Medium)
                                if (state.connectionMessage.isNotBlank() && state.connection == ConnectionState.Offline) {
                                    Text(state.connectionMessage, fontSize = 12.sp, color = JarvisColors.TextSecondary)
                                }
                                state.config?.let {
                                    Text("${it.host}:${it.port}", fontSize = 12.sp, color = JarvisColors.TextSecondary)
                                }
                            }
                        },
                        leadingIcon = { Icon(Icons.Outlined.Computer, contentDescription = null) },
                        onClick = {},
                        enabled = false
                    )
                    DropdownMenuItem(
                        text = { Text("Refresh") },
                        leadingIcon = { Icon(Icons.Outlined.Refresh, contentDescription = null) },
                        onClick = { menuOpen = false; onRefresh() }
                    )
                    DropdownMenuItem(
                        text = { Text("Laptop connection") },
                        leadingIcon = { Icon(Icons.Outlined.Settings, contentDescription = null) },
                        onClick = { menuOpen = false; onSettings() }
                    )
                }
            }
        },
        actions = {
            IconButton(onClick = onNewChat) { Icon(Icons.Outlined.EditNote, contentDescription = "New chat") }
        }
    )
}

private fun connectionLabel(state: ConnectionState) = when (state) {
    ConnectionState.Online -> "Connected to your laptop"
    ConnectionState.Checking -> "Connecting…"
    ConnectionState.Offline -> "Laptop unreachable"
    ConnectionState.NotPaired -> "Not paired"
}

@Composable
private fun StatusDot(state: ConnectionState) {
    val color = when (state) {
        ConnectionState.Online -> JarvisColors.Success
        ConnectionState.Checking -> JarvisColors.Warning
        ConnectionState.Offline, ConnectionState.NotPaired -> JarvisColors.Danger
    }
    Box(
        Modifier
            .size(8.dp)
            .clip(CircleShape)
            .background(color)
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

            val filtered = state.threads.filter { thread ->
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
                Box(
                    Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(JarvisColors.SurfaceHigh),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Outlined.Computer, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("My laptop", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StatusDot(state.connection)
                        Spacer(Modifier.width(6.dp))
                        Text(connectionLabel(state.connection), fontSize = 12.sp, color = JarvisColors.TextSecondary)
                    }
                }
                Icon(Icons.Outlined.Settings, contentDescription = "Connection settings", tint = JarvisColors.TextSecondary)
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
            if (thread.messages.any { it.isPending }) {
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
private fun EmptyState(state: UiState) {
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
        Text("What can I help with?", fontSize = 16.sp, color = JarvisColors.TextSecondary)
        if (state.connection == ConnectionState.Offline) {
            Spacer(Modifier.height(18.dp))
            Text(
                "Your laptop isn't reachable. Check that JARVIS and Tailscale are running on it.",
                fontSize = 13.sp,
                color = JarvisColors.Warning,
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
        Triple("Check the markets", "NIFTY breadth and movers", "Give me a concise Indian market check: index levels, breadth, notable movers and key news."),
        Triple("Research a topic", "and summarise sources", "Research the latest developments on a topic I choose and summarise them with sources. Ask me for the topic first."),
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

@Composable
private fun MessageList(thread: ChatThread, viewModel: ChatViewModel, platform: PlatformActions) {
    val listState = rememberLazyListState()
    val messages = thread.messages
    val lastStatus = messages.lastOrNull()?.status
    LaunchedEffect(thread.id, messages.size, lastStatus) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size - 1)
    }
    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        items(messages, key = { it.id }) { message ->
            if (message.role == Role.User) {
                UserMessage(message, onRetry = { viewModel.retry(message.id) }, onCancel = { viewModel.cancel(message.id) })
            } else {
                val previousUser = messages.subList(0, messages.indexOf(message)).lastOrNull { it.role == Role.User }
                AssistantMessage(
                    message = message,
                    platform = platform,
                    onRetry = previousUser?.let { user -> { viewModel.retry(user.id) } }
                )
            }
        }
    }
}

@Composable
private fun UserMessage(message: ChatMessage, onRetry: () -> Unit, onCancel: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 10.dp, bottom = 8.dp),
        horizontalAlignment = Alignment.End
    ) {
        Box(
            Modifier
                .widthIn(max = 300.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(JarvisColors.UserBubble)
                .combinedClickable(onClick = {}, onLongClick = { clipboard.setText(AnnotatedString(message.text)) })
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            Text(message.text, fontSize = 16.sp, lineHeight = 23.sp)
        }
        Spacer(Modifier.height(6.dp))
        when (message.status) {
            DeliveryStatus.Sending -> StatusLine("Sending…")
            DeliveryStatus.Queued -> Row(verticalAlignment = Alignment.CenterVertically) {
                PulsingDot()
                Spacer(Modifier.width(8.dp))
                Text("Waiting for approval on your laptop", fontSize = 12.sp, color = JarvisColors.TextSecondary)
                Spacer(Modifier.width(4.dp))
                Text(
                    "Cancel",
                    fontSize = 12.sp,
                    color = JarvisColors.Accent,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = onCancel)
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            DeliveryStatus.SendFailed -> Text(
                "Not sent · Tap to retry",
                fontSize = 12.sp,
                color = JarvisColors.Danger,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(onClick = onRetry)
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            )
            DeliveryStatus.Cancelled -> StatusLine("Cancelled")
            else -> Unit
        }
        AnimatedVisibility(visible = message.status == DeliveryStatus.Processing) {
            ThinkingRow()
        }
    }
}

@Composable
private fun StatusLine(text: String) = Text(text, fontSize = 12.sp, color = JarvisColors.TextTertiary)

@Composable
private fun ThinkingRow() {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PulsingDot(size = 12)
        Spacer(Modifier.width(12.dp))
        Text("JARVIS is working on your laptop…", fontSize = 15.sp, color = JarvisColors.TextSecondary)
    }
}

@Composable
private fun AssistantMessage(message: ChatMessage, platform: PlatformActions, onRetry: (() -> Unit)?) {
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
        if (message.isError) {
            Text(message.text, fontSize = 15.sp, color = JarvisColors.Danger)
        } else {
            SelectionContainer { MarkdownText(message.text) }
        }
        Row(Modifier.padding(top = 4.dp).offset(x = (-12).dp)) {
            ActionIcon(if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy, "Copy") {
                clipboard.setText(AnnotatedString(message.text)); copied = true
            }
            ActionIcon(Icons.AutoMirrored.Outlined.VolumeUp, "Read aloud") { platform.speak(message.text) }
            ActionIcon(Icons.Outlined.Share, "Share") { platform.share(message.text) }
            if (onRetry != null) ActionIcon(Icons.Outlined.Refresh, "Ask again") { onRetry() }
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

// ------------------------------------------------------------------ composer

@Composable
private fun Composer(
    value: String,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit,
    onMic: () -> Unit,
    onQuickCommand: (String, Boolean) -> Unit
) {
    var commandsOpen by remember { mutableStateOf(false) }
    Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(28.dp))
                .background(JarvisColors.Surface)
                .padding(start = 4.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            Box {
                IconButton(onClick = { commandsOpen = true }) {
                    Icon(Icons.Outlined.Add, contentDescription = "Commands", tint = JarvisColors.TextSecondary)
                }
                DropdownMenu(expanded = commandsOpen, onDismissRequest = { commandsOpen = false }, containerColor = JarvisColors.Surface) {
                    listOf(
                        Triple("Remember something", "/remember ", false),
                        Triple("Show my memories", "/memories", true),
                        Triple("List skills", "/skills", true),
                        Triple("List agents", "/agents", true),
                        Triple("Help", "/help", true)
                    ).forEach { (label, command, sendNow) ->
                        DropdownMenuItem(
                            text = { Text(label) },
                            trailingIcon = { Text(command.trim(), fontSize = 12.sp, color = JarvisColors.TextTertiary) },
                            onClick = { commandsOpen = false; onQuickCommand(command, sendNow) }
                        )
                    }
                }
            }
            Box(
                Modifier
                    .weight(1f)
                    .padding(vertical = 12.dp)
            ) {
                if (value.isEmpty()) Text("Message JARVIS", color = JarvisColors.TextTertiary, fontSize = 16.sp)
                BasicTextField(
                    value = value,
                    onValueChange = { onValueChange(it.take(2000)) },
                    textStyle = TextStyle(color = JarvisColors.TextPrimary, fontSize = 16.sp, lineHeight = 22.sp),
                    cursorBrush = SolidColor(JarvisColors.Accent),
                    maxLines = 6,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (value.isBlank()) {
                IconButton(onClick = onMic) {
                    Icon(Icons.Outlined.Mic, contentDescription = "Voice input", tint = JarvisColors.TextSecondary)
                }
            } else {
                IconButton(
                    onClick = onSend,
                    modifier = Modifier
                        .padding(bottom = 4.dp)
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(JarvisColors.TextPrimary)
                ) {
                    Icon(Icons.Filled.ArrowUpward, contentDescription = "Send", tint = Color(0xFF0D0D0D))
                }
            }
        }
        Text(
            "Requests run on your laptop after you approve them there.",
            fontSize = 11.sp,
            color = JarvisColors.TextTertiary,
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .padding(top = 6.dp)
        )
    }
}
