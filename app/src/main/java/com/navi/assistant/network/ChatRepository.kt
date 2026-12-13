package com.navi.assistant.network

import com.navi.assistant.data.ChatMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.pow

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

        // Pre-flight health check
        checkBackendHealth(baseUrl)

        sendWithRetry(baseUrl, messages)
    }

    private suspend fun checkBackendHealth(baseUrl: String) {
        val healthUrl = URL("$baseUrl/health").openConnection() as HttpURLConnection
        healthUrl.apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = HEALTH_READ_TIMEOUT_MS
            setRequestProperty("Accept", "application/json")
        }
        try {
            val status = healthUrl.responseCode
            if (status !in 200..299) {
                throw ChatApiException("Backend tidak sehat (status: $status).")
            }
            val responseText = healthUrl.inputStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val response = runCatching { JSONObject(responseText) }.getOrNull()
            if (response?.optString("status") != "ok") {
                throw ChatApiException("Backend tidak siap.")
            }
        } catch (e: ChatApiException) {
            throw e
        } catch (_: IOException) {
            throw ChatApiException("Tidak dapat menghubungi backend. Periksa koneksi.")
        } finally {
            healthUrl.disconnect()
        }
    }

    private suspend fun sendWithRetry(baseUrl: String, messages: List<ChatMessage>): String {
        var lastException: Exception? = null
        repeat(MAX_RETRIES) { attempt ->
            try {
                return sendSingleRequest(baseUrl, messages)
            } catch (e: ChatApiException) {
                lastException = e
                // Don't retry on client errors (4xx) except rate limit
                val isRetryable = when {
                    e.message?.contains("429") == true || e.message?.contains("rate_limited") == true -> true
                    e.message?.contains("503") == true || e.message?.contains("502") == true || e.message?.contains("504") == true -> true
                    e.message?.contains("koneksi") == true || e.message?.contains("terhubung") == true -> true
                    else -> false
                }
                if (!isRetryable || attempt == MAX_RETRIES - 1) {
                    throw e
                }
                // Exponential backoff: 1s, 2s, 4s
                delay((2.0.pow(attempt) * 1000).toLong())
            } catch (e: IOException) {
                lastException = e
                if (attempt == MAX_RETRIES - 1) {
                    throw ChatApiException("NAVI tidak dapat terhubung. Periksa koneksi internet lalu coba lagi.")
                }
                delay((2.0.pow(attempt) * 1000).toLong())
            }
        }
        throw lastException ?: ChatApiException("Gagal mengirim pesan setelah beberapa percobaan.")
    }

    private suspend fun sendSingleRequest(baseUrl: String, messages: List<ChatMessage>): String = withContext(Dispatchers.IO) {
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
                val errorMessage = when {
                    status == 429 || code == "rate_limited" -> "Terlalu banyak pesan. Coba lagi sebentar."
                    status == 503 || status == 502 || status == 504 ->
                        "NAVI belum dapat terhubung ke layanan AI. Coba lagi nanti."
                    status == 400 -> "Permintaan tidak valid. Periksa pesan lalu coba lagi."
                    status == 500 -> "Kesalahan server backend. Coba lagi nanti."
                    else -> "Pesan belum dapat diproses (kode: $status). Coba lagi."
                }
                throw ChatApiException(errorMessage)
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
        const val READ_TIMEOUT_MS = 30_000 // Must be < backend total timeout (32s)
        const val HEALTH_READ_TIMEOUT_MS = 5_000
        const val MAX_RETRIES = 3
    }
}
