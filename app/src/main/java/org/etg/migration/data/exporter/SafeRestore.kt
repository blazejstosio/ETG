package org.etg.migration.data.exporter

import org.etg.migration.crypto.Sha256Helper
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

object SafeRestore {
    private const val MAX_COPIES = 999

    sealed interface Target {
        data object AlreadyThere : Target
        data class Write(val file: File, val renamed: Boolean) : Target
    }

    fun numbered(name: String, n: Int): String {
        if (n <= 0) return name
        val dot = name.lastIndexOf('.')
        return if (dot > 0) "${name.substring(0, dot)} ($n)${name.substring(dot)}" else "$name ($n)"
    }

    fun isSameOrNumbered(candidate: String, original: String): Boolean {
        if (candidate.equals(original, ignoreCase = true)) return true
        val dot = original.lastIndexOf('.')
        val stem = if (dot > 0) original.substring(0, dot) else original
        val ext = if (dot > 0) original.substring(dot) else ""
        if (!candidate.startsWith("$stem (", ignoreCase = true) || !candidate.endsWith(")$ext", ignoreCase = true)) return false
        val number = candidate.substring(stem.length + 2, candidate.length - ext.length - 1)
        return number.isNotEmpty() && number.all { it.isDigit() }
    }

    fun target(dir: File, name: String, sizeBytes: Long, expectedSha: String?): Target {
        for (n in 0..MAX_COPIES) {
            val file = File(dir, numbered(name, n))
            if (!file.exists()) return Target.Write(file, renamed = n > 0)
            if (file.isFile && file.length() == sizeBytes && sameContent(expectedSha) { file.inputStream() }) return Target.AlreadyThere
        }
        return Target.Write(File(dir, "${System.currentTimeMillis()}_$name"), renamed = true)
    }

    fun sameContent(expectedSha: String?, open: () -> InputStream?): Boolean {
        if (expectedSha.isNullOrBlank()) return true
        return runCatching {
            open()?.use { sha256(it).equals(expectedSha, ignoreCase = true) } ?: false
        }.getOrDefault(false)
    }

    private fun sha256(input: InputStream): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(128 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            md.update(buf, 0, n)
        }
        return Sha256Helper.toHex(md.digest())
    }
}
