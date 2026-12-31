package org.etg.migration.service

import android.content.Context
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.etg.migration.data.archive.ArchiveSink
import org.etg.migration.data.archive.ExportOrchestrator
import org.etg.migration.data.archive.UsbFolderArchiveSink
import org.etg.migration.data.archive.ZipArchiveSink
import org.etg.migration.data.backup.AutoBackupFiles
import org.etg.migration.data.backup.AutoBackupFolder
import org.etg.migration.data.backup.AutoBackupStore
import org.etg.migration.data.exporter.ExportEstimator
import org.etg.migration.data.exporter.WifiExporter
import org.etg.migration.data.shizuku.PrivilegedAccess
import org.etg.migration.data.shizuku.ShizukuBridge
import org.etg.migration.data.storage.StorageInspector
import org.etg.migration.model.ArchiveManifest
import org.etg.migration.model.AutoBackupConfig
import org.etg.migration.model.ExportCategory
import org.etg.migration.model.ExportConfig
import org.etg.migration.model.OperationProgress
import org.etg.migration.model.TransferMode
import org.etg.migration.model.WifiNetworkEntry
import java.io.IOException
import java.time.LocalDateTime
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

object AutoBackupRunner {
    private val running = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)

    @Volatile
    private var lastNotifyAt = 0L

    val active: Boolean get() = running.get()

    fun requestStart(context: Context, showStatus: Boolean = false): Boolean = runCatching {
        ContextCompat.startForegroundService(context, TransferForegroundService.autoBackupIntent(context, showStatus))
    }.isSuccess

    fun cancel() {
        cancelled.set(true)
    }

    fun start(context: Context, showStatus: Boolean): Boolean {
        if (OperationCenter.run.value?.isRunning == true || TransferForegroundService.busy) return false
        if (!running.compareAndSet(false, true)) return false
        cancelled.set(false)
        val app = context.applicationContext
        OperationCenter.scope.launch {
            try {
                execute(app, showStatus)
            } finally {
                running.set(false)
                TransferForegroundService.stop(app)
            }
        }
        return true
    }

    private suspend fun execute(context: Context, showStatus: Boolean) {
        val config = AutoBackupStore.load(context)
        val problem = withContext(Dispatchers.IO) { AutoBackupFolder.problem(context, config) }
        if (problem != null) {
            EtgNotifications.postReminder(context, config, problem)
            return
        }
        EtgNotifications.cancelReminder(context)
        EtgNotifications.cancelResult(context)
        val export = withContext(Dispatchers.IO) { exportConfig(context, config) }
        OperationCenter.start(OperationKind.AUTO_BACKUP, config.folderLabel, header(context, config), exportConfig = export)
        CrashReporter.markOperationStarted(context)
        lastNotifyAt = 0L
        if (showStatus) OperationCenter.showStatus()
        try {
            val manifest = withContext(Dispatchers.IO) { write(context, config, export) }
            OperationCenter.completeExport(manifest)
            if (OperationCenter.run.value?.outcome == OperationOutcome.SUCCESS) {
                withContext(Dispatchers.IO) { runCatching { removeExpired(context, config) } }
            }
            AutoBackupScheduler.onBackupDone(context)
        } catch (t: Throwable) {
            if (cancelled.get() || t is CancellationException) {
                OperationCenter.cancelled()
            } else {
                OperationCenter.fail(t, classifyFailure(context, t, config.onUsb))
            }
        } finally {
            CrashReporter.markOperationFinished(context, OperationCenter.run.value)
            OperationCenter.run.value?.let {
                EtgNotifications.postResult(context, it)
                NtfyJobService.sendResult(context, it)
            }
        }
    }

    private suspend fun exportConfig(context: Context, config: AutoBackupConfig): ExportConfig = ExportConfig(
        selectedCategories = config.categories,
        includeVideos = config.includeVideos,
        includeApks = config.includeApks,
        encryptArchive = config.encrypt,
        encryptionPassword = if (config.encrypt) AutoBackupStore.password(context).orEmpty() else "",
        destinationMode = if (config.onUsb) TransferMode.USB_DRIVE else TransferMode.LOCAL_FILE,
        manualWifiEntries = if (ExportCategory.WIFI_NETWORKS in config.categories) savedWifi(context) else emptyList()
    )

    private suspend fun savedWifi(context: Context): List<WifiNetworkEntry> {
        var attempts = 0
        while (ShizukuBridge.status(context) == ShizukuBridge.Status.NOT_RUNNING && attempts++ < 6) delay(500)
        return runCatching {
            when (PrivilegedAccess.via(context)) {
                PrivilegedAccess.Via.SHIZUKU -> ShizukuBridge.readSavedWifiNetworks()
                PrivilegedAccess.Via.ROOT -> WifiExporter.tryReadRootWifiXml()
                PrivilegedAccess.Via.NONE -> emptyList()
            }
        }.getOrDefault(emptyList())
    }

    private fun header(context: Context, config: AutoBackupConfig): List<String> = listOf(
        "Categories: " + config.categories.joinToString(", "),
        "Encrypted: ${config.encrypt}, videos: ${config.includeVideos}, APKs: ${config.includeApks}, " +
            "every ${config.intervalDays} day(s), mode: ${config.mode}, keep: ${config.keepCopies}",
        "Privileged: ${PrivilegedAccess.via(context)}"
    )

    private fun write(context: Context, config: AutoBackupConfig, export: ExportConfig): ArchiveManifest {
        val root = AutoBackupFolder.open(context, config) ?: throw IOException("Cannot open the backup folder")
        val tag = AutoBackupStore.deviceTag(context)
        val stem = AutoBackupFiles.stem(tag, LocalDateTime.now())
        val tempName = AutoBackupFiles.tempPrefix(tag) + System.currentTimeMillis()
        root.listFiles().filter { it.name.orEmpty().startsWith(AutoBackupFiles.tempPrefix(tag)) }.forEach { it.delete() }

        val estimate = config.categories.sumOf {
            ExportEstimator.bytes(context, it, config.includeVideos, config.includeApks)
        }
        val asFolder = config.onUsb && StorageInspector.isFat32SingleFileRisk(estimate)
        val finalName = when {
            asFolder -> stem
            config.encrypt -> "$stem.etg"
            else -> "$stem.etg.zip"
        }
        val target = (if (asFolder) root.createDirectory(tempName) else root.createFile("application/octet-stream", tempName))
            ?: throw IOException("Cannot create $tempName")
        try {
            val manifest = openSink(context, target, asFolder, export).use { sink ->
                ExportOrchestrator.runExport(
                    context = context,
                    config = export,
                    sink = sink,
                    estimatedTotalBytes = estimate,
                    isCancelled = { cancelled.get() },
                    onProgress = { onProgress(context, it) }
                )
            }
            if (!target.renameTo(finalName)) throw IOException("Cannot rename the backup to $finalName")
            OperationCenter.log("Saved as $finalName")
            return manifest
        } catch (t: Throwable) {
            runCatching { target.delete() }
            throw t
        }
    }

    private fun openSink(context: Context, target: DocumentFile, asFolder: Boolean, export: ExportConfig): ArchiveSink {
        val password = export.encryptionPassword.ifBlank { null }
        if (asFolder) return UsbFolderArchiveSink(context, target, password, { cancelled.get() })
        val out = context.contentResolver.openOutputStream(target.uri) ?: throw IOException("Cannot open the backup file")
        return ZipArchiveSink(out, password, { cancelled.get() })
    }

    private fun removeExpired(context: Context, config: AutoBackupConfig) {
        val files = AutoBackupFolder.open(context, config)?.listFiles().orEmpty()
        val expired = AutoBackupFiles.expired(files.mapNotNull { it.name }, AutoBackupStore.deviceTag(context), config.keepCopies)
        files.filter { it.name in expired }.forEach { file ->
            val name = file.name
            if (file.delete()) OperationCenter.log("Removed old copy $name")
        }
    }

    private fun onProgress(context: Context, progress: OperationProgress) {
        OperationCenter.progress(progress)
        val now = SystemClock.elapsedRealtime()
        if (now - lastNotifyAt < 800L) return
        lastNotifyAt = now
        OperationCenter.run.value?.takeIf { it.isRunning }?.let { EtgNotifications.updateProgress(context, it) }
    }
}
