package com.navi.assistant.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.navi.assistant.data.ChatMessage
import com.navi.assistant.data.NaviState
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.delay

private val Navy = Color(0xFF07111F)
private val Panel = Color(0xFF101F32)
private val Cyan = Color(0xFF52D6E8)
private val Green = Color(0xFF58D68D)
private val Amber = Color(0xFFFFBF69)
private val Muted = Color(0xFF91A6BB)

private val NaviColorScheme = darkColorScheme(
    primary = Cyan,
    onPrimary = Navy,
    primaryContainer = Color(0xFF123947),
    onPrimaryContainer = Color(0xFFB8F3FA),
    secondary = Green,
    onSecondary = Navy,
    secondaryContainer = Color(0xFF173A32),
    onSecondaryContainer = Color(0xFFB9F1D4),
    tertiary = Amber,
    onTertiary = Navy,
    tertiaryContainer = Color(0xFF49351D),
    onTertiaryContainer = Color(0xFFFFE0B2),
    background = Navy,
    onBackground = Color(0xFFEAF2F8),
    surface = Panel,
    onSurface = Color(0xFFEAF2F8),
    surfaceVariant = Color(0xFF1A2B3E),
    onSurfaceVariant = Muted,
    outline = Color(0xFF40566C),
)

private data class Destination(val route: String, val label: String, val icon: String)

private val destinations = listOf(
    Destination(MainActivity.ROUTE_DASHBOARD, "Beranda", "⌂"),
    Destination(MainActivity.ROUTE_CHAT, "Chat", "◉"),
)

@Composable
internal fun NaviApp(
    requestedRoute: String,
    routeRequestId: Int,
    bootLines: List<String>,
    animateBoot: Boolean,
    initialUserName: String,
    networkOnline: Boolean,
    coreStatusLabel: String,
    lastMessage: String,
    chatMessages: List<ChatMessage>,
    chatIsSending: Boolean,
    chatError: String?,
    onSaveName: (String) -> Pair<String, String>,
    onPinWidget: () -> String,
    onSendMessage: (String) -> Unit,
    onRetryChat: () -> Unit,
    onDismissChatError: () -> Unit,
) {
    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()

    LaunchedEffect(requestedRoute, routeRequestId) {
        val route = if (requestedRoute == MainActivity.ROUTE_CHAT) {
            MainActivity.ROUTE_CHAT
        } else {
            MainActivity.ROUTE_DASHBOARD
        }
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    MaterialTheme(colorScheme = NaviColorScheme) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            bottomBar = {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                    destinations.forEach { destination ->
                        NavigationBarItem(
                            selected = backStack?.destination?.route == destination.route,
                            onClick = {
                                navController.navigate(destination.route) {
                                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = { Text(destination.icon, color = MaterialTheme.colorScheme.primary) },
                            label = { Text(destination.label) },
                        )
                    }
                }
            },
        ) { padding ->
            NavHost(
                navController = navController,
                startDestination = MainActivity.ROUTE_DASHBOARD,
                modifier = Modifier.padding(padding),
            ) {
                composable(MainActivity.ROUTE_DASHBOARD) {
                    DashboardScreen(
                        bootLines = bootLines,
                        animateBoot = animateBoot,
                        initialUserName = initialUserName,
                        networkOnline = networkOnline,
                        coreStatusLabel = coreStatusLabel,
                        lastMessage = lastMessage,
                        onOpenChat = { navController.navigate(MainActivity.ROUTE_CHAT) },
                        onSaveName = onSaveName,
                        onPinWidget = onPinWidget,
                    )
                }
                composable(MainActivity.ROUTE_CHAT) {
                    ChatScreen(
                        messages = chatMessages,
                        isSending = chatIsSending,
                        errorMessage = chatError,
                        onSendMessage = onSendMessage,
                        onRetry = onRetryChat,
                        onDismissError = onDismissChatError,
                    )
                }
            }
        }
    }
}

@Composable
private fun DashboardScreen(
    bootLines: List<String>,
    animateBoot: Boolean,
    initialUserName: String,
    networkOnline: Boolean,
    coreStatusLabel: String,
    lastMessage: String,
    onOpenChat: () -> Unit,
    onSaveName: (String) -> Pair<String, String>,
    onPinWidget: () -> String,
) {
    var bootDone by rememberSaveable { mutableStateOf(!animateBoot) }
    var bootText by rememberSaveable {
        mutableStateOf(if (animateBoot) "" else bootLines.joinToString("\n", postfix = "\n"))
    }
    var bootLineIndex by rememberSaveable { mutableIntStateOf(0) }
    var bootCharacterIndex by rememberSaveable { mutableIntStateOf(0) }
    var cursorVisible by rememberSaveable { mutableStateOf(true) }
    var userName by rememberSaveable { mutableStateOf(initialUserName) }
    var feedback by rememberSaveable { mutableStateOf("") }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    fun commitName() {
        val result = onSaveName(userName)
        userName = result.first
        feedback = result.second
        focusManager.clearFocus()
        keyboardController?.hide()
    }

    LaunchedEffect(lifecycle, bootLines, animateBoot) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (!bootDone && animateBoot) {
                while (bootLineIndex < bootLines.size) {
                    val line = bootLines[bootLineIndex]
                    while (bootCharacterIndex < line.length) {
                        bootText += line[bootCharacterIndex]
                        bootCharacterIndex += 1
                        delay(18)
                    }
                    bootText += '\n'
                    bootLineIndex += 1
                    bootCharacterIndex = 0
                    delay(180)
                }
                bootDone = true
            } else if (!bootDone) {
                bootText = bootLines.joinToString("\n", postfix = "\n")
                bootDone = true
            }
        }
    }

    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                delay(530)
                cursorVisible = !cursorVisible
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("NAVI  /  2.0", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
        Text(
            "Selamat datang,\n${userName.ifBlank { "Navigator" }}.",
            color = MaterialTheme.colorScheme.onBackground,
            style = MaterialTheme.typography.headlineLarge,
        )
        Text("Pusat kendali personal Anda.", color = MaterialTheme.colorScheme.onSurfaceVariant)

        Surface(color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("NAVI-OS // URUTAN BOOT", color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.labelMedium)
                Text(
                    text = bootText + if (cursorVisible) "_" else " ",
                    color = MaterialTheme.colorScheme.onSurface,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        Surface(color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("STATUS SISTEM", color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.labelMedium)
                Text(if (networkOnline) "● ONLINE" else "○ OFFLINE", color = if (networkOnline) Green else Amber)
                Text("AI CORE: $coreStatusLabel", color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(lastMessage, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyMedium)
            }
        }

        Surface(color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("IDENTITAS PENGGUNA", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = userName,
                        onValueChange = { userName = it.take(24) },
                        modifier = Modifier.weight(1f),
                        label = { Text("Nama Anda") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { commitName() }),
                    )
                    Button(
                        onClick = { commitName() },
                        modifier = Modifier.alignByBaseline(),
                    ) { Text("Simpan") }
                }
                if (feedback.isNotBlank()) Text(feedback, color = MaterialTheme.colorScheme.secondary)
            }
        }

        Button(
            onClick = { feedback = onPinWidget() },
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.secondary,
                contentColor = MaterialTheme.colorScheme.onSecondary,
            ),
        ) { Text("Pasang widget") }

        Button(
            onClick = onOpenChat,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ),
        ) { Text("Buka percakapan  →") }
        Spacer(Modifier.height(4.dp))
        Text("NAVI 2.0  •  PERSONAL ASSISTANT", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun ChatScreen(
    messages: List<ChatMessage>,
    isSending: Boolean,
    errorMessage: String?,
    onSendMessage: (String) -> Unit,
    onRetry: () -> Unit,
    onDismissError: () -> Unit,
) {
    var draft by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()
    val visibleMessages = messages.ifEmpty {
        listOf(ChatMessage(ChatMessage.ASSISTANT, "Halo! Saya NAVI. Apa yang ingin Anda lakukan hari ini?"))
    }

    fun sendMessage() {
        val clean = draft.trim()
        if (clean.isNotEmpty() && !isSending) {
            onSendMessage(clean)
            draft = ""
        }
    }

    LaunchedEffect(visibleMessages.size, isSending) {
        if (visibleMessages.isNotEmpty()) listState.animateScrollToItem(visibleMessages.lastIndex)
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .imePadding()
            .padding(20.dp),
    ) {
        Text("NAVI CHAT", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
        Text("Percakapan", color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.headlineMedium)
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth().padding(vertical = 16.dp),
            state = listState,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(visibleMessages) { message ->
                Surface(color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(18.dp)) {
                    Text(
                        text = message.content,
                        color = if (message.role == ChatMessage.USER) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            if (isSending) {
                item {
                    Surface(color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(18.dp)) {
                        Text("NAVI sedang berpikir…", color = MaterialTheme.colorScheme.secondary, modifier = Modifier.padding(16.dp))
                    }
                }
            }
        }
        if (errorMessage != null) {
            Surface(color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(14.dp)) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Text(errorMessage, color = MaterialTheme.colorScheme.tertiary)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = onRetry, enabled = !isSending) { Text("Coba lagi") }
                        TextButton(onClick = onDismissError) { Text("Tutup") }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it.take(NaviState.MAX_CHAT_MESSAGE_LENGTH) },
                modifier = Modifier.weight(1f),
                placeholder = { Text("Tulis pesan…", color = MaterialTheme.colorScheme.onSurfaceVariant) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { sendMessage() }),
                singleLine = true,
                enabled = !isSending,
            )
            Button(onClick = { sendMessage() }, enabled = !isSending, modifier = Modifier.alignByBaseline()) {
                Text(if (isSending) "…" else "Kirim")
            }
        }
    }
}
