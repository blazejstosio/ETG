package org.etg.migration.data.backup

import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.SecureRandom

data class NtfyMessage(val title: String, val text: String, val tag: String, val urgent: Boolean = false)

object NtfyClient {
    const val NO_CONNECTION = 0
    private const val TIMEOUT_MS = 10_000
    private const val TOPIC_CHARS = "abcdefghijkmnpqrstuvwxyz23456789"
    private val TOPIC = Regex("[-_A-Za-z0-9]{1,64}")
    private val LOCAL_HOSTS = setOf("localhost", "127.0.0.1")

    fun newTopic(): String {
        val random = SecureRandom()
        return "etg-" + (1..20).map { TOPIC_CHARS[random.nextInt(TOPIC_CHARS.length)] }.joinToString("")
    }

    fun isTopic(topic: String): Boolean = TOPIC.matches(topic)

    fun serverUrl(raw: String): String? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val uri = runCatching { URI(if ("://" in text) text else "https://$text") }.getOrNull() ?: return null
        val host = uri.host ?: return null
        val scheme = uri.scheme.lowercase()
        val allowed = scheme == "https" || (scheme == "http" && host.lowercase() in LOCAL_HOSTS)
        val extras = uri.userInfo != null || uri.query != null || uri.fragment != null ||
            uri.path.orEmpty().any { it != '/' }
        if (!allowed || extras) return null
        return scheme + "://" + host + if (uri.port > 0) ":${uri.port}" else ""
    }

    fun body(topic: String, message: NtfyMessage): String = buildJsonObject {
        put("topic", topic)
        put("title", message.title)
        put("message", message.text)
        put("priority", if (message.urgent) 4 else 3)
        putJsonArray("tags") { add(message.tag) }
    }.toString()

    fun shouldRetry(code: Int): Boolean = code == NO_CONNECTION || code == 429 || code >= 500

    fun send(server: String, topic: String, token: String?, message: NtfyMessage): Int = runCatching {
        val connection = URL("$server/").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.instanceFollowRedirects = false
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("User-Agent", "ETG")
            if (!token.isNullOrBlank()) connection.setRequestProperty("Authorization", "Bearer $token")
            connection.outputStream.use { it.write(body(topic, message).toByteArray(Charsets.UTF_8)) }
            connection.responseCode
        } finally {
            connection.disconnect()
        }
    }.getOrDefault(NO_CONNECTION)
}
