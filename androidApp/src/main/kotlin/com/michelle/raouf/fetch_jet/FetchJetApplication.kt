package com.michelle.raouf.fetch_jet

import android.app.Application
import com.michelle.raouf.fetch_jet.core.browser.BrowserReadyService
import com.michelle.raouf.fetch_jet.core.filesystem.PathResolver
import com.michelle.raouf.fetch_jet.core.network.AndroidDownloadNetworkMonitor

/** Register the bridge even when Android recreates the process for a sticky service. */
class FetchJetApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        PathResolver.appContext = applicationContext
        AndroidDownloadNetworkMonitor.install(applicationContext)
        BrowserReadyService.onBridgeReady = { context -> ExtensionBridgeServer.start(context) }
    }
}
