package com.michelle.raouf.fetch_jet.core.network

class BrowserPopup internal constructor(private val source: String, private val current: () -> Boolean) {
    private var finished = false

    fun cancel() {
        finished = true
    }

    fun consume(liveUrl: String, target: String, method: String, mainFrame: Boolean): String? {
        if (finished) return null
        finished = true
        if (!mainFrame || method != "GET" || liveUrl != source || !current()) return null
        if (desktopOrigin(target) == null || target.any { it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }) return null
        if (source.startsWith("https://", true) && !target.startsWith("https://", true)) return null
        return target
    }
}
