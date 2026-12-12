package com.navi.assistant.ui

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.os.Bundle
import android.provider.Settings
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.navi.assistant.BuildConfig
import com.navi.assistant.R
import com.navi.assistant.data.ChatMessage
import com.navi.assistant.data.CoreStatus
import com.navi.assistant.data.NaviState
import com.navi.assistant.network.ChatApiException
import com.navi.assistant.network.ChatRepository
import com.navi.assistant.network.NetworkManager
import com.navi.assistant.widget.NaviWidget
import com.navi.assistant.widget.WidgetRenderer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private var requestedRoute by mutableStateOf(ROUTE_DASHBOARD)
    private var routeRequestId by mutableIntStateOf(0)
    private var networkOnline by mutableStateOf(false)
    private var userName by mutableStateOf("")
    private var lastMessage by mutableStateOf("")
    private var coreStatus by mutableStateOf(CoreStatus.STANDBY)
    private var chatMessages by mutableStateOf<List<ChatMessage>>(emptyList())
    private var chatIsSending by mutableStateOf(false)
    private var chatError by mutableStateOf<String?>(null)

    private lateinit var bootLines: List<String>
    private lateinit var chatRepository: ChatRepository
    private var animateBoot = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        requestedRoute = intent.getStringExtra(EXTRA_START_DESTINATION) ?: ROUTE_DASHBOARD
        networkOnline = NetworkManager.isOnline(this)
        userName = if (NaviState.hasUserName(this)) NaviState.getUserName(this) else ""
        lastMessage = NaviState.getLastMessage(this, getString(R.string.widget_default_message))
        coreStatus = NaviState.getCoreStatus(this)
        chatMessages = NaviState.getChatHistory(this)
        chatRepository = ChatRepository(BuildConfig.NAVI_BACKEND_URL)
        bootLines = buildBootLines()
        animateBoot = savedInstanceState == null && !animationsDisabled()

        setContent {
            NaviApp(
                requestedRoute = requestedRoute,
                routeRequestId = routeRequestId,
                bootLines = bootLines,
                animateBoot = animateBoot,
                initialUserName = userName,
                networkOnline = networkOnline,
                coreStatusLabel = coreStatus.label,
                lastMessage = lastMessage,
                onSaveName = ::saveName,
                onPinWidget = ::requestPinWidget,
                chatMessages = chatMessages,
                chatIsSending = chatIsSending,
                chatError = chatError,
                onSendMessage = ::sendChatMessage,
                onRetryChat = ::retryChatMessage,
                onDismissChatError = { chatError = null },
            )
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        requestedRoute = intent.getStringExtra(EXTRA_START_DESTINATION) ?: ROUTE_DASHBOARD
        routeRequestId += 1
    }

    override fun onResume() {
        super.onResume()
        networkOnline = NetworkManager.isOnline(this)
        val storedCoreStatus = NaviState.getCoreStatus(this)
        coreStatus = if (networkOnline && storedCoreStatus != CoreStatus.BUSY) {
            CoreStatus.ONLINE_LINK
        } else if (!networkOnline) {
            CoreStatus.OFFLINE_LOCAL
        } else {
            storedCoreStatus
        }
        NaviState.setCoreStatus(this, coreStatus)
        lastMessage = NaviState.getLastMessage(this, getString(R.string.widget_default_message))
        userName = if (NaviState.hasUserName(this)) NaviState.getUserName(this) else ""
        WidgetRenderer.refreshAll(this)
    }

    private fun buildBootLines(): List<String> {
        val link = getString(
            if (NetworkManager.isOnline(this)) R.string.status_word_online else R.string.status_word_offline,
        )
        return listOf(
            getString(R.string.boot_line_header),
            getString(R.string.boot_line_memory),
            getString(R.string.boot_line_core),
            getString(R.string.boot_line_link, link),
            getString(R.string.boot_line_widget),
            getString(R.string.boot_line_ready),
        )
    }

    private fun animationsDisabled(): Boolean =
        Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

    private fun saveName(rawName: String): Pair<String, String> {
        val savedName = NaviState.setUserName(this, rawName)
        userName = if (NaviState.hasUserName(this)) savedName else ""
        WidgetRenderer.refreshAll(this)
        return userName to getString(R.string.feedback_name_saved, savedName)
    }

    private fun requestPinWidget(): String {
        val manager = AppWidgetManager.getInstance(this)
        val provider = ComponentName(this, NaviWidget::class.java)
        val requested = manager.isRequestPinAppWidgetSupported &&
            manager.requestPinAppWidget(provider, null, null)
        return getString(if (requested) R.string.feedback_pin_requested else R.string.feedback_pin_manual)
    }

    private fun saveLastMessage(message: String) {
        NaviState.setLastMessage(this, message)
        lastMessage = NaviState.getLastMessage(this, getString(R.string.widget_default_message))
        WidgetRenderer.refreshAll(this)
    }

    private fun sendChatMessage(rawMessage: String) {
        val cleanMessage = rawMessage.trim().take(NaviState.MAX_CHAT_MESSAGE_LENGTH)
        if (cleanMessage.isBlank() || chatIsSending) return
        chatMessages = NaviState.appendChatMessage(this, ChatMessage(ChatMessage.USER, cleanMessage))
        chatError = null
        saveLastMessage(cleanMessage)
        setCoreStatus(CoreStatus.BUSY)
        requestChatResponse()
    }

    private fun retryChatMessage() {
        if (chatIsSending || chatMessages.lastOrNull()?.role != ChatMessage.USER) return
        chatError = null
        setCoreStatus(CoreStatus.BUSY)
        requestChatResponse()
    }

    private fun requestChatResponse() {
        if (chatIsSending) return
        chatIsSending = true
        val recentMessages = chatMessages.takeLast(20)
        lifecycleScope.launch {
            try {
                val reply = chatRepository.send(recentMessages)
                chatMessages = NaviState.appendChatMessage(
                    this@MainActivity,
                    ChatMessage(ChatMessage.ASSISTANT, reply),
                )
                saveLastMessage(reply)
                setCoreStatus(CoreStatus.ONLINE_LINK)
            } catch (exception: ChatApiException) {
                chatError = exception.message ?: getString(R.string.chat_error_generic)
                setCoreStatus(CoreStatus.OFFLINE_LOCAL)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                chatError = getString(R.string.chat_error_generic)
                setCoreStatus(CoreStatus.OFFLINE_LOCAL)
            } finally {
                chatIsSending = false
            }
        }
    }

    private fun setCoreStatus(status: CoreStatus) {
        coreStatus = status
        NaviState.setCoreStatus(this, status)
        WidgetRenderer.refreshAll(this)
    }

    companion object {
        const val EXTRA_START_DESTINATION = "com.navi.assistant.extra.START_DESTINATION"
        const val ROUTE_DASHBOARD = "dashboard"
        const val ROUTE_CHAT = "chat"
    }
}
