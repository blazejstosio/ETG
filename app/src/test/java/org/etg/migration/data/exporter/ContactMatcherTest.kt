package org.etg.migration.data.exporter

import org.etg.migration.codec.VCardCodec
import org.etg.migration.data.exporter.ContactMatcher.Kind
import org.etg.migration.model.ContactDataRow
import org.etg.migration.model.ContactEmail
import org.etg.migration.model.ContactPhone
import org.etg.migration.model.ContactRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactMatcherTest {
    private fun anna(email: String) = ContactRecord(displayName = "Anna Example", emails = listOf(ContactEmail(email)))

    @Test
    fun sameNameWithAnotherEmailIsAnotherPerson() {
        val matcher = ContactMatcher()
        matcher.addName(1, "Anna Example")
        matcher.addValue(1, Kind.EMAIL, "anna@one.example")
        assertTrue(matcher.alreadyThere(anna("Anna@one.example")))
        assertFalse(matcher.alreadyThere(anna("anna@two.example")))
    }

    @Test
    fun sharedPhoneIsNotEnoughWhenSomethingWouldBeLost() {
        val matcher = ContactMatcher()
        matcher.addName(1, "Jan")
        matcher.addValue(1, Kind.PHONE, "+48 600 100 200")
        val jan = ContactRecord(displayName = "Jan", phones = listOf(ContactPhone("600100200", 2)))
        assertTrue(matcher.alreadyThere(jan))
        assertFalse(matcher.alreadyThere(jan.copy(note = "door code 12")))
        assertFalse(matcher.alreadyThere(jan.copy(phones = jan.phones + ContactPhone("600100201", 2))))
        assertFalse(matcher.alreadyThere(jan.copy(displayName = "Jan Nowak")))
    }

    @Test
    fun valuesOfTwoPeopleAreNotMixed() {
        val matcher = ContactMatcher()
        matcher.addName(1, "Jan")
        matcher.addValue(1, Kind.PHONE, "111222333")
        matcher.addName(2, "Jan")
        matcher.addValue(2, Kind.EMAIL, "jan@example.org")
        val both = ContactRecord(
            displayName = "Jan", phones = listOf(ContactPhone("111222333", 2)), emails = listOf(ContactEmail("jan@example.org"))
        )
        assertFalse(matcher.alreadyThere(both))
    }

    @Test
    fun nicknameSurvivesVCard() {
        val nick = ContactDataRow("vnd.android.cursor.item/nickname", mapOf("data1" to "Ania, ta z pracy"))
        val decoded = VCardCodec.decodeAll(VCardCodec.encodeSingle(anna("a@b.example").copy(extras = listOf(nick))))
        assertEquals(listOf(nick), decoded.single().extras)
    }
}
