package com.michelle.raouf.fetch_jet.platform.torrent

import kotlin.test.Test
import kotlin.test.assertEquals

class FjtNetworkPolicyTest {
    private fun values(settings: String) = settings.lineSequence()
        .filter { '=' in it }
        .associate { it.substringBefore('=') to it.substringAfter('=') }

    @Test
    fun newSessionDoesNotMapPortsOrDiscoverLocalPeersByDefault() {
        val settings = values(FjtEngine.sessionSettings(27000))
        assertEquals("true", settings["enable_dht"])
        assertEquals("false", settings["enable_lsd"])
        assertEquals("false", settings["enable_upnp"])
        assertEquals("false", settings["enable_natpmp"])
    }

    @Test
    fun proxyChangesDoNotReEnableLocalDiscoveryOrPortMapping() {
        for ((kind, dht) in listOf("none" to "true", "http" to "false", "socks5" to "true")) {
            val settings = values(FjtEngine.proxySettings(kind, "127.0.0.1", 48080, "", ""))
            assertEquals(dht, settings["enable_dht"], kind)
            assertEquals("false", settings["enable_lsd"], kind)
            assertEquals("false", settings["enable_upnp"], kind)
            assertEquals("false", settings["enable_natpmp"], kind)
        }
    }
}
