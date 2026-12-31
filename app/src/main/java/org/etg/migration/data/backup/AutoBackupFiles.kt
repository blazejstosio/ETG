package org.etg.migration.data.backup

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

object AutoBackupFiles {
    const val PREFIX = "ETG_Backup_auto_"
    const val TEMP_PREFIX = "ETG_auto_tmp_"
    private val MANUAL = Regex("^ETG_Backup_\\d{8}_\\d{4}.*$", RegexOption.IGNORE_CASE)
    private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd_HHmm", Locale.US)

    fun isAutoBackup(name: String): Boolean = name.startsWith(PREFIX) || name.startsWith(TEMP_PREFIX)

    fun isBackup(name: String): Boolean = isAutoBackup(name) || MANUAL.matches(name)

    fun pathHasBackup(path: String): Boolean = path.split('/').any { isBackup(it) }

    fun stem(deviceTag: String, at: LocalDateTime): String = PREFIX + deviceTag + "_" + STAMP.format(at)

    fun tempPrefix(deviceTag: String): String = TEMP_PREFIX + deviceTag + "_"

    fun expired(names: List<String>, deviceTag: String, keep: Int): List<String> {
        if (keep <= 0) return emptyList()
        val own = Regex("^" + Regex.escape(PREFIX + deviceTag + "_") + "\\d{8}_\\d{4}.*$")
        return names.filter { own.matches(it) }.sortedDescending().drop(keep)
    }
}
