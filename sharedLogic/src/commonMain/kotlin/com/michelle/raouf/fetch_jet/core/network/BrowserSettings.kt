package com.michelle.raouf.fetch_jet.core.network

import io.ktor.http.encodeURLParameter
import kotlinx.serialization.Serializable

private val nonWebScheme = Regex(
    "^(?:javascript|data|file|content|blob|intent|about|mailto|tel|ftp|fetchjet):",
    RegexOption.IGNORE_CASE
)

private val providers = mapOf(
    "Google" to "https://www.google.com/search?q=",
    "DuckDuckGo" to "https://duckduckgo.com/?q=",
    "Bing" to "https://www.bing.com/search?q="
)

@Serializable
data class BrowserSettings(
    val engine: String = "Google",
    val searchHome: Boolean = false,
    val zoom: Int = 100,
    val restoreTabs: Boolean = true,
    val blockPopups: Boolean = false,
    val reviewAttachments: Boolean = true,
    val thirdPartyCookies: Boolean = true,
    val filterRequests: Boolean = false
) {
    val engines get() = providers.keys.toList()
    val zoomLevels get() = listOf(85, 100, 115, 130, 150)
    internal val newTabUrl get() = if (searchHome) {
        "https://" + providers.getValue(engine).substringAfter("://").substringBefore('/') + "/"
    } else ""

    internal fun valid() = engine in providers && zoom in zoomLevels

    fun resolve(typed: String): String? {
        val text = typed.trim()
        if (text.isBlank() || text.length > 8192 || text.any { it.isISOControl() }) return null
        val target = when {
            "://" in text -> text
            nonWebScheme.containsMatchIn(text) -> return null
            '@' in text && ':' in text.substringBefore('@') && text.none { it.isWhitespace() } -> return null
            text.none { it.isWhitespace() } && ('.' in text || text.startsWith("localhost")) -> "https://$text"
            else -> providers.getValue(engine) + text.encodeURLParameter()
        }
        return validatedBridgeAudioUrl(target)?.takeIf { it.isNotBlank() }
    }
}

private val filterLabel = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")

private fun cleanHost(raw: String): String? {
    if (raw.isEmpty() || raw.length > 254) return null
    val value = if (raw.endsWith('.')) raw.substring(0, raw.length - 1) else raw
    if (value.isEmpty() || value.length > 253 || value.startsWith('.') || value.endsWith('.') || ".." in value) return null
    val lower = value.lowercase()
    for (c in lower) {
        val ok = c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '.'
        if (!ok) return null
    }
    return lower
}

private fun filterHost(raw: String): String? = cleanHost(raw)?.let { value ->
    val labels = value.split('.')
    if (labels.size < 2 || labels.any { !filterLabel.matches(it) }) return null
    if (labels.last().all { it.isDigit() } || labels.last().startsWith("0x")) return null
    value
}

class BrowserHostList private constructor(private val hosts: Set<String>) {
    val size get() = hosts.size

    fun matches(host: String): Boolean {
        if (hosts.isEmpty()) return false
        val name = cleanHost(host) ?: return false
        var index = -1
        while (true) {
            if (name.substring(index + 1) in hosts) return true
            index = name.indexOf('.', index + 1)
            if (index < 0) return false
        }
    }

    companion object {
        const val MAX = 5000
        val empty = BrowserHostList(emptySet())

        fun of(raw: Collection<String>): BrowserHostList? {
            if (raw.size > MAX) return null
            val set = HashSet<String>()
            for (entry in raw) set += filterHost(entry) ?: return null
            return if (set.isEmpty()) empty else BrowserHostList(set.toSet())
        }
    }
}

data class BrowserFilterState(val site: String? = null, val bypass: Boolean = false, val pending: String? = null) {
    fun navigate(url: String): BrowserFilterState =
        if (BrowserFilter.siteOf(url) == null) BrowserFilterState() else BrowserFilterState(pending = url)

    fun commit(url: String): BrowserFilterState {
        val expected = pending
        if (expected == null) return if (site != null && BrowserFilter.siteOf(url) == site) this else BrowserFilterState()
        if (url != expected) return BrowserFilterState()
        return BrowserFilterState(site = BrowserFilter.siteOf(url))
    }

    fun abort(): BrowserFilterState = BrowserFilterState()

    fun setBypass(on: Boolean): BrowserFilterState =
        if (site == null || pending != null || on == bypass) this else BrowserFilterState(site, on)
}

object BrowserFilter {
    val domains = listOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "google-analytics.com",
        "adnxs.com", "scorecardresearch.com", "adsrvr.org", "hotjar.com"
    )

    fun blocks(host: String, mainFrame: Boolean): Boolean {
        if (mainFrame) return false
        val name = cleanHost(host) ?: return false
        return domains.any { name == it || name.endsWith(".$it") }
    }

    fun blocks(host: String, mainFrame: Boolean, state: BrowserFilterState, extra: BrowserHostList): Boolean {
        if (mainFrame) return false
        if (state.bypass && state.site != null && state.pending == null) return false
        val name = cleanHost(host) ?: return false
        return domains.any { name == it || name.endsWith(".$it") } || extra.matches(name)
    }

    fun siteOf(url: String): String? {
        val clean = validatedBridgeAudioUrl(url)?.takeIf { it.isNotEmpty() && it == url } ?: return null
        val origin = desktopOrigin(clean) ?: return null
        return filterHost(origin.substringAfter("://").substringBefore(':'))
    }
}
