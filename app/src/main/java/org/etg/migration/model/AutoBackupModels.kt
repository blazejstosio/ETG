package org.etg.migration.model

import kotlinx.serialization.Serializable

@Serializable
enum class AutoBackupMode {
    REMIND,
    AUTOMATIC
}

enum class AutoBackupProblem {
    NO_CATEGORIES,
    NO_FOLDER,
    NO_PASSWORD,
    NO_PERMISSION,
    NO_FILE_ACCESS,
    USB_MISSING,
    FOLDER_GONE,
    BUSY
}

@Serializable
data class AutoBackupConfig(
    val enabled: Boolean = false,
    val intervalDays: Int = 7,
    val hour: Int = 20,
    val minute: Int = 0,
    val mode: AutoBackupMode = AutoBackupMode.REMIND,
    val treeUri: String = "",
    val folderLabel: String = "",
    val onUsb: Boolean = false,
    val categories: Set<ExportCategory> = DEFAULT_CATEGORIES,
    val includeVideos: Boolean = true,
    val includeApks: Boolean = false,
    val encrypt: Boolean = true,
    val keepCopies: Int = 3,
    val nextAtMs: Long = 0L,
    val lastBackupAtMs: Long = 0L,
    val ntfy: Boolean = false,
    val ntfyServer: String = "https://ntfy.sh",
    val ntfyTopic: String = ""
) {
    companion object {
        val INTERVALS = listOf(1, 3, 7, 14, 30)
        val KEEP_OPTIONS = listOf(1, 3, 5, 0)
        val DEFAULT_CATEGORIES = ExportCategory.entries.toSet() - setOf(
            ExportCategory.PHOTOS_VIDEOS,
            ExportCategory.AUDIO_RINGTONES,
            ExportCategory.DOCUMENTS_DOWNLOADS,
            ExportCategory.APPS_AND_APKS
        )
    }
}
