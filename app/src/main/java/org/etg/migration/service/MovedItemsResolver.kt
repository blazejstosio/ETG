package org.etg.migration.service

import android.content.Context
import android.provider.CallLog
import org.etg.migration.R
import org.etg.migration.data.PermissionHelper
import org.etg.migration.data.exporter.SelectionCatalog
import org.etg.migration.model.ExportCategory

data class MovedItem(
    val title: String,
    val subtitle: String = "",
    val bytes: Long = 0L,
    val count: Int = 0,
    val secret: String = ""
)

data class MovedDetail(
    val category: ExportCategory,
    val loading: Boolean = true,
    val summary: List<String> = emptyList(),
    val items: List<MovedItem> = emptyList()
)

object MovedItemsResolver {
    private val CATALOG_CATEGORIES = setOf(
        ExportCategory.CONTACTS,
        ExportCategory.MESSAGES_SMS_MMS,
        ExportCategory.CALENDAR,
        ExportCategory.APPS_AND_APKS,
        ExportCategory.SYSTEM_SETTINGS
    )

    fun resolve(res: Context, run: OperationRun, category: ExportCategory): MovedDetail =
        if (run.isExport) forExport(res, run, category) else forRestore(res, run, category)

    private fun forExport(res: Context, run: OperationRun, category: ExportCategory): MovedDetail {
        val cfg = run.exportConfig
        val excluded = cfg?.excluded(category).orEmpty()
        val summary = buildList {
            if (category == ExportCategory.MESSAGES_SMS_MMS && run.blockedNumbers > 0) {
                add(res.getString(R.string.mv_blocked, run.blockedNumbers))
            }
            if (category == ExportCategory.APPS_AND_APKS && cfg?.includeApks == false) add(res.getString(R.string.mv_apps_list_only))
            if (category == ExportCategory.PHOTOS_VIDEOS && cfg?.includeVideos == false) add(res.getString(R.string.mv_no_videos))
            if (excluded.isNotEmpty()) add(res.getString(R.string.mv_excluded, excluded.size))
        }
        val items = runCatching {
            when (category) {
                in CATALOG_CATEGORIES -> SelectionCatalog.load(
                    res,
                    category,
                    cfg?.includeVideos ?: true,
                    cfg?.extraSafFolders.orEmpty()
                ).filter { it.key !in excluded }.map { item ->
                    MovedItem(
                        title = item.title.ifBlank { if (item.titleRes != 0) res.getString(item.titleRes) else item.key },
                        subtitle = item.subtitle,
                        bytes = if (category == ExportCategory.APPS_AND_APKS && cfg?.includeApks == false) 0L else item.bytes,
                        count = item.count
                    )
                }
                ExportCategory.CALL_LOG -> callLog(res)
                ExportCategory.WIFI_NETWORKS -> cfg?.manualWifiEntries.orEmpty().map {
                    MovedItem(
                        title = it.ssid,
                        subtitle = it.securityType.name + if (it.hidden) " · hidden" else "",
                        secret = it.password
                    )
                }
                else -> files(run, category)
            }
        }.getOrDefault(emptyList())
        return MovedDetail(category, loading = false, summary = summary, items = items)
    }

    private fun forRestore(res: Context, run: OperationRun, category: ExportCategory): MovedDetail {
        val stat = run.restoreStats[category]
        val summary = buildList {
            if (stat != null) {
                add(res.getString(R.string.mv_restore_summary, stat.importedCount, stat.skippedDuplicates, stat.failedCount))
                if (stat.pendingCount > 0) add(res.getString(R.string.mv_restore_pending, stat.pendingCount))
                if (stat.notes.isNotBlank()) add(stat.notes)
            }
        }
        val labels = run.collected[category]
        val pendingLabels = run.pendingItems[category].orEmpty()
        val pendingNote = res.getString(R.string.mv_pending_item)
        val items = when {
            !labels.isNullOrEmpty() -> labels.map { MovedItem(title = it) }
            pendingLabels.isNotEmpty() -> emptyList()
            else -> files(run, category)
        } + pendingLabels.map { MovedItem(title = it, subtitle = pendingNote) }
        return MovedDetail(category, loading = false, summary = summary, items = items)
    }

    private fun files(run: OperationRun, category: ExportCategory): List<MovedItem> {
        val entries = run.entriesByCategory[category].orEmpty().filter { it.path != "manifest.json" }
        if (entries.isNotEmpty()) {
            return entries.map { e ->
                val media = run.mediaByPath[e.path]
                MovedItem(
                    title = media?.fileName ?: e.path.substringAfterLast('/'),
                    subtitle = media?.relativePath?.trim('/') ?: e.path.substringBeforeLast('/', ""),
                    bytes = e.sizeBytes
                )
            }
        }
        return run.mediaByPath.values.filter { it.category == category }.map {
            MovedItem(title = it.fileName, subtitle = it.relativePath.trim('/'), bytes = it.sizeBytes)
        }
    }

    private fun callLog(context: Context): List<MovedItem> {
        if (!PermissionHelper.hasCallLogRead(context)) return emptyList()
        data class Acc(val number: String, var name: String?, var count: Int)
        val byNumber = linkedMapOf<String, Acc>()
        context.contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME),
            null,
            null,
            "${CallLog.Calls.DATE} DESC"
        )?.use { c ->
            while (c.moveToNext()) {
                val number = c.getString(0).orEmpty()
                val acc = byNumber.getOrPut(SelectionCatalog.addressKey(number.ifBlank { "?" })) { Acc(number, null, 0) }
                acc.count++
                if (acc.name.isNullOrBlank()) acc.name = c.getString(1)
            }
        }
        return byNumber.values.map {
            MovedItem(
                title = it.name?.takeIf { n -> n.isNotBlank() } ?: it.number.ifBlank { "?" },
                subtitle = if (!it.name.isNullOrBlank()) it.number else "",
                count = it.count
            )
        }
    }
}
