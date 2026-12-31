package org.etg.migration.service

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.etg.migration.R
import org.etg.migration.data.backup.AutoBackupStore
import org.etg.migration.data.backup.NtfyClient
import org.etg.migration.data.backup.NtfyMessage
import org.etg.migration.model.AutoBackupProblem
import org.etg.migration.ui.theme.FormatUtils
import java.util.concurrent.TimeUnit

class NtfyJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartJob(params: JobParameters): Boolean {
        scope.launch {
            val extras = params.extras
            val message = NtfyMessage(
                title = extras.getString(KEY_TITLE).orEmpty(),
                text = extras.getString(KEY_TEXT).orEmpty(),
                tag = extras.getString(KEY_TAG).orEmpty(),
                urgent = extras.getBoolean(KEY_URGENT)
            )
            val code = send(applicationContext, message)
            val fresh = System.currentTimeMillis() - extras.getLong(KEY_CREATED_AT) < GIVE_UP_AFTER_MS
            jobFinished(params, code != null && fresh && NtfyClient.shouldRetry(code))
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = true

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val JOB_ID = 47824
        private const val KEY_TITLE = "title"
        private const val KEY_TEXT = "text"
        private const val KEY_TAG = "tag"
        private const val KEY_URGENT = "urgent"
        private const val KEY_CREATED_AT = "created_at"
        private val GIVE_UP_AFTER_MS = TimeUnit.HOURS.toMillis(24)
        private val RETRY_AFTER_MS = TimeUnit.MINUTES.toMillis(1)

        fun send(context: Context, message: NtfyMessage): Int? {
            val config = AutoBackupStore.load(context)
            val server = NtfyClient.serverUrl(config.ntfyServer)
            if (!config.ntfy || server == null || !NtfyClient.isTopic(config.ntfyTopic)) return null
            return NtfyClient.send(server, config.ntfyTopic, AutoBackupStore.ntfyToken(context), message)
        }

        fun testMessage(context: Context): NtfyMessage {
            val res = EtgNotifications.localized(context)
            return NtfyMessage(res.getString(R.string.ntfy_test_title), res.getString(R.string.ntfy_test_text, Build.MODEL), "tada")
        }

        fun sendReminder(context: Context, problem: AutoBackupProblem?) {
            val res = EtgNotifications.localized(context)
            val text = res.getString(if (problem == null) R.string.ntfy_reminder_text else R.string.ntfy_problem_text, Build.MODEL)
            enqueue(context, NtfyMessage(res.getString(R.string.ab_reminder_title), text, "alarm_clock", urgent = problem != null))
        }

        fun sendResult(context: Context, run: OperationRun) {
            val res = EtgNotifications.localized(context)
            val phone = res.getString(R.string.ntfy_phone, Build.MODEL)
            val message = when (run.outcome) {
                OperationOutcome.SUCCESS ->
                    NtfyMessage(EtgNotifications.resultTitle(res, run), phone + " " + FormatUtils.formatBytes(run.totalBytes), "white_check_mark")
                OperationOutcome.PARTIAL ->
                    NtfyMessage(EtgNotifications.resultTitle(res, run), phone + " " + res.getString(R.string.ntfy_partial_text), "warning")
                OperationOutcome.FAILED ->
                    NtfyMessage(
                        EtgNotifications.resultTitle(res, run),
                        phone + " " + EtgNotifications.failureTitle(res, run.failureCause),
                        "x",
                        urgent = true
                    )
                else -> return
            }
            enqueue(context, message)
        }

        fun cancel(context: Context) {
            context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
        }

        private fun enqueue(context: Context, message: NtfyMessage) {
            if (!AutoBackupStore.load(context).ntfy) return
            val extras = PersistableBundle().apply {
                putString(KEY_TITLE, message.title)
                putString(KEY_TEXT, message.text)
                putString(KEY_TAG, message.tag)
                putBoolean(KEY_URGENT, message.urgent)
                putLong(KEY_CREATED_AT, System.currentTimeMillis())
            }
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, NtfyJobService::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setBackoffCriteria(RETRY_AFTER_MS, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .setPersisted(true)
                .setExtras(extras)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) job.setExpedited(true)
            runCatching { context.getSystemService(JobScheduler::class.java)?.schedule(job.build()) }
        }
    }
}
