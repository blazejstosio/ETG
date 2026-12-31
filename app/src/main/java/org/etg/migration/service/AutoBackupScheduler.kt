package org.etg.migration.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.etg.migration.data.backup.AutoBackupFolder
import org.etg.migration.data.backup.AutoBackupStore
import org.etg.migration.model.AutoBackupConfig
import org.etg.migration.model.AutoBackupMode
import java.time.Instant
import java.time.ZoneId

object AutoBackupScheduler {
    const val ACTION_FIRE = "org.etg.migration.action.AUTO_BACKUP_FIRE"
    const val ACTION_SNOOZE = "org.etg.migration.action.AUTO_BACKUP_SNOOZE"
    private const val REQUEST_FIRE = 20

    fun nextAt(baseMs: Long, intervalDays: Int, hour: Int, minute: Int, nowMs: Long, zone: ZoneId): Long {
        val now = Instant.ofEpochMilli(nowMs).atZone(zone)
        val today = now.toLocalDate().atTime(hour, minute).atZone(zone)
        val planned = if (baseMs > 0L) {
            Instant.ofEpochMilli(baseMs).atZone(zone).toLocalDate().plusDays(intervalDays.toLong()).atTime(hour, minute).atZone(zone)
        } else today
        val next = when {
            planned.isAfter(now) -> planned
            today.isAfter(now) -> today
            else -> now.toLocalDate().plusDays(1).atTime(hour, minute).atZone(zone)
        }
        return next.toInstant().toEpochMilli()
    }

    fun update(context: Context, change: (AutoBackupConfig) -> AutoBackupConfig) {
        val before = AutoBackupStore.load(context)
        val after = AutoBackupStore.update(context, change)
        val timingChanged = before.enabled != after.enabled || before.intervalDays != after.intervalDays ||
            before.hour != after.hour || before.minute != after.minute
        if (timingChanged) plan(context, after.lastBackupAtMs, after.intervalDays)
        if (!after.enabled) EtgNotifications.cancelReminder(context)
        if (!after.ntfy) NtfyJobService.cancel(context)
    }

    fun onFire(context: Context) {
        val config = AutoBackupStore.load(context)
        if (!config.enabled) return
        plan(context, System.currentTimeMillis(), config.intervalDays)
        val problem = AutoBackupFolder.problem(context, config)
        if (config.mode == AutoBackupMode.AUTOMATIC && problem == null && AutoBackupRunner.requestStart(context)) return
        EtgNotifications.postReminder(context, config, problem)
        NtfyJobService.sendReminder(context, problem)
    }

    fun onSnooze(context: Context) {
        EtgNotifications.cancelReminder(context)
        plan(context, System.currentTimeMillis(), 1)
    }

    fun onBackupDone(context: Context) {
        val now = System.currentTimeMillis()
        val config = AutoBackupStore.update(context) { it.copy(lastBackupAtMs = now) }
        plan(context, now, config.intervalDays)
    }

    fun arm(context: Context) {
        val config = AutoBackupStore.load(context)
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        val fire = PendingIntent.getBroadcast(
            context,
            REQUEST_FIRE,
            Intent(context, AutoBackupReceiver::class.java).setAction(ACTION_FIRE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        if (config.enabled && config.nextAtMs > 0L) {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, config.nextAtMs, fire)
        } else {
            alarms.cancel(fire)
        }
    }

    private fun plan(context: Context, baseMs: Long, intervalDays: Int) {
        AutoBackupStore.update(context) {
            it.copy(
                nextAtMs = if (it.enabled) {
                    nextAt(baseMs, intervalDays, it.hour, it.minute, System.currentTimeMillis(), ZoneId.systemDefault())
                } else 0L
            )
        }
        arm(context)
    }
}

class AutoBackupReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            AutoBackupScheduler.ACTION_FIRE -> AutoBackupScheduler.onFire(context)
            AutoBackupScheduler.ACTION_SNOOZE -> AutoBackupScheduler.onSnooze(context)
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> AutoBackupScheduler.arm(context)
        }
    }
}
