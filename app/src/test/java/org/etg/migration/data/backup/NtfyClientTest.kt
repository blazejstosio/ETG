package org.etg.migration.data.backup

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NtfyClientTest {
    @Test
    fun acceptsOnlyPlainHttpsAddresses() {
        assertEquals("https://ntfy.sh", NtfyClient.serverUrl(" https://ntfy.sh/ "))
        assertEquals("https://ntfy.example.org:8443", NtfyClient.serverUrl("ntfy.example.org:8443"))
        assertEquals("http://127.0.0.1:8099", NtfyClient.serverUrl("http://127.0.0.1:8099"))
        listOf("", "http://ntfy.sh", "ftp://ntfy.sh", "https://ntfy.sh/topic", "https://user:pw@ntfy.sh", "https://", "https://a b").forEach {
            assertNull(it, NtfyClient.serverUrl(it))
        }
    }

    @Test
    fun checksTopics() {
        assertTrue(NtfyClient.isTopic("etg-Abc_123"))
        listOf("", "za polski", "żółw", "a/b", "x".repeat(65)).forEach { assertFalse(it, NtfyClient.isTopic(it)) }
    }

    @Test
    fun generatesValidUniqueTopics() {
        val first = NtfyClient.newTopic()
        assertTrue(NtfyClient.isTopic(first))
        assertNotEquals(first, NtfyClient.newTopic())
    }

    @Test
    fun keepsPolishCharactersAndQuotesInBody() {
        val json = Json.parseToJsonElement(NtfyClient.body("t", NtfyMessage("Kopia – błąd", "Zażółć \"gęślą\"\njaźń", "x", urgent = true))).jsonObject
        assertEquals("t", json.getValue("topic").jsonPrimitive.content)
        assertEquals("Kopia – błąd", json.getValue("title").jsonPrimitive.content)
        assertEquals("Zażółć \"gęślą\"\njaźń", json.getValue("message").jsonPrimitive.content)
        assertEquals("4", json.getValue("priority").jsonPrimitive.content)
        assertEquals("x", json.getValue("tags").jsonArray.single().jsonPrimitive.content)
    }

    @Test
    fun retriesOnlyTemporaryErrors() {
        listOf(NtfyClient.NO_CONNECTION, 429, 500, 503).forEach { assertTrue(NtfyClient.shouldRetry(it)) }
        listOf(200, 301, 400, 401, 403, 404).forEach { assertFalse(NtfyClient.shouldRetry(it)) }
    }
}
