package org.etg.migration.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.RemoteInput
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.etg.migration.data.adb.AdbBridge
import org.etg.migration.data.adb.AdbPhase
import org.etg.migration.data.adb.AdbProblem

class AdbPairingService : Service() {
    companion object {
        private const val ACTION_CODE = "org.etg.migration.action.ADB_CODE"
        private const val ACTION_STOP = "org.etg.migration.action.ADB_STOP"
        private const val KEY_CODE = "code"
        private const val WAIT_MS = 10 * 60 * 1000L

        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, AdbPairingService::class.java)) }
        }

        fun codeInput(label: String): RemoteInput = RemoteInput.Builder(KEY_CODE).setLabel(label).build()

        fun codeIntent(context: Context): PendingIntent = PendingIntent.getForegroundService(
            context,
            5,
            Intent(context, AdbPairingService::class.java).setAction(ACTION_CODE),
            PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        )

        fun stopIntent(context: Context): PendingIntent = PendingIntent.getForegroundService(
            context,
            6,
            Intent(context, AdbPairingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var search: Job? = null
    private var pairing: Job? = null
    private var port: Int? = null
    private var problem: AdbProblem? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val code = intent?.let { RemoteInput.getResultsFromIntent(it) }?.getCharSequence(KEY_CODE)
        enterForeground()
        when (intent?.action) {
            ACTION_STOP -> stopSelf()
            ACTION_CODE -> if (code != null) submit(code.filter { it.isDigit() }.toString())
            else -> begin()
        }
        return START_NOT_STICKY
    }

    private fun begin() {
        problem = null
        search?.cancel()
        port = null
        show()
        search = scope.launch {
            withTimeoutOrNull(WAIT_MS) {
                AdbBridge.pairingPorts(this@AdbPairingService).collect { found ->
                    if (found != null && found != port) problem = null
                    port = found
                    if (pairing?.isActive != true) show()
                }
            }
            if (pairing?.isActive != true) stopSelf()
        }
    }

    private fun submit(code: String) {
        val target = port
        if (pairing?.isActive == true) return
        if (target == null || code.length != 6) {
            problem = AdbProblem.WRONG_CODE
            show()
            return
        }
        pairing = scope.launch {
            enterForeground(AdbPhase.PAIRING)
            if (AdbBridge.pair(this@AdbPairingService, target, code)) {
                search?.cancel()
                val connected = AdbBridge.connect(this@AdbPairingService)
                EtgNotifications.postAdbResult(this@AdbPairingService, AdbBridge.state.value.problem.takeUnless { connected })
                stopSelf()
            } else {
                problem = AdbProblem.WRONG_CODE
                pairing = null
                show()
            }
        }
    }

    private fun show() {
        val phase = if (port == null) AdbPhase.SEARCHING else AdbPhase.WAITING_CODE
        AdbBridge.showPhase(phase, problem)
        enterForeground(phase)
    }

    private fun enterForeground(phase: AdbPhase = if (port == null) AdbPhase.SEARCHING else AdbPhase.WAITING_CODE) {
        val notification: Notification = EtgNotifications.adbPairing(this, phase, problem)
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, EtgNotifications.ADB_PAIRING_ID, notification, type)
    }

    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    override fun onDestroy() {
        scope.cancel()
        val phase = AdbBridge.state.value.phase
        if (phase == AdbPhase.SEARCHING || phase == AdbPhase.WAITING_CODE || phase == AdbPhase.PAIRING) {
            AdbBridge.showPhase(AdbPhase.IDLE, problem)
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
