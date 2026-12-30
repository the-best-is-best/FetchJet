package com.michelle.raouf.fetch_jet.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.michelle.raouf.fetch_jet.core.filesystem.PathResolver
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal fun networkSnapshotFromCapabilities(
    hasInternet: Boolean,
    hasWifi: Boolean,
    hasCellular: Boolean,
    notMetered: Boolean
): NetworkSnapshot = NetworkSnapshot(
    hasInternet = hasInternet,
    isWifi = hasWifi,
    isCellular = hasCellular,
    isMetered = !notMetered
)

object AndroidDownloadNetworkMonitor : DownloadNetworkMonitor {
    override val supported: Boolean = true
    private val _snapshot = MutableStateFlow(NetworkSnapshot.UNAVAILABLE)
    override val snapshot: StateFlow<NetworkSnapshot> = _snapshot.asStateFlow()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var registered = false

    private val lock = Any()

    fun install(context: Context) {
        val ctx = context.applicationContext
        synchronized(lock) {
            appContext = ctx
            val cm = connectivityManager(ctx) ?: run {
                _snapshot.value = NetworkSnapshot.UNAVAILABLE
                return
            }
            _snapshot.value = readSnapshot(cm)
            if (registered) return
            try {
                cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        _snapshot.value = readSnapshot(cm, fallbackNetwork = network)
                    }

                    override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                        val active = try {
                            cm.activeNetwork
                        } catch (_: Throwable) {
                            null
                        }
                        _snapshot.value = if (active == null || active == network) {
                            toSnapshot(caps)
                        } else {
                            readSnapshot(cm)
                        }
                    }

                    override fun onLost(network: Network) {
                        val active = try {
                            cm.activeNetwork
                        } catch (_: Throwable) {
                            null
                        }
                        _snapshot.value = if (active == null || active == network) {
                            NetworkSnapshot.UNAVAILABLE
                        } else {
                            readSnapshot(cm)
                        }
                    }

                    override fun onUnavailable() {
                        _snapshot.value = NetworkSnapshot.UNAVAILABLE
                    }
                })
                registered = true
            } catch (_: Throwable) {
                registered = false
            }
        }
    }

    override fun currentSnapshot(): NetworkSnapshot {
        val ctx = appContext ?: PathResolver.appContext
        val cm = ctx?.let(::connectivityManager) ?: return NetworkSnapshot.UNAVAILABLE.also {
            _snapshot.value = it
        }
        return readSnapshot(cm).also { _snapshot.value = it }
    }

    private fun connectivityManager(ctx: Context): ConnectivityManager? = try {
        ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    } catch (_: Throwable) {
        null
    }

    private fun readSnapshot(cm: ConnectivityManager, fallbackNetwork: Network? = null): NetworkSnapshot = try {
        val network = cm.activeNetwork ?: fallbackNetwork
        val caps = network?.let { cm.getNetworkCapabilities(it) }
        if (caps != null) toSnapshot(caps) else NetworkSnapshot.UNAVAILABLE
    } catch (_: Throwable) {
        NetworkSnapshot.UNAVAILABLE
    }

    private fun toSnapshot(caps: NetworkCapabilities): NetworkSnapshot = networkSnapshotFromCapabilities(
        hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
        hasWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
        hasCellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
        notMetered = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    )
}

actual fun platformDownloadNetworkMonitor(): DownloadNetworkMonitor = AndroidDownloadNetworkMonitor
