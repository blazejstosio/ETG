package org.etg.migration.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.etg.migration.MainActivity
import org.etg.migration.R
import org.etg.migration.data.PermissionHelper
import org.etg.migration.data.adb.AdbPhase
import org.etg.migration.data.adb.AdbProblem
import org.etg.migration.model.AutoBackupConfig
import org.etg.migration.model.AutoBackupProblem
import org.etg.migration.ui.components.messageRes
import org.etg.migration.ui.screens.messageRes
import org.etg.migration.ui.screens.uiMeta
import org.etg.migration.ui.theme.EtgLanguagePreference
import org.etg.migration.ui.theme.FormatUtils
import org.etg.migration.ui.theme.createLocalizedContext

object EtgNotifications {
    const val CHANNEL_PROGRESS = TransferForegroundService.CHANNEL_ID
    const val CHANNEL_RESULT = "etg_result_channel"
    const val RESULT_ID = 47822
    const val ACTION_OPEN_STATUS = "org.etg.migration.action.OPEN_STATUS"
    const val ACTION_OPEN_AUTO_BACKUP = "org.etg.migration.action.OPEN_AUTO_BACKUP"
    private const val CHANNEL_REMINDER = "etg_backup_reminder_channel"
    private const val REMINDER_ID = 47823
    private const val CHANNEL_ADB = "etg_adb_pairing_channel"
    const val ADB_PAIRING_ID = 47824
    private const val ADB_RESULT_ID = 47825

    fun localized(context: Context): Context {
        val raw = context.getSharedPreferences("etg_prefs", Context.MODE_PRIVATE)
            .getString("lang_pref", EtgLanguagePreference.SYSTEM.name)
        val pref = runCatching { EtgLanguagePreference.valueOf(raw!!) }.getOrDefault(EtgLanguagePreference.SYSTEM)
        return createLocalizedContext(context, pref)
    }

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val res = localized(context)
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_PROGRESS, res.getString(R.string.notif_channel_name), NotificationManager.IMPORTANCE_LOW).apply {
                description = res.getString(R.string.notif_channel_desc)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_RESULT, res.getString(R.string.nt_channel_result), NotificationManager.IMPORTANCE_DEFAULT)
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_REMINDER, res.getString(R.string.nt_channel_reminder), NotificationManager.IMPORTANCE_DEFAULT)
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ADB, res.getString(R.string.adb_nt_channel), NotificationManager.IMPORTANCE_HIGH)
        )
    }

    fun openStatusIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        1,
        Intent(context, MainActivity::class.java)
            .setAction(ACTION_OPEN_STATUS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    fun openAppIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        0,
        Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    fun kindLabel(res: Context, kind: OperationKind): String = res.getString(
        when (kind) {
            OperationKind.EXPORT_FILE -> R.string.st_kind_export_file
            OperationKind.EXPORT_USB -> R.string.st_kind_export_usb
            OperationKind.AUTO_BACKUP -> R.string.st_kind_auto_backup
            OperationKind.RESTORE -> R.string.st_kind_restore
            OperationKind.RESTORE_FINISH -> R.string.st_kind_restore_finish
        }
    )

    fun generic(context: Context, title: String, text: String, progressPercent: Int, openStatus: Boolean): Notification {
        ensureChannels(context)
        val builder = NotificationCompat.Builder(context, CHANNEL_PROGRESS)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(if (openStatus) openStatusIntent(context) else openAppIntent(context))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
        if (progressPercent in 0..100) builder.setProgress(100, progressPercent, false) else builder.setProgress(0, 0, true)
        return builder.build()
    }

    fun progress(context: Context, run: OperationRun): Notification {
        ensureChannels(context)
        val res = localized(context)
        val p = run.progress
        val percent = run.percent()
        val kind = kindLabel(res, run.kind)
        val title = if (percent != null) "$kind · $percent%" else kind
        val category = p.currentCategory?.let { res.getString(it.uiMeta().titleRes) }
        val amount = when {
            p.totalBytes > 0L -> "${FormatUtils.formatBytes(p.processedBytes)} / ${FormatUtils.formatBytes(p.totalBytes)}"
            p.totalItems > 0 -> "${p.processedItems} / ${p.totalItems}"
            else -> ""
        }
        val text = listOfNotNull(category, amount.ifBlank { null }).joinToString(" · ").ifBlank { res.getString(R.string.nt_preparing) }
        val speed = buildList {
            if (p.speedBytesPerSec > 0L) add(FormatUtils.formatSpeed(p.speedBytesPerSec))
            if (p.etaSeconds >= 0L) add(res.getString(R.string.nt_eta, FormatUtils.formatEta(p.etaSeconds)))
        }.joinToString(" · ")
        val builder = NotificationCompat.Builder(context, CHANNEL_PROGRESS)
            .setSmallIcon(if (run.isExport) android.R.drawable.stat_sys_upload else android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setSubText(speed.ifBlank { null })
            .setStyle(NotificationCompat.BigTextStyle().bigText(listOf(text, speed, p.currentItemLabel).filter { it.isNotBlank() }.joinToString("\n")))
            .setContentIntent(openStatusIntent(context))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
        if (percent != null) builder.setProgress(100, percent, false) else builder.setProgress(0, 0, true)
        return builder.build()
    }

    fun updateProgress(context: Context, run: OperationRun) {
        notifySafely(context, TransferForegroundService.NOTIFICATION_ID, progress(context, run))
    }

    fun resultTitle(res: Context, run: OperationRun): String = res.getString(
        when (run.outcome) {
            OperationOutcome.SUCCESS -> R.string.nt_done_title
            OperationOutcome.PARTIAL -> if (run.onlySkipped) R.string.nt_skipped_title else R.string.nt_partial_title
            else -> R.string.nt_failed_title
        },
        kindLabel(res, run.kind)
    )

    fun postResult(context: Context, run: OperationRun) {
        if (run.isRunning || run.outcome == OperationOutcome.CANCELLED) return
        ensureChannels(context)
        val res = localized(context)
        val title = resultTitle(res, run)
        val duration = FormatUtils.formatEta(run.durationMs() / 1000L)
        val (text, icon) = when (run.outcome) {
            OperationOutcome.SUCCESS -> Pair(
                res.getString(R.string.nt_done_text, run.totalItems, FormatUtils.formatBytes(run.totalBytes), duration),
                android.R.drawable.stat_sys_upload_done
            )
            OperationOutcome.PARTIAL -> Pair(
                res.getString(if (run.onlySkipped) R.string.nt_skipped_text else R.string.nt_partial_text, run.issues.size.coerceAtLeast(run.categories.sumOf { it.failed }) + run.pendingTotal),
                android.R.drawable.stat_sys_warning
            )
            else -> Pair(
                failureTitle(res, run.failureCause) + " – " + res.getString(R.string.nt_tap_details),
                android.R.drawable.stat_notify_error
            )
        }
        val n = NotificationCompat.Builder(context, CHANNEL_RESULT)
            .setSmallIcon(icon)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openStatusIntent(context))
            .setAutoCancel(true)
            .setCategory(if (run.outcome == OperationOutcome.FAILED) NotificationCompat.CATEGORY_ERROR else NotificationCompat.CATEGORY_STATUS)
            .build()
        notifySafely(context, RESULT_ID, n)
    }

    fun postReminder(context: Context, config: AutoBackupConfig, problem: AutoBackupProblem?) {
        ensureChannels(context)
        val res = localized(context)
        val last = if (config.lastBackupAtMs > 0L) {
            res.getString(R.string.ab_last_backup, FormatUtils.formatMoment(config.lastBackupAtMs, res.resources.configuration.locales[0]))
        } else res.getString(R.string.ab_never)
        val text = if (problem == null) {
            res.getString(R.string.ab_saves_to, config.folderLabel) + "\n" + last
        } else res.getString(problem.messageRes(), config.folderLabel)
        val open = PendingIntent.getActivity(
            context,
            2,
            Intent(context, MainActivity::class.java)
                .setAction(ACTION_OPEN_AUTO_BACKUP)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(context, CHANNEL_REMINDER)
            .setSmallIcon(R.drawable.ic_schedule)
            .setContentTitle(res.getString(R.string.ab_reminder_title))
            .setContentText(text.substringBefore('\n'))
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
        if (problem == null || problem == AutoBackupProblem.USB_MISSING || problem == AutoBackupProblem.BUSY) {
            val backup = PendingIntent.getForegroundService(
                context,
                3,
                TransferForegroundService.autoBackupIntent(context, false),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(0, res.getString(R.string.ab_backup_now), backup)
        }
        if (config.enabled) {
            val snooze = PendingIntent.getBroadcast(
                context,
                4,
                Intent(context, AutoBackupReceiver::class.java).setAction(AutoBackupScheduler.ACTION_SNOOZE),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(0, res.getString(R.string.ab_snooze), snooze)
        }
        notifySafely(context, REMINDER_ID, builder.build())
    }

    fun adbPairing(context: Context, phase: AdbPhase, problem: AdbProblem?): Notification {
        ensureChannels(context)
        val res = localized(context)
        val (title, hint) = when (phase) {
            AdbPhase.WAITING_CODE -> R.string.adb_nt_code_title to R.string.adb_nt_code_text
            AdbPhase.PAIRING, AdbPhase.CONNECTING -> R.string.adb_connecting to null
            else -> R.string.adb_nt_search_title to R.string.adb_nt_search_text
        }
        val text = listOfNotNull(problem?.messageRes(), hint).joinToString("\n") { res.getString(it) }
        val builder = NotificationCompat.Builder(context, CHANNEL_ADB)
            .setSmallIcon(R.drawable.ic_key)
            .setContentTitle(res.getString(title))
            .setContentText(text.substringBefore('\n'))
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(phase != AdbPhase.WAITING_CODE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (phase == AdbPhase.WAITING_CODE) {
            builder.addAction(
                NotificationCompat.Action.Builder(0, res.getString(R.string.adb_nt_code_action), AdbPairingService.codeIntent(context))
                    .addRemoteInput(AdbPairingService.codeInput(res.getString(R.string.adb_nt_code_label)))
                    .build()
            )
        }
        if (phase == AdbPhase.PAIRING) builder.setProgress(0, 0, true)
        else builder.addAction(0, res.getString(R.string.action_cancel), AdbPairingService.stopIntent(context))
        return builder.build()
    }

    fun postAdbResult(context: Context, problem: AdbProblem?) {
        ensureChannels(context)
        val res = localized(context)
        val n = NotificationCompat.Builder(context, CHANNEL_ADB)
            .setSmallIcon(R.drawable.ic_key)
            .setContentTitle(res.getString(if (problem == null) R.string.adb_nt_done_title else R.string.adb_status_off))
            .setContentText(res.getString(problem?.messageRes() ?: R.string.adb_nt_done_text))
            .setContentIntent(openAppIntent(context))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        notifySafely(context, ADB_RESULT_ID, n)
    }

    fun cancelReminder(context: Context) {
        runCatching { NotificationManagerCompat.from(context).cancel(REMINDER_ID) }
    }

    fun cancelResult(context: Context) {
        runCatching { NotificationManagerCompat.from(context).cancel(RESULT_ID) }
    }

    fun failureTitle(res: Context, cause: FailureCause?): String = res.getString(
        when (cause) {
            FailureCause.USB_REMOVED -> R.string.fail_usb_t
            FailureCause.NO_SPACE -> R.string.fail_space_t
            FailureCause.NO_PERMISSION -> R.string.fail_perm_t
            FailureCause.DESTINATION_GONE -> R.string.fail_dest_t
            else -> R.string.fail_unknown_t
        }
    )

    private fun notifySafely(context: Context, id: Int, notification: Notification) {
        if (!PermissionHelper.hasNotifications(context)) return
        try {
            NotificationManagerCompat.from(context).notify(id, notification)
        } catch (_: SecurityException) {
        }
    }
}
