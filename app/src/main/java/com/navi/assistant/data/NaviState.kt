package com.navi.assistant.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Status AI Core yang ditampilkan di widget. */
enum class CoreStatus(val label: String) {
    STANDBY("STANDBY"),
    ONLINE_LINK("ONLINE LINK"),
    OFFLINE_LOCAL("OFFLINE LOCAL"),
    BUSY("PROCESSING")
}

/**
 * Status ringan yang dibaca widget dan aplikasi. Disimpan di SharedPreferences
 * agar widget bisa dirender tanpa memulai proses berat apa pun.
 */
object NaviState {
    private const val PREFS = "navi_state"
    private const val KEY_USER_NAME = "user_name"
    private const val KEY_LAST_MESSAGE = "last_message"
    private const val KEY_CORE_STATUS = "core_status"
    private const val KEY_CHAT_HISTORY = "chat_history"

    const val DEFAULT_USER_NAME = "OPERATOR"
    const val MAX_NAME_LENGTH = 24
    const val MAX_MESSAGE_LENGTH = 160
    const val MAX_CHAT_MESSAGE_LENGTH = 4_000
    const val MAX_CHAT_HISTORY_MESSAGES = 40

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun hasUserName(context: Context): Boolean =
        prefs(context).contains(KEY_USER_NAME)

    fun getUserName(context: Context): String =
        prefs(context).getString(KEY_USER_NAME, null) ?: DEFAULT_USER_NAME

    /** Menyimpan nama (dibersihkan dan dipotong). Mengembalikan nilai yang tersimpan. */
    fun setUserName(context: Context, raw: String): String {
        val clean = raw
            .filter { !it.isISOControl() }
            .trim()
            .take(MAX_NAME_LENGTH)
            .uppercase()
        if (clean.isEmpty()) {
            prefs(context).edit().remove(KEY_USER_NAME).apply()
            return DEFAULT_USER_NAME
        }
        prefs(context).edit().putString(KEY_USER_NAME, clean).apply()
        return clean
    }

    fun getLastMessage(context: Context, fallback: String): String =
        prefs(context).getString(KEY_LAST_MESSAGE, null) ?: fallback

    fun setLastMessage(context: Context, message: String) {
        val clean = message.replace('\n', ' ').trim().take(MAX_MESSAGE_LENGTH)
        prefs(context).edit().putString(KEY_LAST_MESSAGE, clean).apply()
    }

    fun getChatHistory(context: Context): List<ChatMessage> {
        val encoded = prefs(context).getString(KEY_CHAT_HISTORY, null) ?: return emptyList()
        return try {
            val array = JSONArray(encoded)
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val role = item.optString("role")
                    val content = item.optString("content").take(MAX_CHAT_MESSAGE_LENGTH)
                    if (role in setOf(ChatMessage.USER, ChatMessage.ASSISTANT) && content.isNotBlank()) {
                        add(ChatMessage(role, content))
                    }
                }
            }.takeLast(MAX_CHAT_HISTORY_MESSAGES)
        } catch (_: JSONException) {
            emptyList()
        }
    }

    fun appendChatMessage(context: Context, message: ChatMessage): List<ChatMessage> {
        require(message.role == ChatMessage.USER || message.role == ChatMessage.ASSISTANT)
        val clean = message.content
            .filter { it == '\n' || it == '\t' || !it.isISOControl() }
            .trim()
            .take(MAX_CHAT_MESSAGE_LENGTH)
        if (clean.isBlank()) return getChatHistory(context)

        val history = (getChatHistory(context) + message.copy(content = clean))
            .takeLast(MAX_CHAT_HISTORY_MESSAGES)
        val array = JSONArray()
        history.forEach { entry ->
            array.put(
                JSONObject()
                    .put("role", entry.role)
                    .put("content", entry.content),
            )
        }
        prefs(context).edit().putString(KEY_CHAT_HISTORY, array.toString()).apply()
        return history
    }

    fun getCoreStatus(context: Context): CoreStatus {
        val name = prefs(context).getString(KEY_CORE_STATUS, null)
        return CoreStatus.entries.firstOrNull { it.name == name } ?: CoreStatus.STANDBY
    }

    fun setCoreStatus(context: Context, status: CoreStatus) {
        prefs(context).edit().putString(KEY_CORE_STATUS, status.name).apply()
    }
}
