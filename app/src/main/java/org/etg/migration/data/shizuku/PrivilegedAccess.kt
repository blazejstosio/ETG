package org.etg.migration.data.shizuku

import android.content.Context
import org.etg.migration.data.adb.AdbBridge
import org.etg.migration.data.exporter.WifiExporter
import org.etg.migration.model.WifiNetworkEntry
import java.io.File

data class ExecResult(val exitCode: Int, val output: String) {
    val ok: Boolean get() = exitCode == 0
}

internal fun shellLine(cmd: Array<String>): String = cmd.joinToString(" ") { arg ->
    if (arg.isNotEmpty() && arg.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "-_./=:," }) arg
    else "'" + arg.replace("'", "'\\''") + "'"
}

object PrivilegedAccess {
    enum class Via { SHIZUKU, ROOT, ADB, NONE }

    private const val SEPARATOR = "__ETG_SEP__"
    private val NAMESPACES = setOf("system", "secure", "global")
    private val SETTING_KEY = Regex("^[a-z_0-9]+$")

    fun via(context: Context): Via = when {
        ShizukuBridge.status(context) == ShizukuBridge.Status.READY -> Via.SHIZUKU
        RootBridge.status(context) == RootBridge.Status.GRANTED -> Via.ROOT
        AdbBridge.isReady -> Via.ADB
        else -> Via.NONE
    }

    fun isAvailable(context: Context): Boolean = via(context) != Via.NONE

    fun exec(context: Context, vararg cmd: String): String = script(context, shellLine(arrayOf(*cmd)))

    private fun script(context: Context, line: String): String = when (via(context)) {
        Via.SHIZUKU -> ShizukuBridge.exec("sh", "-c", line)
        Via.ROOT -> RootBridge.exec(line)
        Via.ADB -> AdbBridge.exec(line)
        Via.NONE -> error("No system access")
    }

    fun run(context: Context, cmd: Array<String>, input: File? = null): ExecResult = when (via(context)) {
        Via.SHIZUKU -> ShizukuBridge.execWithInput(cmd, input)
        Via.ROOT -> RootBridge.execWithInput(cmd, input)
        Via.ADB -> AdbBridge.execWithInput(cmd, input)
        Via.NONE -> ExecResult(-1, "No system access")
    }

    fun readSavedWifi(context: Context): List<WifiNetworkEntry> = when (via(context)) {
        Via.SHIZUKU -> ShizukuBridge.readSavedWifiNetworks()
        Via.ROOT -> WifiExporter.tryReadRootWifiXml()
        Via.ADB -> AdbBridge.readSavedWifiNetworks(context)
        Via.NONE -> emptyList()
    }

    fun readSettings(context: Context, keys: List<Pair<String, String>>): Map<Pair<String, String>, String> {
        val valid = keys.filter { (ns, key) -> ns in NAMESPACES && SETTING_KEY.matches(key) }
        if (valid.isEmpty() || !isAvailable(context)) return emptyMap()
        val values = script(context, valid.joinToString("; ") { (ns, key) -> "settings get $ns $key; echo $SEPARATOR" })
            .split(SEPARATOR).map { it.trim() }
        return buildMap {
            valid.forEachIndexed { i, key ->
                val value = values.getOrNull(i)
                if (!value.isNullOrBlank() && value != "null") put(key, value)
            }
        }
    }

    fun putSetting(context: Context, namespace: String, key: String, value: String): Boolean {
        require(namespace in NAMESPACES)
        if (!isAvailable(context)) return false
        val out = runCatching { exec(context, "settings", "put", namespace, key, value) }.getOrNull() ?: return false
        return !out.contains("Exception", ignoreCase = true) && !out.contains("error", ignoreCase = true)
    }

    fun grantWriteSettings(context: Context): Boolean {
        if (android.provider.Settings.System.canWrite(context)) return true
        if (!isAvailable(context)) return false
        runCatching { run(context, arrayOf("appops", "set", context.packageName, "WRITE_SETTINGS", "allow")) }
        return android.provider.Settings.System.canWrite(context)
    }
}
