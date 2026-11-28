package org.etg.migration.service

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import org.etg.migration.BuildConfig
import org.etg.migration.R
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class CrashReport(
    val summary: String,
    val whenText: String,
    val details: String,
    val exitTimestamp: Long
)

object CrashReporter {
    private const val CRASH_FILE = "last_crash.txt"
    private const val OP_LOG_FILE = "last_operation_log.txt"
    private const val PREFS = "etg_crash"
    private const val KEY_ACK = "exit_ack_ts"
    private const val KEY_OP_ACTIVE = "op_active"
    private const val KEY_OP_AT = "op_activity_at"
    private const val RECENT_OP_WINDOW_MS = 3 * 60 * 1000L

    @Volatile
    private var installed = false

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun fmt(ms: Long): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(ms))

    fun install(context: Context) {
        if (installed) return
        installed = true
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { writeCrash(appContext, thread, error) }
            previous?.uncaughtException(thread, error)
        }
    }

    fun markOperationStarted(context: Context) {
        prefs(context).edit().putBoolean(KEY_OP_ACTIVE, true).putLong(KEY_OP_AT, System.currentTimeMillis()).apply()
    }

    fun markOperationFinished(context: Context, run: OperationRun?) {
        prefs(context).edit().putBoolean(KEY_OP_ACTIVE, false).putLong(KEY_OP_AT, System.currentTimeMillis()).apply()
        if (run != null) runCatching { File(context.filesDir, OP_LOG_FILE).writeText(OperationCenter.logText(run)) }
    }

    fun pending(context: Context, res: Context): CrashReport? = runCatching {
        val crashText = File(context.filesDir, CRASH_FILE).takeIf { it.isFile }?.readText()?.takeIf { it.isNotBlank() }
        val exit = latestUnexpectedExit(context)
        if (crashText == null && exit == null) return@runCatching null
        val reasonRes = exit?.let { reasonRes(it.reason) } ?: R.string.crash_reason_crash
        val whenMs = exit?.timestamp ?: File(context.filesDir, CRASH_FILE).lastModified()
        val details = buildString {
            appendLine("ETG ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            if (exit != null) {
                appendLine("Exit: ${reasonName(exit.reason)} at ${fmt(exit.timestamp)}, status ${exit.status}, importance ${exit.importance}")
                exit.description?.takeIf { it.isNotBlank() }?.let { appendLine("Description: $it") }
                if (exit.reason == ApplicationExitInfo.REASON_ANR || exit.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) {
                    runCatching {
                        exit.traceInputStream?.bufferedReader()?.use { r ->
                            appendLine()
                            r.lineSequence().take(150).forEach { appendLine(it) }
                        }
                    }
                }
            }
            if (crashText != null) {
                appendLine()
                append(crashText)
            } else {
                File(context.filesDir, OP_LOG_FILE).takeIf { it.isFile }?.readText()?.takeIf { it.isNotBlank() }?.let {
                    appendLine()
                    appendLine("Last operation log:")
                    append(it.lines().takeLast(80).joinToString("\n"))
                }
            }
        }
        CrashReport(
            summary = res.getString(reasonRes),
            whenText = res.getString(R.string.crash_when, fmt(whenMs)),
            details = details.trimEnd(),
            exitTimestamp = exit?.timestamp ?: 0L
        )
    }.getOrNull()

    fun clear(context: Context, report: CrashReport?) {
        runCatching { File(context.filesDir, CRASH_FILE).delete() }
        val ts = maxOf(report?.exitTimestamp ?: 0L, prefs(context).getLong(KEY_ACK, 0L))
        prefs(context).edit()
            .putLong(KEY_ACK, maxOf(ts, latestExitTimestamp(context)))
            .putBoolean(KEY_OP_ACTIVE, false)
            .apply()
    }

    private fun latestExitTimestamp(context: Context): Long {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return 0L
        return runCatching {
            context.getSystemService(ActivityManager::class.java)
                ?.getHistoricalProcessExitReasons(context.packageName, 0, 1)
                ?.firstOrNull()?.timestamp ?: 0L
        }.getOrDefault(0L)
    }

    private fun latestUnexpectedExit(context: Context): ApplicationExitInfo? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val p = prefs(context)
        val am = context.getSystemService(ActivityManager::class.java) ?: return null
        val last = am.getHistoricalProcessExitReasons(context.packageName, 0, 5)
            .filter { it.processName == context.packageName }
            .maxByOrNull { it.timestamp } ?: return null
        if (!p.contains(KEY_ACK)) {
            p.edit().putLong(KEY_ACK, last.timestamp).apply()
            return null
        }
        if (last.timestamp <= p.getLong(KEY_ACK, 0L)) return null
        val opActive = p.getBoolean(KEY_OP_ACTIVE, false)
        val opRecent = last.timestamp - p.getLong(KEY_OP_AT, 0L) in 0..RECENT_OP_WINDOW_MS
        val unwanted = when (last.reason) {
            ApplicationExitInfo.REASON_CRASH,
            ApplicationExitInfo.REASON_CRASH_NATIVE,
            ApplicationExitInfo.REASON_ANR,
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE,
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
            ApplicationExitInfo.REASON_DEPENDENCY_DIED -> true
            ApplicationExitInfo.REASON_SIGNALED,
            ApplicationExitInfo.REASON_LOW_MEMORY -> opActive || opRecent
            ApplicationExitInfo.REASON_OTHER,
            ApplicationExitInfo.REASON_UNKNOWN ->
                opActive && last.description?.contains("remove task", ignoreCase = true) != true
            else -> false
        }
        return last.takeIf { unwanted }
    }

    private fun reasonRes(reason: Int): Int = when (reason) {
        ApplicationExitInfo.REASON_CRASH -> R.string.crash_reason_crash
        ApplicationExitInfo.REASON_CRASH_NATIVE -> R.string.crash_reason_native
        ApplicationExitInfo.REASON_ANR -> R.string.crash_reason_anr
        ApplicationExitInfo.REASON_LOW_MEMORY, ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> R.string.crash_reason_memory
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> R.string.crash_reason_dependency
        ApplicationExitInfo.REASON_SIGNALED -> R.string.crash_reason_killed
        else -> R.string.crash_reason_other
    }

    private fun reasonName(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_CRASH -> "CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
        ApplicationExitInfo.REASON_OTHER -> "OTHER"
        else -> "UNKNOWN($reason)"
    }

    private fun writeCrash(context: Context, thread: Thread, error: Throwable) {
        val text = buildString {
            appendLine("Uncaught exception at ${fmt(System.currentTimeMillis())} in thread ${thread.name}")
            appendLine(error.stackTraceToString().lines().take(80).joinToString("\n"))
            OperationCenter.run.value?.let { run ->
                appendLine()
                appendLine("Last operation log:")
                run.log.takeLast(60).forEach { appendLine(it) }
            }
        }
        File(context.filesDir, CRASH_FILE).writeText(text)
    }
}
