package com.michelle.raouf.fetch_jet.core.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AndroidDownloadNetworkMonitorTest {
    @Test
    fun mapsCapabilitiesToNetworkSnapshot() {
        val wifi = networkSnapshotFromCapabilities(
            hasInternet = true,
            hasWifi = true,
            hasCellular = false,
            notMetered = true
        )
        assertTrue(DownloadNetworkPolicy.allowsTransfer(true, wifi))
        assertEquals(NetworkSnapshot(true, true, false, false), wifi)

        val meteredWifi = networkSnapshotFromCapabilities(
            hasInternet = true,
            hasWifi = true,
            hasCellular = false,
            notMetered = false
        )
        assertTrue(DownloadNetworkPolicy.allowsTransfer(true, meteredWifi))
        assertTrue(meteredWifi.isMetered)

        val cellular = networkSnapshotFromCapabilities(
            hasInternet = true,
            hasWifi = false,
            hasCellular = true,
            notMetered = false
        )
        assertFalse(DownloadNetworkPolicy.allowsTransfer(true, cellular))
        assertTrue(cellular.isCellular)
        assertTrue(cellular.isMetered)

        val offline = networkSnapshotFromCapabilities(
            hasInternet = false,
            hasWifi = false,
            hasCellular = false,
            notMetered = false
        )
        assertFalse(DownloadNetworkPolicy.allowsTransfer(true, offline))
        assertFalse(offline.hasInternet)
    }
}
