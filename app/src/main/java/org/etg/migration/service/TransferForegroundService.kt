package org.etg.migration.service

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import org.etg.migration.R
import org.etg.migration.data.backup.AutoBackupStore
import org.etg.migration.model.AutoBackupProblem

class TransferForegroundService : Service() {
    companion object {
        const val CHANNEL_ID = "etg_transfer_channel"
        const val NOTIFICATION_ID = 47821
        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_TEXT = "extra_text"
        private const val EXTRA_PROGRESS = "extra_progress"
        private const val EXTRA_FOR_RUN = "extra_for_run"
        private const val ACTION_AUTO_BACKUP = "org.etg.migration.action.RUN_AUTO_BACKUP"
        private const val EXTRA_SHOW_STATUS = "extra_show_status"

        @Volatile
        var busy = false
            private set

        fun autoBackupIntent(context: Context, showStatus: Boolean): Intent =
            Intent(context, TransferForegroundService::class.java)
                .setAction(ACTION_AUTO_BACKUP)
                .putExtra(EXTRA_SHOW_STATUS, showStatus)

        fun startOrUpdate(
            context: Context,
            title: String,
            text: String,
            progressPercent: Int = -1
        ) {
            val intent = Intent(context, TransferForegroundService::class.java).apply {
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_TEXT, text)
                putExtra(EXTRA_PROGRESS, progressPercent)
            }
            launch(context, intent)
        }

        fun startForRun(context: Context) {
            launch(context, Intent(context, TransferForegroundService::class.java).putExtra(EXTRA_FOR_RUN, true))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, TransferForegroundService::class.java))
        }

        private fun launch(context: Context, intent: Intent) {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var shown: Notification? = null

    override fun onCreate() {
        super.onCreate()
        EtgNotifications.ensureChannels(this)
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ETG::MigrationWakeLock")?.apply {
            setReferenceCounted(false)
            acquire(3 * 60 * 60 * 1000L)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_AUTO_BACKUP) {
            startAutoBackup(intent.getBooleanExtra(EXTRA_SHOW_STATUS, false))
            return START_NOT_STICKY
        }
        busy = true
        val run = OperationCenter.run.value
        val notif: Notification = if (intent?.getBooleanExtra(EXTRA_FOR_RUN, false) == true && run != null) {
            EtgNotifications.progress(this, run)
        } else {
            val res = EtgNotifications.localized(this)
            EtgNotifications.generic(
                this,
                intent?.getStringExtra(EXTRA_TITLE) ?: res.getString(R.string.notif_running_title),
                intent?.getStringExtra(EXTRA_TEXT).orEmpty(),
                intent?.getIntExtra(EXTRA_PROGRESS, -1) ?: -1,
                openStatus = run?.isRunning == true
            )
        }

        enterForeground(notif)
        return START_NOT_STICKY
    }

    private fun startAutoBackup(showStatus: Boolean) {
        val res = EtgNotifications.localized(this)
        val current = shown?.takeIf { busy || AutoBackupRunner.active }
        enterForeground(
            current ?: EtgNotifications.generic(
                this,
                res.getString(R.string.st_kind_auto_backup),
                res.getString(R.string.nt_preparing),
                -1,
                openStatus = false
            )
        )
        if (AutoBackupRunner.start(this, showStatus) || AutoBackupRunner.active) return
        EtgNotifications.postReminder(this, AutoBackupStore.load(this), AutoBackupProblem.BUSY)
        if (!busy) stopSelf()
    }

    private fun enterForeground(notif: Notification) {
        shown = notif
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notif)
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    override fun onDestroy() {
        busy = false
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
