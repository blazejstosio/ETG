package org.etg.migration.data.shizuku

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.net.toUri
import org.etg.migration.model.WifiNetworkEntry
import org.lsposed.hiddenapibypass.HiddenApiBypass
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper

object ShizukuBridge {
    const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    private const val PERMISSION_REQUEST_CODE = 47_820

    enum class Status {
        UNSUPPORTED_ANDROID,
        NOT_INSTALLED,
        NOT_RUNNING,
        NO_PERMISSION,
        READY
    }

    fun status(context: Context): Status {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return Status.UNSUPPORTED_ANDROID
        if (!isInstalled(context)) return Status.NOT_INSTALLED
        val alive = runCatching { Shizuku.pingBinder() && !Shizuku.isPreV11() }.getOrDefault(false)
        if (!alive) return Status.NOT_RUNNING
        val granted = runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        return if (granted) Status.READY else Status.NO_PERMISSION
    }

    fun isInstalled(context: Context): Boolean = runCatching {
        context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
        true
    }.getOrDefault(false)

    fun launchIntent(context: Context): Intent =
        context.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)
            ?: Intent(Intent.ACTION_VIEW, "https://shizuku.rikka.app/download/".toUri())

    fun userDeniedForever(): Boolean =
        runCatching { Shizuku.pingBinder() && Shizuku.shouldShowRequestPermissionRationale() }.getOrDefault(false)

    fun observeBinder(onChange: () -> Unit): () -> Unit {
        val received = Shizuku.OnBinderReceivedListener { onChange() }
        val dead = Shizuku.OnBinderDeadListener { onChange() }
        runCatching {
            Shizuku.addBinderReceivedListenerSticky(received)
            Shizuku.addBinderDeadListener(dead)
        }
        return {
            runCatching {
                Shizuku.removeBinderReceivedListener(received)
                Shizuku.removeBinderDeadListener(dead)
            }
        }
    }

    fun requestPermission(onResult: (Boolean) -> Unit) {
        val listener = object : Shizuku.OnRequestPermissionResultListener {
            override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                if (requestCode != PERMISSION_REQUEST_CODE) return
                Shizuku.removeRequestPermissionResultListener(this)
                onResult(grantResult == PackageManager.PERMISSION_GRANTED)
            }
        }
        runCatching {
            Shizuku.addRequestPermissionResultListener(listener)
            Shizuku.requestPermission(PERMISSION_REQUEST_CODE)
        }.onFailure {
            Shizuku.removeRequestPermissionResultListener(listener)
            onResult(false)
        }
    }

    fun readSavedWifiNetworks(): List<WifiNetworkEntry> {
        runCatching { HiddenApiBypass.addHiddenApiExemptions("L") }
        val binder = ShizukuBinderWrapper(SystemServiceHelper.getSystemService(Context.WIFI_SERVICE))
        return SavedWifi.read(binder, Shizuku.getUid(), "shizuku")
    }

    private fun newProcess(cmd: Array<String>): Process {
        val m = Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java
        ).apply { isAccessible = true }
        return m.invoke(null, cmd, null, null) as Process
    }

    fun exec(vararg cmd: String): String {
        val process = newProcess(arrayOf(*cmd))
        return try {
            val out = process.inputStream.bufferedReader().readText()
            process.waitFor()
            out
        } finally {
            runCatching { process.destroy() }
        }
    }

    fun execWithInput(cmd: Array<String>, input: java.io.File?): ExecResult {
        val process = newProcess(cmd)
        return try {
            val errText = StringBuilder()
            val errReader = Thread {
                runCatching { process.errorStream.bufferedReader().use { errText.append(it.readText()) } }
            }.apply { isDaemon = true; start() }
            process.outputStream.use { out -> input?.inputStream()?.use { it.copyTo(out, 64 * 1024) } }
            val out = process.inputStream.bufferedReader().readText()
            val code = process.waitFor()
            errReader.join(2_000)
            ExecResult(code, (out + "\n" + errText).trim())
        } finally {
            runCatching { process.destroy() }
        }
    }
}
