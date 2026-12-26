package com.michelle.raouf.fetch_jet.core.network.torrent

import kotlinx.serialization.Serializable

/** User preferences are independent of the current proxy. A proxy never enables
 * router mapping or LAN announcements, and HTTP cannot carry DHT's UDP traffic. */
@Serializable
data class TorrentConnectivity(
    val portMapping: Boolean = false,
    val dht: Boolean = true,
    val localDiscovery: Boolean = false,
) {
    fun effective(proxyOn: Boolean, httpProxy: Boolean): TorrentConnectivity =
        copy(
            portMapping = portMapping && !proxyOn,
            dht = dht && !(proxyOn && httpProxy),
            localDiscovery = localDiscovery && !proxyOn,
        )
}
