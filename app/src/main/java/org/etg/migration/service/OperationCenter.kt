package org.etg.migration.service

import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.etg.migration.BuildConfig
import org.etg.migration.model.ArchiveEntryMeta
import org.etg.migration.model.ArchiveManifest
import org.etg.migration.model.CategoryImportStat
import org.etg.migration.model.ExportConfig
import org.etg.migration.model.MediaFileEntry
import org.etg.migration.model.ExportCategory
import org.etg.migration.model.ImportResult
import org.etg.migration.model.IssuePhase
import org.etg.migration.model.IssueReason
import org.etg.migration.model.OperationProgress
import org.etg.migration.model.TransferIssue
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

enum class OperationKind { EXPORT_FILE, EXPORT_USB, AUTO_BACKUP, RESTORE, RESTORE_FINISH }

enum class OperationOutcome { RUNNING, SUCCESS, PARTIAL, FAILED, CANCELLED }

enum class FailureCause { USB_REMOVED, NO_SPACE, NO_PERMISSION, DESTINATION_GONE, UNKNOWN }

data class SpeedSample(val elapsedMs: Long, val bytes: Long)

data class CategoryOutcome(val category: ExportCategory, val count: Int, val failed: Int, val pending: Int = 0)

data class OperationRun(
    val id: Long,
    val kind: OperationKind,
    val destination: String,
    val startedAt: Long,
    val finishedAt: Long = 0L,
    val progress: OperationProgress = OperationProgress(),
    val samples: List<SpeedSample> = emptyList(),
    val outcome: OperationOutcome = OperationOutcome.RUNNING,
    val categories: List<CategoryOutcome> = emptyList(),
    val blockedNumbers: Int = 0,
    val totalBytes: Long = 0L,
    val totalItems: Int = 0,
    val issues: List<TransferIssue> = emptyList(),
    val failureCause: FailureCause? = null,
    val errorMessage: String? = null,
    val log: List<String> = emptyList(),
    val acknowledged: Boolean = false,
    val exportConfig: ExportConfig? = null,
    val entriesByCategory: Map<ExportCategory, List<ArchiveEntryMeta>> = emptyMap(),
    val mediaByPath: Map<String, MediaFileEntry> = emptyMap(),
    val restoreStats: Map<ExportCategory, CategoryImportStat> = emptyMap(),
    val collected: Map<ExportCategory, List<String>> = emptyMap(),
    val pendingItems: Map<ExportCategory, List<String>> = emptyMap()
) {
    val isRunning: Boolean get() = outcome == OperationOutcome.RUNNING
    val isExport: Boolean get() = kind == OperationKind.EXPORT_FILE || kind == OperationKind.EXPORT_USB || kind == OperationKind.AUTO_BACKUP
    val pendingTotal: Int get() = categories.sumOf { it.pending }
    val onlySkipped: Boolean
        get() = outcome == OperationOutcome.PARTIAL &&
            issues.all { it.reason == IssueReason.NEEDS_SHIZUKU || it.reason == IssueReason.NEEDS_WRITE_SETTINGS } &&
            categories.sumOf { it.failed } <= issues.size

    fun durationMs(now: Long = System.currentTimeMillis()): Long =
        ((if (finishedAt > 0L) finishedAt else now) - startedAt).coerceAtLeast(0L)

    fun bytesMoved(): Long = maxOf(totalBytes, progress.processedBytes, samples.lastOrNull()?.bytes ?: 0L)

    fun averageSpeed(): Long {
        val bytes = bytesMoved()
        if (bytes <= 0L) return 0L
        val reachedAt = samples.firstOrNull { it.bytes >= bytes }?.elapsedMs?.takeIf { it > 0L } ?: durationMs()
        val secs = reachedAt / 1000.0
        return if (secs >= 1.0) (bytes / secs).toLong() else 0L
    }

    fun percent(): Int? {
        val p = progress
        return when {
            p.totalBytes > 0L && p.processedBytes > 0L -> ((p.processedBytes * 100) / p.totalBytes).toInt().coerceIn(0, 100)
            p.totalItems > 0 -> ((p.processedItems * 100L) / p.totalItems).toInt().coerceIn(0, 100)
            else -> null
        }
    }
}

object OperationCenter {
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private const val MAX_SAMPLES = 480
    private const val MAX_LOG_LINES = 600
    private const val SAMPLE_EVERY_MS = 1_000L

    private val _run = MutableStateFlow<OperationRun?>(null)
    val run: StateFlow<OperationRun?> = _run.asStateFlow()

    private val _statusVisible = MutableStateFlow(false)
    val statusVisible: StateFlow<Boolean> = _statusVisible.asStateFlow()

    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val COLLECTED_ON_RESTORE = setOf(ExportCategory.CONTACTS, ExportCategory.CALENDAR)
    private const val MAX_COLLECTED = 20_000
    private val collectedStore = ConcurrentHashMap<ExportCategory, MutableList<String>>()

    fun showStatus() {
        if (_run.value != null) _statusVisible.value = true
    }

    fun hideStatus() {
        _statusVisible.value = false
        _run.update { r -> if (r != null && !r.isRunning) r.copy(acknowledged = true) else r }
    }

    fun start(
        kind: OperationKind,
        destination: String,
        header: List<String>,
        exportConfig: ExportConfig? = null,
        restoreManifest: ArchiveManifest? = null,
        restoreCategories: Set<ExportCategory> = emptySet()
    ): OperationRun {
        val now = System.currentTimeMillis()
        collectedStore.clear()
        val lines = buildList {
            add(stamp(now, "ETG ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"))
            add(stamp(now, "Device: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})"))
            add(stamp(now, "Operation: $kind → $destination"))
            header.forEach { add(stamp(now, it)) }
        }
        val restoreEntries = restoreManifest?.entries.orEmpty().filter { it.category in restoreCategories }
        val restoreMedia = restoreManifest?.mediaIndex.orEmpty().filter { it.category in restoreCategories }
        val run = OperationRun(
            id = now,
            kind = kind,
            destination = destination,
            startedAt = now,
            log = lines,
            exportConfig = exportConfig,
            entriesByCategory = restoreEntries.groupBy { it.category },
            mediaByPath = restoreMedia.associateBy { it.archivePath }
        )
        _run.value = run
        return run
    }

    fun log(message: String) {
        val now = System.currentTimeMillis()
        _run.update { r -> r?.copy(log = (r.log + stamp(now, message)).takeLast(MAX_LOG_LINES)) }
    }

    fun progress(p: OperationProgress) {
        val now = System.currentTimeMillis()
        _run.update { r ->
            if (r == null || !r.isRunning) return@update r
            val elapsed = now - r.startedAt
            val last = r.samples.lastOrNull()
            val samples = if (last == null || elapsed - last.elapsedMs >= SAMPLE_EVERY_MS) {
                compact(r.samples + SpeedSample(elapsed, maxOf(p.processedBytes, last?.bytes ?: 0L)))
            } else r.samples
            val cat = p.currentCategory
            if (r.kind == OperationKind.RESTORE && cat in COLLECTED_ON_RESTORE && cat != null && p.currentItemLabel.isNotBlank()) {
                val list = collectedStore.getOrPut(cat) { java.util.Collections.synchronizedList(ArrayList()) }
                synchronized(list) {
                    if (list.size < MAX_COLLECTED && list.lastOrNull() != p.currentItemLabel) list += p.currentItemLabel
                }
            }
            val categoryChanged = p.currentCategory != null && p.currentCategory != r.progress.currentCategory
            val log = if (categoryChanged) {
                (r.log + stamp(now, "▶ ${p.currentCategory}")).takeLast(MAX_LOG_LINES)
            } else r.log
            r.copy(progress = p, samples = samples, log = log)
        }
    }

    fun completeExport(manifest: ArchiveManifest) {
        val now = System.currentTimeMillis()
        _run.update { r ->
            if (r == null || !r.isRunning) return@update r
            val issues = manifest.exportIssues.toMutableList()
            val reportedPaths = issues.map { it.archivePath }.toSet()
            manifest.failedEntries.filter { it !in reportedPaths }.forEach { path ->
                issues += TransferIssue(
                    phase = IssuePhase.EXPORT,
                    category = manifest.entries.firstOrNull { it.path == path }?.category,
                    itemName = path.substringAfterLast('/'),
                    detail = path,
                    reason = IssueReason.WRITE_FAILED,
                    archivePath = path,
                    retryable = false
                )
            }
            val failedByCat = issues.groupingBy { it.category }.eachCount()
            val cats = manifest.categories.map { cat ->
                CategoryOutcome(cat, manifest.summaryCounts[cat.name] ?: 0, failedByCat[cat] ?: 0)
            }
            val totalBytes = manifest.entries.sumOf { it.sizeBytes }
            val lines = buildList {
                cats.forEach { add(stamp(now, "✓ ${it.category}: ${it.count}" + if (it.failed > 0) " (failed ${it.failed})" else "")) }
                manifest.summaryCounts["BLOCKED_NUMBERS"]?.let { add(stamp(now, "✓ BLOCKED_NUMBERS: $it")) }
                issues.forEach { add(stamp(now, "⚠ ${it.category ?: "-"} | ${it.itemName} | ${it.reason} ${it.reasonDetail}".trim())) }
                add(stamp(now, "Finished: ${manifest.entries.size} entries, $totalBytes bytes, ${issues.size} issue(s)"))
            }
            r.copy(
                finishedAt = now,
                outcome = if (issues.isEmpty()) OperationOutcome.SUCCESS else OperationOutcome.PARTIAL,
                categories = cats,
                blockedNumbers = manifest.summaryCounts["BLOCKED_NUMBERS"] ?: 0,
                totalBytes = totalBytes,
                totalItems = cats.sumOf { it.count },
                issues = issues,
                samples = compact(r.samples + SpeedSample(now - r.startedAt, maxOf(totalBytes, r.progress.processedBytes))),
                log = (r.log + lines).takeLast(MAX_LOG_LINES),
                acknowledged = false,
                entriesByCategory = manifest.entries.groupBy { it.category },
                mediaByPath = manifest.mediaIndex.associateBy { it.archivePath }
            )
        }
    }

    fun completeRestore(
        result: ImportResult,
        pendingItems: Map<ExportCategory, List<String>> = emptyMap(),
        collectedExtra: Map<ExportCategory, List<String>> = emptyMap()
    ) {
        val now = System.currentTimeMillis()
        _run.update { r ->
            if (r == null || !r.isRunning) return@update r
            val cats = result.categoryStats
                .groupBy { it.category }
                .map { (cat, list) ->
                    CategoryOutcome(cat, list.sumOf { it.importedCount }, list.sumOf { it.failedCount }, list.sumOf { it.pendingCount })
                }
            val issues = result.issues
            val partial = issues.isNotEmpty() || cats.any { it.failed > 0 || it.pending > 0 }
            val lines = buildList {
                result.categoryStats.forEach {
                    add(stamp(now, "✓ ${it.category}: ${it.importedCount} imported, ${it.skippedDuplicates} duplicates, ${it.failedCount} failed, ${it.pendingCount} pending ${it.notes}".trim()))
                }
                issues.forEach { add(stamp(now, "⚠ ${it.category ?: "-"} | ${it.itemName} | ${it.reason} ${it.reasonDetail}".trim())) }
                add(stamp(now, "Finished restore, ${issues.size} issue(s)"))
            }
            r.copy(
                finishedAt = now,
                outcome = if (partial) OperationOutcome.PARTIAL else OperationOutcome.SUCCESS,
                categories = cats,
                totalBytes = r.bytesMoved(),
                totalItems = cats.sumOf { it.count },
                issues = issues,
                samples = compact(r.samples + SpeedSample(now - r.startedAt, r.bytesMoved())),
                log = (r.log + lines).takeLast(MAX_LOG_LINES),
                acknowledged = false,
                restoreStats = result.categoryStats.groupBy { it.category }.mapValues { (cat, list) ->
                    CategoryImportStat(
                        category = cat,
                        importedCount = list.sumOf { it.importedCount },
                        skippedDuplicates = list.sumOf { it.skippedDuplicates },
                        failedCount = list.sumOf { it.failedCount },
                        notes = list.mapNotNull { it.notes.takeIf { n -> n.isNotBlank() } }.joinToString(" · "),
                        pendingCount = list.sumOf { it.pendingCount }
                    )
                },
                collected = collectedStore.mapValues { (_, v) -> synchronized(v) { v.toList() } } + collectedExtra,
                pendingItems = pendingItems
            )
        }
    }

    fun replaceIssues(remaining: List<TransferIssue>) {
        val now = System.currentTimeMillis()
        _run.update { r ->
            if (r == null || r.isRunning || r.outcome == OperationOutcome.FAILED || r.outcome == OperationOutcome.CANCELLED) return@update r
            val ids = remaining.map { it.id }.toSet()
            val fixed = r.issues.count { it.id !in ids }
            val stillFailing = remaining.groupingBy { it.category }.eachCount()
            r.copy(
                issues = remaining,
                categories = r.categories.map { it.copy(failed = minOf(it.failed, stillFailing[it.category] ?: 0)) },
                outcome = if (remaining.isEmpty() && r.categories.none { (stillFailing[it.category] ?: 0) > 0 }) {
                    OperationOutcome.SUCCESS
                } else OperationOutcome.PARTIAL,
                log = if (fixed > 0) (r.log + stamp(now, "Retry fixed $fixed item(s)")).takeLast(MAX_LOG_LINES) else r.log
            )
        }
    }

    fun fail(t: Throwable, cause: FailureCause) {
        val now = System.currentTimeMillis()
        val trace = t.stackTraceToString().lines().take(40).map { "    $it" }
        _run.update { r ->
            if (r == null || !r.isRunning) return@update r
            r.copy(
                finishedAt = now,
                outcome = OperationOutcome.FAILED,
                failureCause = cause,
                errorMessage = t.message ?: t.javaClass.simpleName,
                log = (r.log + stamp(now, "✖ $cause: ${t.javaClass.name}: ${t.message}") + trace).takeLast(MAX_LOG_LINES),
                acknowledged = false
            )
        }
    }

    fun cancelled() {
        val now = System.currentTimeMillis()
        _run.update { r ->
            if (r == null || !r.isRunning) return@update r
            r.copy(
                finishedAt = now,
                outcome = OperationOutcome.CANCELLED,
                log = (r.log + stamp(now, "Cancelled by user")).takeLast(MAX_LOG_LINES)
            )
        }
    }

    fun clear() {
        _statusVisible.value = false
        _run.value = null
    }

    fun logText(run: OperationRun): String = run.log.joinToString("\n")

    private fun stamp(ms: Long, msg: String): String = synchronized(timeFmt) { timeFmt.format(Date(ms)) } + "  " + msg

    private fun compact(samples: List<SpeedSample>): List<SpeedSample> {
        if (samples.size <= MAX_SAMPLES) return samples
        val out = ArrayList<SpeedSample>(samples.size / 2 + 2)
        out += samples.first()
        var i = 1
        while (i < samples.size - 1) {
            out += samples[i + 1].takeIf { i + 1 < samples.size } ?: samples[i]
            i += 2
        }
        if (out.last() != samples.last()) out += samples.last()
        return out
    }
}
