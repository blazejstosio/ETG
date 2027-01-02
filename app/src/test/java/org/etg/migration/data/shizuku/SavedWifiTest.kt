package org.etg.migration.data.shizuku

import org.etg.migration.model.WifiNetworkEntry
import org.etg.migration.model.WifiSecurityType
import org.junit.Assert.assertEquals
import org.junit.Test

class SavedWifiTest {
    private fun net(ssid: String, type: WifiSecurityType, password: String = "secret123") =
        WifiNetworkEntry(ssid = ssid, password = password, securityType = type, hidden = false, source = "test")

    @Test
    fun upgradedCopyOfWpa2IsNotCountedTwice() {
        val home = net("home", WifiSecurityType.WPA2)
        assertEquals(listOf(home), SavedWifi.withoutUpgradeCopies(listOf(home, net("home", WifiSecurityType.WPA3))))
    }

    @Test
    fun separateNetworksStay() {
        val all = listOf(
            net("modern", WifiSecurityType.WPA3),
            net("cafe", WifiSecurityType.OPEN, ""),
            net("cafe", WifiSecurityType.WPA2),
            net("work", WifiSecurityType.WPA2, "first1234"),
            net("work", WifiSecurityType.WPA3, "second1234")
        )
        assertEquals(all, SavedWifi.withoutUpgradeCopies(all))
    }
}
