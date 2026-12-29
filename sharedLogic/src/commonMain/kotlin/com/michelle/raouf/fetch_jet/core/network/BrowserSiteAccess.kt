package com.michelle.raouf.fetch_jet.core.network

enum class BrowserCapability { CAMERA, MICROPHONE, LOCATION }

class BrowserSiteAccess internal constructor(
    val origin: String,
    private val current: (String) -> Boolean
) {
    private val allowed = mutableSetOf<BrowserCapability>()
    private var closed = false
    var used = false
        private set

    val enabled get() = allowed.isNotEmpty()

    fun available(liveUrl: String) = !closed && current(liveUrl)

    fun allows(capability: BrowserCapability) = capability in allowed

    fun allow(capability: BrowserCapability, liveUrl: String, authorized: Boolean): Boolean {
        if (!authorized || !available(liveUrl)) return false
        allowed.add(capability)
        return true
    }

    fun handle(
        requester: String,
        liveUrl: String,
        resources: List<BrowserCapability>,
        authorized: Boolean
    ): Boolean {
        if (!authorized || resources.isEmpty() || !available(liveUrl)) return false
        val source = requester.removeSuffix("/")
        if (source.any { it in "?#" } || '/' in source.substringAfter("://") || desktopOrigin(source) != origin) return false
        if (resources.size != resources.distinct().size || !allowed.containsAll(resources)) return false
        if (resources.size > 1 && BrowserCapability.LOCATION in resources) return false
        used = true
        return true
    }

    fun revoke() {
        closed = true
        allowed.clear()
    }
}
