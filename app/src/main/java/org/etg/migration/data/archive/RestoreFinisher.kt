package org.etg.migration.data.archive

import android.content.Context
import org.etg.migration.data.shizuku.ExecResult
import org.etg.migration.data.shizuku.PrivilegedAccess
import org.etg.migration.model.AppPackageEntry
import org.etg.migration.model.WifiNetworkEntry
import org.etg.migration.model.WifiSecurityType
import java.io.File
import java.nio.charset.StandardCharsets

object RestoreFinisher {
    data class WifiOutcome(
        val saved: List<WifiNetworkEntry>,
        val failed: List<Pair<WifiNetworkEntry, String>>
    )

    data class AppsOutcome(
        val installed: List<AppPackageEntry>,
        val failed: List<Pair<AppPackageEntry, String>>,
        val noApk: List<AppPackageEntry>
    )

    fun uniqueNetworks(networks: List<WifiNetworkEntry>): List<WifiNetworkEntry> =
        networks.filter { it.ssid.isNotBlank() }.distinctBy { it.ssid to it.securityType }

    fun saveWifi(
        context: Context,
        networks: List<WifiNetworkEntry>,
        onProgress: (done: Int, total: Int, label: String) -> Unit
    ): WifiOutcome {
        val list = uniqueNetworks(networks)
        val saved = mutableListOf<WifiNetworkEntry>()
        val failed = mutableListOf<Pair<WifiNetworkEntry, String>>()
        list.forEachIndexed { i, net ->
            onProgress(i + 1, list.size, net.ssid)
            val type = when (net.securityType) {
                WifiSecurityType.WPA2 -> "wpa2"
                WifiSecurityType.WPA3 -> "wpa3"
                WifiSecurityType.WEP -> "wep"
                WifiSecurityType.OPEN -> "open"
            }
            val needsPassword = net.securityType != WifiSecurityType.OPEN
            if (needsPassword && net.password.isBlank()) {
                failed += net to "no password in backup"
                return@forEachIndexed
            }
            val hexSsid = net.ssid.toByteArray(StandardCharsets.UTF_8).joinToString("") { "%02X".format(it) }
            val cmd = buildList {
                addAll(listOf("cmd", "wifi", "add-network", hexSsid, type))
                if (needsPassword) add(net.password)
                add("-x")
                if (net.hidden) add("-h")
            }.toTypedArray()
            val result = runCatching { PrivilegedAccess.run(context, cmd) }.getOrElse { ExecResult(-1, it.message ?: "error") }
            val text = result.output
            val bad = !result.ok || listOf("fail", "invalid", "error", "exception", "usage:").any { text.contains(it, ignoreCase = true) }
            if (bad) failed += net to text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().take(140) else saved += net
        }
        return WifiOutcome(saved, failed)
    }

    fun installApps(
        context: Context,
        apps: List<AppPackageEntry>,
        apkFilesFor: (String) -> List<File>,
        onProgress: (done: Int, total: Int, label: String) -> Unit
    ): AppsOutcome {
        val installed = mutableListOf<AppPackageEntry>()
        val failed = mutableListOf<Pair<AppPackageEntry, String>>()
        val noApk = mutableListOf<AppPackageEntry>()
        apps.forEachIndexed { i, app ->
            onProgress(i + 1, apps.size, app.label.ifBlank { app.packageName })
            val files = apkFilesFor(app.packageName).filter { it.isFile && it.length() > 0L }
            if (files.isEmpty()) {
                noApk += app
                return@forEachIndexed
            }
            val error = runCatching { installOne(context, files) }.getOrElse { it.message ?: it.javaClass.simpleName }
            if (error == null) installed += app else failed += app to error
        }
        return AppsOutcome(installed, failed, noApk)
    }

    private fun installOne(context: Context, files: List<File>): String? {
        val total = files.sumOf { it.length() }
        val create = PrivilegedAccess.run(context, arrayOf("pm", "install-create", "-r", "--user", "current", "-S", total.toString()))
        val sessionId = Regex("\\[(\\d+)]").find(create.output)?.groupValues?.get(1)
            ?: return create.output.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().ifBlank { "install-create failed" }.take(160)
        files.forEachIndexed { idx, file ->
            val name = if (idx == 0) "base.apk" else "split_${idx}_" + file.name
            val write = PrivilegedAccess.run(
                context,
                arrayOf("pm", "install-write", "-S", file.length().toString(), sessionId, name, "-"),
                file
            )
            if (!write.ok || !write.output.contains("Success", ignoreCase = true)) {
                PrivilegedAccess.run(context, arrayOf("pm", "install-abandon", sessionId))
                return write.output.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().ifBlank { "install-write failed" }.take(160)
            }
        }
        val commit = PrivilegedAccess.run(context, arrayOf("pm", "install-commit", sessionId))
        return if (commit.output.contains("Success", ignoreCase = true)) null
        else commit.output.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().ifBlank { "install-commit failed" }.take(160)
    }
}
