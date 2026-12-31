package org.etg.migration.data.exporter

import org.etg.migration.model.MmsAddressRecord
import org.etg.migration.model.MmsRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class MmsRestoreTest {
    private val from = 137
    private val to = 151
    private val me = "+48500000001"

    private fun inbox(sender: String, vararg receivers: String) = MmsRecord(
        id = 1, dateSec = 1, msgBox = 1,
        addresses = listOf(MmsAddressRecord(sender, from)) + receivers.map { MmsAddressRecord(it, to) }
    )

    @Test
    fun oldBackupsFindTheConversationWithoutTheOwnNumber() {
        val single = inbox("+48600000002", me)
        val group = inbox("+48600000002", me, "+48600000003")
        val own = MmsRestore.ownNumberOf(listOf(single, group, inbox("+48600000003", me)))
        assertEquals(listOf("+48600000002"), MmsRestore.recipientsOf(single, own))
        assertEquals(listOf("+48600000002", "+48600000003"), MmsRestore.recipientsOf(group, own))
    }

    @Test
    fun storedRecipientsWin() {
        assertEquals(listOf("+48600000009"), MmsRestore.recipientsOf(inbox("x", me).copy(recipients = listOf("+48600000009")), null))
    }

    @Test
    fun sentMessagesGoToTheirReceivers() {
        val sent = MmsRecord(id = 2, dateSec = 1, msgBox = 2, addresses = listOf(MmsAddressRecord("+48600000002", to)))
        assertEquals(listOf("+48600000002"), MmsRestore.recipientsOf(sent, null))
        assertEquals("insert-address-token", MmsRestore.addressRows(sent, 2).first { it.type == from }.address)
    }

    @Test
    fun waitingMessagesAreNeverSentAgain() {
        assertEquals(5, MmsRestore.safeBox(4))
        assertEquals(1, MmsRestore.safeBox(1))
        assertEquals(5, MmsRestore.safeSmsType(4))
        assertEquals(5, MmsRestore.safeSmsType(6))
        assertEquals(2, MmsRestore.safeSmsType(2))
    }

    @Test
    fun signatureIgnoresLayoutAndOrder() {
        val a = MmsRestore.signatureOf(listOf("application/smil" to "<smil/>", "image/jpeg" to null, "text/plain" to "hi"))
        assertEquals(a, MmsRestore.signatureOf(listOf("text/plain" to "hi", "image/jpeg" to null)))
        assertNotEquals(a, MmsRestore.signatureOf(listOf("text/plain" to "hello", "image/jpeg" to null)))
    }
}
