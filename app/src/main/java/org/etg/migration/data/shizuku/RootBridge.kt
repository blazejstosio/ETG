package org.etg.migration.data.shizuku

import android.content.Context
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

object RootBridge {
    enum class Status {
        NOT_ROOTED,
        NOT_GRANTED,
        GRANTED
    }

    private val ROOT_MANAGERS = listOf(
        "com.topjohnwu.magisk",
        "io.github.vvb2060.magisk",
        "io.github.huskydg.magisk",
        "me.weishu.kernelsu",
        "com.rifsxd.ksunext",
        "me.bmax.apatch",
        "com.sukisu.ultra"
    )

    private val SU_PATHS = listOf(
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/su/bin/su",
        "/system/sbin/su",
        "/vendor/bin/su",
        "/data/adb/ksu/bin/su",
        "/data/adb/ap/bin/su",
        "/debug_ramdisk/su"
    )

    @Volatile
    private var granted: Boolean? = null

    fun rootManagerLabel(context: Context): String? = ROOT_MANAGERS.firstNotNullOfOrNull { pkg ->
        runCatching {
            val info = context.packageManager.getApplicationInfo(pkg, 0)
            context.packageManager.getApplicationLabel(info).toString()
        }.getOrNull()
    }

    fun isRooted(context: Context): Boolean =
        rootManagerLabel(context) != null || SU_PATHS.any { runCatching { File(it).exists() }.getOrDefault(false) }

    fun status(context: Context): Status = when {
        granted == true -> Status.GRANTED
        !isRooted(context) -> Status.NOT_ROOTED
        else -> Status.NOT_GRANTED
    }

    fun requestAccess(timeoutSec: Long = 30): Boolean {
        val ok = runCatching {
            val out = run("id", timeoutSec)
            out != null && out.contains("uid=0")
        }.getOrDefault(false)
        granted = ok
        return ok
    }

    fun exec(line: String): String = run(line, 20) ?: error("root command failed")

    fun execWithInput(cmd: Array<String>, input: File?): ExecResult {
        val line = shellLine(cmd)
        val process = ProcessBuilder("su", "-c", line).redirectErrorStream(true).start()
        return try {
            process.outputStream.use { out -> input?.inputStream()?.use { it.copyTo(out, 64 * 1024) } }
            val out = process.inputStream.bufferedReader(StandardCharsets.UTF_8).readText()
            val finished = process.waitFor(120, TimeUnit.SECONDS)
            ExecResult(if (finished) process.exitValue() else -1, out.trim())
        } finally {
            runCatching { process.destroy() }
        }
    }

    private fun run(script: String, timeoutSec: Long): String? {
        val process = ProcessBuilder("su", "-c", script).redirectErrorStream(true).start()
        return try {
            val output = StringBuilder()
            val reader = Thread {
                runCatching {
                    process.inputStream.bufferedReader(StandardCharsets.UTF_8).use { output.append(it.readText()) }
                }
            }.apply { isDaemon = true; start() }
            if (!process.waitFor(timeoutSec, TimeUnit.SECONDS)) return null
            reader.join(2_000)
            if (process.exitValue() != 0) null else output.toString()
        } finally {
            runCatching { process.destroy() }
        }
    }
}
