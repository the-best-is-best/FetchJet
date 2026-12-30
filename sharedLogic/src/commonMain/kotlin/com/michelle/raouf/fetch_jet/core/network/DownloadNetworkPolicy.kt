package com.michelle.raouf.fetch_jet.core.network

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class NetworkSnapshot(
    val hasInternet: Boolean,
    val isWifi: Boolean,
    val isCellular: Boolean,
    val isMetered: Boolean
) {
    companion object {
        val UNRESTRICTED = NetworkSnapshot(
            hasInternet = true,
            isWifi = true,
            isCellular = false,
            isMetered = false
        )
        val UNAVAILABLE = NetworkSnapshot(
            hasInternet = false,
            isWifi = false,
            isCellular = false,
            isMetered = true
        )
    }
}

interface DownloadNetworkMonitor {
    val supported: Boolean
    val snapshot: StateFlow<NetworkSnapshot>
    fun currentSnapshot(): NetworkSnapshot
}

object DownloadNetworkPolicy {
    fun allowsTransfer(wifiOnlyEnabled: Boolean, snapshot: NetworkSnapshot): Boolean =
        if (!wifiOnlyEnabled) true
        else snapshot.hasInternet && snapshot.isWifi && !snapshot.isCellular
}

internal object UnrestrictedDownloadNetworkMonitor : DownloadNetworkMonitor {
    override val supported: Boolean = false
    private val _snapshot = MutableStateFlow(NetworkSnapshot.UNRESTRICTED)
    override val snapshot: StateFlow<NetworkSnapshot> = _snapshot.asStateFlow()
    override fun currentSnapshot(): NetworkSnapshot = NetworkSnapshot.UNRESTRICTED
}

expect fun platformDownloadNetworkMonitor(): DownloadNetworkMonitor
