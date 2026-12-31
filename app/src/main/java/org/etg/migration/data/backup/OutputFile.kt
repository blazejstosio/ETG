package org.etg.migration.data.backup

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.File

class OutputFile internal constructor(
    private val name: String?,
    private val path: String?,
    private val documentKey: String?,
    private val startedAtMs: Long
) {
    private val canonicalPath = path?.let { canonical(File(it)) }

    fun matches(file: File): Boolean =
        if (canonicalPath != null) canonical(file) == canonicalPath else matchesRecent(file.name, file.lastModified())

    fun matches(document: Uri, documentName: String, lastModifiedMs: Long): Boolean =
        keyOf(document).let { it != null && it == documentKey } ||
            documentPath(document).let { it != null && canonical(File(it)) == canonicalPath } ||
            (path == null && matchesRecent(documentName, lastModifiedMs))

    private fun matchesRecent(otherName: String, lastModifiedMs: Long): Boolean =
        name != null && otherName.equals(name, ignoreCase = true) && lastModifiedMs >= startedAtMs - RECENT_MS

    companion object {
        private const val RECENT_MS = 10 * 60_000L

        fun of(context: Context, uri: Uri): OutputFile = OutputFile(
            name = column(context, uri, OpenableColumns.DISPLAY_NAME),
            path = runCatching { pathOf(context, uri) }.getOrNull(),
            documentKey = keyOf(uri),
            startedAtMs = System.currentTimeMillis()
        )

        fun delete(context: Context, uri: Uri): Boolean =
            runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }.getOrDefault(false) ||
                runCatching {
                    context.contentResolver.openOutputStream(uri, "wt")?.close()
                    false
                }.getOrDefault(false)

        private fun canonical(file: File): String = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)

        private fun keyOf(uri: Uri): String? = runCatching {
            uri.authority + "|" + DocumentsContract.getDocumentId(uri)
        }.getOrNull()

        private fun pathOf(context: Context, uri: Uri): String? {
            if (uri.scheme == "file") return uri.path
            documentPath(uri)?.let { return it }
            val id = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
            val media = id?.takeIf { it.startsWith("msf:") }?.let {
                MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL, it.removePrefix("msf:").toLong())
            } ?: MediaStore.getMediaUri(context, uri) ?: return null
            @Suppress("DEPRECATION")
            return column(context, media, MediaStore.MediaColumns.DATA)
        }

        private fun documentPath(uri: Uri): String? {
            val id = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return null
            return when {
                id.startsWith("raw:") -> id.removePrefix("raw:")
                uri.authority == "com.android.externalstorage.documents" -> externalPath(id)
                else -> null
            }
        }

        private fun externalPath(documentId: String): String {
            val volume = documentId.substringBefore(':')
            val relative = documentId.substringAfter(':', "")
            val root = when (volume) {
                "primary" -> Environment.getExternalStorageDirectory()
                "home" -> Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
                else -> File("/storage/$volume")
            }
            return File(root, relative).path
        }

        private fun column(context: Context, uri: Uri, name: String): String? = runCatching {
            context.contentResolver.query(uri, arrayOf(name), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }
}
