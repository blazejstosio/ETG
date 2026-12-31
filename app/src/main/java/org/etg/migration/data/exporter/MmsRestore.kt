package org.etg.migration.data.exporter

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.Telephony
import org.etg.migration.model.MmsAddressRecord
import org.etg.migration.model.MmsPartRecord
import org.etg.migration.model.MmsRecord
import java.io.File

class MmsRestore(
    private val context: Context,
    all: List<MmsRecord>,
    private val attachment: (String) -> File?
) {
    enum class Result { RESTORED, SKIPPED, FAILED }

    private val cr = context.contentResolver
    private val ownNumber = ownNumberOf(all)
    private val existing = hashMapOf<String, ArrayDeque<Long>>()
    private val signatures = hashMapOf<Long, String>()

    init {
        runCatching {
            cr.query(
                Telephony.Mms.CONTENT_URI,
                arrayOf(Telephony.Mms._ID, Telephony.Mms.DATE, Telephony.Mms.MESSAGE_BOX, Telephony.Mms.THREAD_ID),
                null,
                null,
                null
            )?.use { c ->
                while (c.moveToNext()) {
                    existing.getOrPut(slot(c.getLong(1), c.getInt(2), c.getLong(3))) { ArrayDeque() } += c.getLong(0)
                }
            }
        }
    }

    fun restore(mms: MmsRecord): Result {
        val people = recipientsOf(mms, ownNumber)
        val threadId = if (people.isEmpty()) 0L else {
            runCatching { Telephony.Threads.getOrCreateThreadId(context, people.toSet()) }.getOrDefault(0L)
        }
        val box = safeBox(mms.msgBox)
        val sameTime = existing[slot(mms.dateSec, box, threadId)]
        val parts = mms.parts.filter { it.attachmentArchivePath != null || it.text != null || it.contentType.startsWith("text/") }
        val signature = signatureOf(parts.map { it.contentType to it.text })
        val known = sameTime?.firstOrNull { id -> signatures.getOrPut(id) { storedSignature(id) } == signature }
        if (known != null) {
            sameTime.remove(known)
            return Result.SKIPPED
        }
        val files = parts.map { part -> part.attachmentArchivePath?.let(attachment) }
        if (parts.indices.any { parts[it].attachmentArchivePath != null && files[it] == null }) return Result.FAILED

        var uri: Uri? = null
        return runCatching {
            val message = cr.insert(Telephony.Mms.CONTENT_URI, messageValues(mms, box, threadId)) ?: error("insert returned null")
            uri = message
            val id = ContentUris.parseId(message)
            val base = Uri.parse("content://mms/$id")
            addressRows(mms, box).forEach { insertAddress(base, it) }
            parts.forEachIndexed { i, part -> insertPart(base, i, part, files[i]) }
            Result.RESTORED
        }.getOrElse {
            uri?.let { row -> runCatching { cr.delete(row, null, null) } }
            Result.FAILED
        }
    }

    private fun messageValues(mms: MmsRecord, box: Int, threadId: Long) = ContentValues().apply {
        val incoming = box == Telephony.Mms.MESSAGE_BOX_INBOX
        if (threadId > 0L) put(Telephony.Mms.THREAD_ID, threadId)
        put(Telephony.Mms.DATE, mms.dateSec)
        if (mms.dateSentSec > 0L) put(Telephony.Mms.DATE_SENT, mms.dateSentSec)
        put(Telephony.Mms.MESSAGE_BOX, box)
        put(Telephony.Mms.READ, mms.read)
        put(Telephony.Mms.SEEN, 1)
        put(Telephony.Mms.MESSAGE_TYPE, if (incoming) TYPE_RETRIEVED else TYPE_SEND_REQUEST)
        put(Telephony.Mms.MMS_VERSION, MMS_VERSION_1_2)
        put(Telephony.Mms.CONTENT_TYPE, "application/vnd.wap.multipart.related")
        if (!mms.subject.isNullOrBlank()) {
            put(Telephony.Mms.SUBJECT, mms.subject)
            put(Telephony.Mms.SUBJECT_CHARSET, mms.subjectCharset)
        }
    }

    private fun insertAddress(base: Uri, address: MmsAddressRecord) {
        val values = ContentValues().apply {
            put(Telephony.Mms.Addr.ADDRESS, address.address)
            put(Telephony.Mms.Addr.TYPE, address.type)
            put(Telephony.Mms.Addr.CHARSET, CHARSET_UTF8)
        }
        cr.insert(Uri.withAppendedPath(base, "addr"), values) ?: error("address not saved")
    }

    private fun insertPart(base: Uri, index: Int, part: MmsPartRecord, file: File?) {
        val name = part.fileName?.takeIf { it.isNotBlank() }
        val values = ContentValues().apply {
            put(Telephony.Mms.Part.SEQ, 0)
            put(Telephony.Mms.Part.CONTENT_TYPE, part.contentType)
            put(Telephony.Mms.Part.CONTENT_ID, "<etg_part_$index>")
            put(Telephony.Mms.Part.CONTENT_LOCATION, "${index}_${name ?: "part"}")
            if (name != null) {
                put(Telephony.Mms.Part.NAME, name)
                put(Telephony.Mms.Part.FILENAME, name)
            }
            if (file == null) {
                put(Telephony.Mms.Part.CHARSET, CHARSET_UTF8)
                put(Telephony.Mms.Part.TEXT, part.text.orEmpty())
            }
        }
        val uri = cr.insert(Uri.withAppendedPath(base, "part"), values) ?: error("part not saved")
        if (file != null) {
            cr.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out, 64 * 1024) } } ?: error("part not writable")
        }
    }

    private fun storedSignature(id: Long): String {
        val parts = mutableListOf<Pair<String, String?>>()
        runCatching {
            cr.query(
                Uri.parse("content://mms/part"),
                arrayOf(Telephony.Mms.Part.CONTENT_TYPE, Telephony.Mms.Part.TEXT),
                "${Telephony.Mms.Part.MSG_ID} = ?",
                arrayOf(id.toString()),
                null
            )?.use { c -> while (c.moveToNext()) parts += c.getString(0).orEmpty() to c.getString(1) }
        }
        return signatureOf(parts)
    }

    companion object {
        const val SMIL = "application/smil"
        private const val FROM = 137
        private const val TO = 151
        private const val TYPE_RETRIEVED = 132
        private const val TYPE_SEND_REQUEST = 128
        private const val MMS_VERSION_1_2 = 18
        private const val CHARSET_UTF8 = 106
        private const val OWN_ADDRESS = "insert-address-token"

        private fun slot(dateSec: Long, box: Int, threadId: Long) = "$dateSec|$box|$threadId"

        fun safeBox(box: Int): Int =
            if (box == Telephony.Mms.MESSAGE_BOX_OUTBOX) Telephony.Mms.MESSAGE_BOX_FAILED else box

        fun safeSmsType(type: Int): Int =
            if (type == Telephony.Sms.MESSAGE_TYPE_OUTBOX || type == Telephony.Sms.MESSAGE_TYPE_QUEUED) {
                Telephony.Sms.MESSAGE_TYPE_FAILED
            } else type

        fun signatureOf(parts: List<Pair<String, String?>>): String =
            parts.filter { it.first != SMIL }.map { "${it.first}\u0001${it.second.orEmpty()}" }.sorted().joinToString("\u0002")

        fun ownNumberOf(all: List<MmsRecord>): String? =
            all.filter { it.msgBox == 1 }
                .flatMap { m -> m.addresses.filter { it.type == TO }.map { SelectionCatalog.addressKey(it.address) }.distinct() }
                .groupingBy { it }.eachCount().maxByOrNull { it.value }?.key

        fun recipientsOf(mms: MmsRecord, ownNumber: String?): List<String> {
            if (mms.recipients.isNotEmpty()) return mms.recipients
            val others = mms.addresses.filter { it.type != FROM }
            if (mms.msgBox != 1) return others.map { it.address }.distinct()
            val sender = mms.addresses.filter { it.type == FROM }.map { it.address }
            val group = if (others.size > 1) {
                others.map { it.address }.filter { SelectionCatalog.addressKey(it) != ownNumber }
            } else emptyList()
            return (sender + group).distinctBy { SelectionCatalog.addressKey(it) }
        }

        fun addressRows(mms: MmsRecord, box: Int): List<MmsAddressRecord> {
            val rows = mms.addresses.toMutableList()
            if (box != 1 && rows.none { it.type == FROM }) rows.add(0, MmsAddressRecord(OWN_ADDRESS, FROM))
            if (box == 1 && rows.none { it.type == FROM }) mms.recipients.firstOrNull()?.let { rows.add(0, MmsAddressRecord(it, FROM)) }
            if (box != 1 && rows.none { it.type != FROM }) mms.recipients.forEach { rows += MmsAddressRecord(it, TO) }
            return rows
        }
    }
}
