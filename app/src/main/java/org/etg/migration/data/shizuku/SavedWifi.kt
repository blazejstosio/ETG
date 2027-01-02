package org.etg.migration.data.shizuku

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.net.wifi.WifiConfiguration
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.annotation.RequiresApi
import org.etg.migration.model.WifiNetworkEntry
import org.etg.migration.model.WifiSecurityType

object SavedWifi {
    private const val SHELL_PACKAGE = "com.android.shell"

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    fun read(binder: IBinder, uid: Int, source: String): List<WifiNetworkEntry> {
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) { "Android 11+ required" }

        val caller = when (uid) {
            0 -> "root"
            1000 -> "system"
            2000 -> "shell"
            else -> error("Unexpected uid $uid")
        }

        val iface = Class.forName("android.net.wifi.IWifiManager")
        val stub = Class.forName("android.net.wifi.IWifiManager\$Stub")
        val wifiManager = stub.getMethod("asInterface", IBinder::class.java).invoke(null, binder)

        val result: Any? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val extras = Bundle().apply {
                putParcelable("EXTRA_PARAM_KEY_ATTRIBUTION_SOURCE", shellAttributionSource(uid))
            }
            iface.getMethod(
                "getPrivilegedConfiguredNetworks",
                String::class.java,
                String::class.java,
                Bundle::class.java
            ).invoke(wifiManager, caller, SHELL_PACKAGE, extras)
        } else {
            runCatching {
                iface.getMethod("getPrivilegedConfiguredNetworks", String::class.java, String::class.java)
                    .invoke(wifiManager, caller, SHELL_PACKAGE)
            }.getOrElse { err ->
                if (err !is NoSuchMethodException) throw err
                iface.getMethod(
                    "getPrivilegedConfiguredNetworks",
                    String::class.java,
                    String::class.java,
                    Bundle::class.java
                ).invoke(wifiManager, caller, SHELL_PACKAGE, null)
            }
        }

        @Suppress("UNCHECKED_CAST")
        val configs = result?.let { it.javaClass.getMethod("getList").invoke(it) as? List<WifiConfiguration> }.orEmpty()
        return withoutUpgradeCopies(configs.mapNotNull { toEntry(it, source) })
    }

    internal fun withoutUpgradeCopies(networks: List<WifiNetworkEntry>): List<WifiNetworkEntry> {
        val distinct = networks.distinctBy { it.ssid to it.securityType }
        val wpa2 = distinct.filter { it.securityType == WifiSecurityType.WPA2 }.map { it.ssid to it.password }.toSet()
        return distinct.filterNot { it.securityType == WifiSecurityType.WPA3 && (it.ssid to it.password) in wpa2 }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun shellAttributionSource(uid: Int): AttributionSource =
        AttributionSource::class.java.getConstructor(
            Int::class.javaPrimitiveType,
            String::class.java,
            String::class.java,
            Set::class.java,
            AttributionSource::class.java
        ).newInstance(uid, SHELL_PACKAGE, SHELL_PACKAGE, null, null)

    @Suppress("DEPRECATION")
    private fun toEntry(cfg: WifiConfiguration, source: String): WifiNetworkEntry? {
        val ssid = cfg.SSID?.removeSurrounding("\"")?.takeIf { it.isNotBlank() } ?: return null
        val psk = cfg.preSharedKey?.takeIf { it.isNotBlank() && it != "*" }
        val wep = cfg.wepKeys?.firstOrNull { !it.isNullOrBlank() }
        val isSae = cfg.allowedKeyManagement.get(WifiConfiguration.KeyMgmt.SAE) &&
            !cfg.allowedKeyManagement.get(WifiConfiguration.KeyMgmt.WPA_PSK)
        val (type, password) = when {
            psk != null -> (if (isSae) WifiSecurityType.WPA3 else WifiSecurityType.WPA2) to unquoteKey(psk)
            wep != null -> WifiSecurityType.WEP to unquoteKey(wep)
            cfg.allowedKeyManagement.get(WifiConfiguration.KeyMgmt.NONE) -> WifiSecurityType.OPEN to ""

            else -> return null
        }
        return WifiNetworkEntry(
            ssid = ssid,
            password = password,
            securityType = type,
            hidden = cfg.hiddenSSID,
            source = source
        )
    }

    private fun unquoteKey(value: String): String = value.removeSurrounding("\"")
}
