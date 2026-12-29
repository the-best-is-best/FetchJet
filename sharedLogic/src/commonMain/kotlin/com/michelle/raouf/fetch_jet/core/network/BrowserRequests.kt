package com.michelle.raouf.fetch_jet.core.network

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

object BrowserRequests {
    private val _url = MutableStateFlow<String?>(null)
    val url: StateFlow<String?> = _url

    private var savedPage: String? = null
    private var savedScroll = 0

    fun open(address: String) {
        val clean = address.trim()
        if (clean.isEmpty() || clean.startsWith("http://", true) || clean.startsWith("https://", true)) _url.value = clean
    }

    fun close() {
        _url.value = null
    }

    fun saveScrollPosition(url: String, position: Int) {
        if (url.isEmpty()) return
        savedPage = url
        savedScroll = position.coerceAtLeast(0)
    }

    internal fun forgetPage() {
        savedPage = null
        savedScroll = 0
    }

    fun lastPage(): String? = savedPage

    fun takeSavedScrollPosition(url: String): Int {
        if (savedPage != url) return 0
        val position = savedScroll
        savedScroll = 0
        return position
    }
}
