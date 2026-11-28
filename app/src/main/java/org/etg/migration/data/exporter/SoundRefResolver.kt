package org.etg.migration.data.exporter

import android.content.ContentValues
import android.content.Context
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import org.etg.migration.model.SoundRef
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

object SoundRefResolver {
    fun describe(context: Context, uriString: String?): SoundRef? {
        if (uriString == null) return null
        if (uriString.isBlank()) return SoundRef(silent = true)
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return null
        val cr = context.contentResolver
        val fromStore = runCatching {
            cr.query(
                uri,
                arrayOf(MediaStore.MediaColumns.TITLE, MediaStore.MediaColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { c ->
                if (c.moveToFirst()) {
                    val t = c.getColumnIndex(MediaStore.MediaColumns.TITLE)
                    val d = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                    SoundRef(
                        title = if (t >= 0) c.getString(t).orEmpty() else "",
                        displayName = if (d >= 0) c.getString(d).orEmpty() else ""
                    )
                } else null
            }
        }.getOrNull()
        val title = runCatching { RingtoneManager.getRingtone(context, uri)?.getTitle(context) }.getOrNull()
            ?.takeIf { it.isNotBlank() && !it.contains("://") }
        if (fromStore != null && (fromStore.title.isNotBlank() || fromStore.displayName.isNotBlank())) {
            return if (fromStore.title.contains("://") && title != null) fromStore.copy(title = title) else fromStore
        }
        return title?.let { SoundRef(title = it) }
    }

    fun describeDefault(context: Context, type: Int): SoundRef? {
        val uri = runCatching { RingtoneManager.getActualDefaultRingtoneUri(context, type) }.getOrNull()
        return if (uri == null) SoundRef(silent = true) else describe(context, uri.toString())
    }

    fun resolve(context: Context, ref: SoundRef?, type: Int = RingtoneManager.TYPE_ALL): String? {
        if (ref == null) return null
        if (ref.silent) return ""
        findInMediaStore(context, ref)?.let { return it.toString() }
        return findSystemTone(context, ref, type)?.toString()
    }

    fun applyDefault(context: Context, type: Int, ref: SoundRef?): Boolean {
        val resolved = resolve(context, ref, type) ?: return false
        return setDefault(context, type, resolved)
    }

    fun setDefault(context: Context, type: Int, uri: String): Boolean = runCatching {
        val target = uri.takeIf { it.isNotEmpty() }?.let(Uri::parse)
        RingtoneManager.setActualDefaultRingtoneUri(context, type, target)
        val now = RingtoneManager.getActualDefaultRingtoneUri(context, type)
        if (target == null) now == null else now?.path == target.path
    }.getOrDefault(false)

    class SoundData(val bytes: ByteArray, val extension: String)

    fun readDefault(context: Context, type: Int): SoundData? {
        val actual = runCatching { RingtoneManager.getActualDefaultRingtoneUri(context, type) }.getOrNull() ?: return null
        val cr = context.contentResolver
        val fromActual = runCatching { cr.openInputStream(actual)?.use { readLimited(it) } }.getOrNull()
        val bytes = fromActual ?: runCatching {
            RingtoneManager.openDefaultRingtoneUri(context, RingtoneManager.getDefaultUri(type))
                ?.use { afd -> afd.createInputStream().use { readLimited(it) } }
        }.getOrNull() ?: return null
        if (bytes.isEmpty()) return null
        val mime = runCatching { cr.getType(actual) }.getOrNull().orEmpty()
        return SoundData(bytes, extensionFor(bytes, mime))
    }

    fun install(context: Context, type: Int, ref: SoundRef, file: File): Uri? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || !file.isFile || file.length() == 0L) return null
        val ext = file.extension.ifBlank { "ogg" }
        val name = ref.displayName.ifBlank { safeName(ref.title, "sound") + "." + ext }
        val dir = when (type) {
            RingtoneManager.TYPE_NOTIFICATION -> Environment.DIRECTORY_NOTIFICATIONS
            RingtoneManager.TYPE_ALARM -> Environment.DIRECTORY_ALARMS
            else -> Environment.DIRECTORY_RINGTONES
        }
        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val cr = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeFor(ext))
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$dir/")
            if (ref.title.isNotBlank() && !ref.title.contains("://")) put(MediaStore.MediaColumns.TITLE, ref.title)
            put(MediaStore.Audio.Media.IS_RINGTONE, type == RingtoneManager.TYPE_RINGTONE)
            put(MediaStore.Audio.Media.IS_NOTIFICATION, type == RingtoneManager.TYPE_NOTIFICATION)
            put(MediaStore.Audio.Media.IS_ALARM, type == RingtoneManager.TYPE_ALARM)
            put(MediaStore.Audio.Media.IS_MUSIC, false)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = runCatching { cr.insert(collection, values) }.getOrNull() ?: return null
        val ok = runCatching {
            cr.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } } != null
        }.getOrDefault(false)
        if (!ok) {
            runCatching { cr.delete(uri, null, null) }
            return null
        }
        runCatching { cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) }
        return uri
    }

    fun archiveName(ref: SoundRef, fallback: String, extension: String): String =
        ref.displayName.ifBlank { safeName(ref.title, fallback) + "." + extension }

    private fun safeName(title: String, fallback: String): String {
        val base = if (title.contains("://")) title.substringAfterLast('/') else title
        return base.replace(Regex("[\\\\/:*?\"<>|\u0000-\u001F]"), "_").trim().take(60).ifBlank { fallback }
    }

    private const val MAX_SOUND_BYTES = 15L * 1024 * 1024

    private fun readLimited(input: InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > MAX_SOUND_BYTES) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun extensionFor(bytes: ByteArray, mime: String): String {
        fun at(i: Int, s: String) = bytes.size >= i + s.length && String(bytes, i, s.length, Charsets.ISO_8859_1) == s
        return when {
            at(0, "OggS") -> "ogg"
            at(0, "ID3") || (bytes.size > 1 && bytes[0] == 0xFF.toByte() && (bytes[1].toInt() and 0xE0) == 0xE0) -> "mp3"
            at(4, "ftyp") -> "m4a"
            at(0, "RIFF") -> "wav"
            at(0, "fLaC") -> "flac"
            mime.contains("mpeg") -> "mp3"
            mime.contains("mp4") || mime.contains("aac") -> "m4a"
            mime.contains("wav") -> "wav"
            mime.contains("flac") -> "flac"
            else -> "ogg"
        }
    }

    private fun mimeFor(ext: String): String = when (ext.lowercase()) {
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "wav" -> "audio/x-wav"
        "flac" -> "audio/flac"
        else -> "audio/ogg"
    }

    private fun findInMediaStore(context: Context, ref: SoundRef): Uri? {
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }
        val (selection, args) = when {
            ref.displayName.isNotBlank() -> "${MediaStore.MediaColumns.DISPLAY_NAME} = ?" to arrayOf(ref.displayName)
            ref.title.isNotBlank() -> "${MediaStore.MediaColumns.TITLE} = ?" to arrayOf(ref.title)
            else -> return null
        }
        return runCatching {
            context.contentResolver.query(
                collection,
                arrayOf(MediaStore.MediaColumns._ID),
                selection,
                args,
                null
            )?.use { c ->
                if (c.moveToFirst()) Uri.withAppendedPath(collection, c.getLong(0).toString()) else null
            }
        }.getOrNull()
    }

    private fun findSystemTone(context: Context, ref: SoundRef, type: Int): Uri? {
        val wanted = ref.title.ifBlank { ref.displayName.substringBeforeLast('.') }.trim()
        if (wanted.isEmpty()) return null
        return runCatching {
            val manager = RingtoneManager(context).apply { setType(type) }
            val cursor = manager.cursor
            var match: Uri? = null
            while (cursor.moveToNext()) {
                val title = cursor.getString(RingtoneManager.TITLE_COLUMN_INDEX).orEmpty()
                if (title.equals(wanted, ignoreCase = true)) {
                    match = manager.getRingtoneUri(cursor.position)
                    break
                }
            }
            match
        }.getOrNull()
    }
}
