package com.michelle.raouf.fetch_jet.core.network

class FullscreenVideo(private val tabs: BrowserTabs) {
    private val lease = tabs.generation
    private var active: Any? = null
    private var cleanup: (() -> Unit)? = null
    private var closing = false
    private var released = false

    fun enter(owner: Any, allowed: Boolean, onExit: () -> Unit): Boolean {
        if (owner === active) return false
        if (!allowed || released || closing || active != null || lease != tabs.generation) {
            onExit()
            return false
        }
        active = owner
        cleanup = onExit
        return true
    }

    fun exit(owner: Any): Boolean {
        if (owner !== active) return false
        return exitCurrent()
    }

    fun exitCurrent(): Boolean {
        val finish = cleanup ?: return false
        closing = true
        cleanup = null
        try {
            finish()
        } finally {
            active = null
            closing = false
        }
        return true
    }

    fun release() {
        released = true
        exitCurrent()
    }
}
