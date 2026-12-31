package org.etg.migration.data.exporter

import android.content.Context
import org.etg.migration.model.ExportCategory

object ExportEstimator {
    fun bytes(context: Context, category: ExportCategory, includeVideos: Boolean, includeApks: Boolean): Long = runCatching {
        when (category) {
            ExportCategory.CONTACTS -> ContactsExporter.scan(context)
            ExportCategory.MESSAGES_SMS_MMS -> MessagesAndCallsExporter.scanSmsMms(context)
            ExportCategory.CALL_LOG -> MessagesAndCallsExporter.scanCallLog(context)
            ExportCategory.CHAT_BACKUPS -> MediaAndFilesExporter.inspectChatApps(context, emptyList()).first
            ExportCategory.CALENDAR -> CalendarExporter.scan(context)
            ExportCategory.PHOTOS_VIDEOS -> MediaAndFilesExporter.scanPhotosVideos(context, includeVideos)
            ExportCategory.AUDIO_RINGTONES -> MediaAndFilesExporter.scanAudio(context)
            ExportCategory.DOCUMENTS_DOWNLOADS -> MediaAndFilesExporter.scanDocumentsDownloads(context, emptyList())
            ExportCategory.VAULT_KEYS_2FA -> MediaAndFilesExporter.scanVaultKeys(context, emptyList())
            ExportCategory.WIFI_NETWORKS -> WifiExporter.scan(context, emptyList())
            ExportCategory.APPS_AND_APKS -> AppsExporter.scan(context, includeApks).first
            ExportCategory.SYSTEM_SETTINGS -> SettingsExporter.scan(context)
        }.estimatedBytes
    }.getOrDefault(0L)
}
