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
import org.etg.migration.ui.screens.uiMeta
import org.etg.migration.ui.theme.EtgLanguagePreference
import org.etg.migration.ui.theme.FormatUtils
import org.etg.migration.ui.theme.createLocalizedContext

object EtgNotifications {
    const val CHANNEL_PROGRESS = TransferForegroundService.CHANNEL_ID
    const val CHANNEL_RESULT = "etg_result_channel"
    const val RESULT_ID = 47822
    const val ACTION_OPEN_STATUS = "org.etg.migration.action.OPEN_STATUS"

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

    fun postResult(context: Context, run: OperationRun) {
        if (run.isRunning || run.outcome == OperationOutcome.CANCELLED) return
        ensureChannels(context)
        val res = localized(context)
        val kind = kindLabel(res, run.kind)
        val duration = FormatUtils.formatEta(run.durationMs() / 1000L)
        val (title, text, icon) = when (run.outcome) {
            OperationOutcome.SUCCESS -> Triple(
                res.getString(R.string.nt_done_title, kind),
                res.getString(R.string.nt_done_text, run.totalItems, FormatUtils.formatBytes(run.totalBytes), duration),
                android.R.drawable.stat_sys_upload_done
            )
            OperationOutcome.PARTIAL -> Triple(
                res.getString(R.string.nt_partial_title, kind),
                res.getString(R.string.nt_partial_text, run.issues.size.coerceAtLeast(run.categories.sumOf { it.failed }) + run.pendingTotal),
                android.R.drawable.stat_sys_warning
            )
            else -> Triple(
                res.getString(R.string.nt_failed_title, kind),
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
