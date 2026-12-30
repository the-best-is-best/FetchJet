package com.michelle.raouf.fetch_jet.core.network

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DownloadNetworkPolicyTest {
    private val wifiUnmetered = NetworkSnapshot(hasInternet = true, isWifi = true, isCellular = false, isMetered = false)
    private val wifiMetered = NetworkSnapshot(hasInternet = true, isWifi = true, isCellular = false, isMetered = true)
    private val cellular = NetworkSnapshot(hasInternet = true, isWifi = false, isCellular = true, isMetered = true)
    private val vpnOverCellular = NetworkSnapshot(hasInternet = true, isWifi = true, isCellular = true, isMetered = true)
    private val wifiNoInternet = NetworkSnapshot(hasInternet = false, isWifi = true, isCellular = false, isMetered = false)

    @Test
    fun disabledPreferenceAllowsEveryNetworkState() {
        assertTrue(DownloadNetworkPolicy.allowsTransfer(false, wifiUnmetered))
        assertTrue(DownloadNetworkPolicy.allowsTransfer(false, wifiMetered))
        assertTrue(DownloadNetworkPolicy.allowsTransfer(false, cellular))
        assertTrue(DownloadNetworkPolicy.allowsTransfer(false, vpnOverCellular))
        assertTrue(DownloadNetworkPolicy.allowsTransfer(false, wifiNoInternet))
        assertTrue(DownloadNetworkPolicy.allowsTransfer(false, NetworkSnapshot.UNAVAILABLE))
    }

    @Test
    fun enabledPreferenceAllowsAnyWifiWithInternetButNoCellular() {
        assertTrue(DownloadNetworkPolicy.allowsTransfer(true, wifiUnmetered))
        assertTrue(DownloadNetworkPolicy.allowsTransfer(true, wifiMetered))
        assertFalse(DownloadNetworkPolicy.allowsTransfer(true, cellular))
        assertFalse(DownloadNetworkPolicy.allowsTransfer(true, vpnOverCellular))
        assertFalse(DownloadNetworkPolicy.allowsTransfer(true, wifiNoInternet))
        assertFalse(DownloadNetworkPolicy.allowsTransfer(true, NetworkSnapshot.UNAVAILABLE))
    }
}
