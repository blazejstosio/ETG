package org.etg.migration.data.exporter

import org.etg.migration.model.ContactRecord

class ContactMatcher {
    private val byId = hashMapOf<Long, MutableSet<String>>()
    private val idsByName = hashMapOf<String, MutableSet<Long>>()

    fun addName(contactId: Long, name: String) {
        idsByName.getOrPut(nameKey(name)) { linkedSetOf() } += contactId
        byId.getOrPut(contactId) { hashSetOf() }
    }

    fun addValue(contactId: Long, kind: Kind, value: String) {
        val clean = kind.normalize(value)
        if (clean.isNotEmpty()) byId.getOrPut(contactId) { hashSetOf() } += "${kind.name}|$clean"
    }

    fun alreadyThere(contact: ContactRecord): Boolean {
        val ids = idsByName[nameKey(contact.displayName)] ?: return false
        val wanted = valuesOf(contact)
        return ids.any { byId[it].orEmpty().containsAll(wanted) }
    }

    enum class Kind(val normalize: (String) -> String) {
        PHONE({ s ->
            val digits = s.filter { it.isDigit() }
            digits.takeLast(9).ifEmpty { s.trim().lowercase() }
        }),
        EMAIL({ it.trim().lowercase() }),
        ADDRESS({ s -> s.lowercase().filter { it.isLetterOrDigit() } }),
        WEBSITE({ it.trim().lowercase() }),
        EVENT({ it.trim() }),
        ORGANIZATION({ it.trim().lowercase() }),
        JOB({ it.trim().lowercase() }),
        NOTE({ s -> s.filterNot { it.isWhitespace() } }),
        EXTRA({ it.trim().lowercase() })
    }

    companion object {
        fun nameKey(name: String): String = name.trim().lowercase()

        fun valuesOf(contact: ContactRecord): Set<String> {
            val out = hashSetOf<String>()
            fun add(kind: Kind, value: String) {
                val clean = kind.normalize(value)
                if (clean.isNotEmpty()) out += "${kind.name}|$clean"
            }
            contact.phones.forEach { add(Kind.PHONE, it.number) }
            contact.emails.forEach { add(Kind.EMAIL, it.address) }
            contact.addresses.forEach { a -> add(Kind.ADDRESS, a.formatted.ifBlank { a.street.ifBlank { a.city } }) }
            contact.websites.forEach { add(Kind.WEBSITE, it) }
            contact.events.forEach { add(Kind.EVENT, it.startDate) }
            contact.extras.forEach { add(Kind.EXTRA, it.data["data1"].orEmpty()) }
            add(Kind.ORGANIZATION, contact.organization)
            add(Kind.JOB, contact.jobTitle)
            add(Kind.NOTE, contact.note)
            return out
        }
    }
}
