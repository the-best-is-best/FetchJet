package com.michelle.raouf.fetch_jet

import android.app.Application
import com.michelle.raouf.fetch_jet.core.browser.BrowserReadyService

/** Register the bridge even when Android recreates the process for a sticky service. */
class FetchJetApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        BrowserReadyService.onBridgeReady = { context -> ExtensionBridgeServer.start(context) }
    }
}
