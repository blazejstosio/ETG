package org.etg.migration.data.archive

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import org.etg.migration.crypto.EtgCryptoFormat
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.util.Locale

data class BackupCandidate(
    val name: String,
    val isFolder: Boolean,
    val uri: Uri,
    val subFolder: String,
    val sizeBytes: Long,
    val lastModified: Long,
    val encrypted: Boolean
)

object BackupLocator {
    private const val MANIFEST = "manifest.json"
    private val ZIP_MAGIC = byteArrayOf(0x50, 0x4B, 0x03, 0x04)
    private const val TAIL_BYTES = 256 * 1024

    fun find(context: Context, treeUri: Uri): List<BackupCandidate> {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return emptyList()
        if (hasManifest(root)) {
            return listOf(
                BackupCandidate(
                    name = root.name ?: "USB",
                    isFolder = true,
                    uri = root.uri,
                    subFolder = "",
                    sizeBytes = 0L,
                    lastModified = root.lastModified(),
                    encrypted = isManifestEncrypted(root)
                )
            )
        }
        val out = mutableListOf<BackupCandidate>()
        for (child in runCatching { root.listFiles().toList() }.getOrDefault(emptyList())) {
            val name = child.name ?: continue
            if (child.isDirectory) {
                if (runCatching { hasManifest(child) }.getOrDefault(false)) {
                    out += BackupCandidate(
                        name = name,
                        isFolder = true,
                        uri = child.uri,
                        subFolder = name,
                        sizeBytes = 0L,
                        lastModified = child.lastModified(),
                        encrypted = isManifestEncrypted(child)
                    )
                }
            } else if (child.isFile && looksLikeArchiveName(name)) {
                val kind = runCatching { probeFile(context, child.uri) }.getOrNull() ?: continue
                out += BackupCandidate(
                    name = name,
                    isFolder = false,
                    uri = child.uri,
                    subFolder = "",
                    sizeBytes = child.length(),
                    lastModified = child.lastModified(),
                    encrypted = kind
                )
            }
        }
        return out.sortedByDescending { it.lastModified }
    }

    fun toSource(treeUri: Uri, candidate: BackupCandidate): ArchiveSource =
        if (candidate.isFolder) {
            ArchiveSource.UsbFolder(treeUri, candidate.name, candidate.subFolder)
        } else {
            ArchiveSource.SafUri(candidate.uri, candidate.name)
        }

    private fun hasManifest(dir: DocumentFile): Boolean =
        dir.findFile(MANIFEST) != null || dir.findFile(MANIFEST + UsbFolderArchiveSink.ENCRYPTED_SUFFIX) != null

    private fun isManifestEncrypted(dir: DocumentFile): Boolean =
        dir.findFile(MANIFEST + UsbFolderArchiveSink.ENCRYPTED_SUFFIX) != null

    private fun looksLikeArchiveName(name: String): Boolean {
        val n = name.lowercase(Locale.US)
        return n.endsWith(".etg") || n.endsWith(".zip") || n.startsWith("etg_backup")
    }

    private fun probeFile(context: Context, uri: Uri): Boolean? {
        val header = ByteArray(EtgCryptoFormat.HEADER_SIZE)
        val read = context.contentResolver.openInputStream(uri)?.use { input ->
            var total = 0
            while (total < header.size) {
                val n = input.read(header, total, header.size - total)
                if (n <= 0) break
                total += n
            }
            total
        } ?: return null
        if (read >= EtgCryptoFormat.HEADER_SIZE && EtgCryptoFormat.isEncryptedEtgHeader(header)) return true
        val isZip = read >= 4 && (0 until 4).all { header[it] == ZIP_MAGIC[it] }
        if (!isZip) return null
        return if (zipTailMentionsManifest(context, uri)) false else null
    }

    private fun zipTailMentionsManifest(context: Context, uri: Uri): Boolean = runCatching {
        context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
            FileInputStream(pfd.fileDescriptor).channel.use { channel ->
                val size = channel.size()
                val len = minOf(size, TAIL_BYTES.toLong()).toInt()
                val buf = ByteBuffer.allocate(len)
                channel.position(size - len)
                while (buf.hasRemaining() && channel.read(buf) > 0) Unit
                String(buf.array(), 0, buf.position(), Charsets.ISO_8859_1).contains(MANIFEST)
            }
        } ?: false
    }.getOrDefault(true)
}
