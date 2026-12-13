package com.navi.assistant.data

data class ChatMessage(
    val role: String,
    val content: String,
) {
    companion object {
        const val USER = "user"
        const val ASSISTANT = "assistant"
    }
}
