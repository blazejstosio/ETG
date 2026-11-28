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

    fun exec(vararg cmd: String): String {
        val line = cmd.joinToString(" ") { arg ->
            if (arg.all { it.isLetterOrDigit() || it in "-_./=:," }) arg else "'" + arg.replace("'", "'\\''") + "'"
        }
        return run(line, 20) ?: error("root command failed")
    }

    fun execWithInput(cmd: Array<String>, input: File?): ExecResult {
        val line = cmd.joinToString(" ") { arg ->
            if (arg.isNotEmpty() && arg.all { it.isLetterOrDigit() || it in "-_./=:," }) arg else "'" + arg.replace("'", "'\\''") + "'"
        }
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

    fun readSettings(keys: List<Pair<String, String>>): Map<Pair<String, String>, String> {
        if (keys.isEmpty()) return emptyMap()
        val sep = "__ETG_SEP__"
        val safe = Regex("^[a-z_0-9]+$")
        val valid = keys.filter { (ns, k) -> ns in NAMESPACES && safe.matches(k) }
        val script = valid.joinToString("; ") { (ns, k) -> "settings get $ns $k; echo $sep" }
        val out = run(script, 20) ?: return emptyMap()
        val values = out.split(sep).map { it.trim() }
        return buildMap {
            valid.forEachIndexed { i, key ->
                val v = values.getOrNull(i)
                if (!v.isNullOrBlank() && v != "null") put(key, v)
            }
        }
    }

    fun putSetting(namespace: String, key: String, value: String): Boolean {
        require(namespace in NAMESPACES)
        val out = runCatching { exec("settings", "put", namespace, key, value) }.getOrNull() ?: return false
        return !out.contains("Exception", ignoreCase = true) && !out.contains("error", ignoreCase = true)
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

    private val NAMESPACES = setOf("system", "secure", "global")
}
