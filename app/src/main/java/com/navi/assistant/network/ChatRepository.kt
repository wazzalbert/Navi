package com.navi.assistant.network

import com.navi.assistant.data.ChatMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

internal class ChatApiException(message: String) : Exception(message)

internal class ChatRepository(private val backendBaseUrl: String) {

    suspend fun send(messages: List<ChatMessage>): String = withContext(Dispatchers.IO) {
        val baseUrl = backendBaseUrl.trim().trimEnd('/')
        if (baseUrl.isBlank()) {
            throw ChatApiException("Backend NAVI AI belum dikonfigurasi.")
        }
        if (!baseUrl.startsWith("https://", ignoreCase = true)) {
            throw ChatApiException("Koneksi backend harus menggunakan HTTPS.")
        }
        if (messages.isEmpty() || messages.last().role != ChatMessage.USER) {
            throw ChatApiException("Tidak ada pesan baru untuk dikirim.")
        }

        val payload = JSONObject().put(
            "messages",
            JSONArray().apply {
                messages.takeLast(20).forEach { message ->
                    put(JSONObject().put("role", message.role).put("content", message.content))
                }
            },
        ).toString()
        val connection = (URL("$baseUrl/v1/chat").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doOutput = true
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }

        try {
            connection.outputStream.use { stream ->
                stream.write(payload.toByteArray(Charsets.UTF_8))
            }
            val status = connection.responseCode
            val responseText = (if (status in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader(Charsets.UTF_8)
                ?.use { it.readText() }
                .orEmpty()
            val response = runCatching { JSONObject(responseText) }.getOrNull()
            if (status !in 200..299) {
                val code = response?.optJSONObject("error")?.optString("code").orEmpty()
                throw ChatApiException(
                    when {
                        status == 429 || code == "rate_limited" -> "Terlalu banyak pesan. Coba lagi sebentar."
                        status == 503 || status == 502 || status == 504 ->
                            "NAVI belum dapat terhubung ke layanan AI. Coba lagi nanti."
                        else -> "Pesan belum dapat diproses. Periksa pesan lalu coba lagi."
                    },
                )
            }
            response?.optString("reply")?.takeIf(String::isNotBlank)
                ?: throw ChatApiException("NAVI menerima respons yang tidak valid. Coba lagi.")
        } catch (exception: ChatApiException) {
            throw exception
        } catch (_: IOException) {
            throw ChatApiException("NAVI tidak dapat terhubung. Periksa koneksi internet lalu coba lagi.")
        } finally {
            connection.disconnect()
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 10_000
        const val READ_TIMEOUT_MS = 35_000
    }
}
