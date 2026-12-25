package com.michelle.raouf.fetch_jet.core.network

import io.ktor.client.plugins.api.Send
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import io.ktor.util.AttributeKey

/**
 * Extra headers the browser extension saw on the real request (a token, an Authorization).
 * They are logins: they go only to the server the browser sent them to. [SCOPE] travels with a
 * task's headers and names that server and those headers; [CapturedHeaderGuard] removes it before
 * a request leaves, and removes the named headers from a request to any other server.
 */
object CapturedHeaders {
    const val SCOPE = "X-FetchJet-Header-Scope"

    private const val MAX_COUNT = 20
    private const val MAX_VALUE = 8 * 1024
    private const val MAX_TOTAL = 16 * 1024
    private val NAMED = setOf("authorization", "origin", "accept-language")
    private val REFUSED_PREFIXES = listOf(
        "x-browser-", "x-client-", "x-chrome-", "x-edge-", "x-firefox-", "x-devtools-", "x-fetchjet", "x-forwarded-"
    )
    private val NAME = Regex("^[A-Za-z0-9_.-]{1,80}$")

    fun accepts(name: String): Boolean {
        val lower = name.lowercase()
        return NAME.matches(name) &&
            (lower in NAMED || lower.startsWith("x-") && REFUSED_PREFIXES.none { lower.startsWith(it) })
    }

    fun isLogin(name: String): Boolean = accepts(name) && !name.equals(HttpHeaders.AcceptLanguage, true) &&
        !name.equals(HttpHeaders.Origin, true)

    fun fromJson(value: Any?): Map<String, String> = (value as? Map<*, *>).orEmpty().entries.mapNotNull { (k, v) ->
        if (k is String && v is String) k to v else null
    }.toMap()

    /** The accepted ones of [headers], scoped to [url]'s server; empty for a non-web link. */
    fun scoped(url: String, headers: Map<String, String>): Map<String, String> {
        if (headers.isEmpty()) return emptyMap()
        val server = originOf(url) ?: return emptyMap()
        var total = 0
        val kept = LinkedHashMap<String, String>()
        for ((name, raw) in headers) {
            val value = raw.trim()
            if (kept.size >= MAX_COUNT || !accepts(name) || value.isEmpty() || value.length > MAX_VALUE) continue
            if (value.any { it < ' ' && it != '\t' } || total + value.length > MAX_TOTAL) continue
            total += value.length
            kept[name] = value
        }
        if (kept.isEmpty()) return emptyMap()
        return kept + (SCOPE to server + "|" + kept.keys.joinToString(","))
    }

    /** For a program that cannot keep headers to one server (yt-dlp): none of the captured ones. */
    fun strip(headers: Map<String, String>): Map<String, String> {
        val named = headers[SCOPE]?.substringAfter('|')?.split(',')?.toSet() ?: return headers
        return headers.filterKeys { it != SCOPE && it !in named }
    }

    /** Include the scheme; a host/port alone does not establish an HTTP origin. */
    fun originOf(url: String): String? =
        serverOf(url)?.let { url.substringBefore("://").lowercase() + "://" + it }

    fun serverOf(url: String): String? {
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return null
        return runCatching { Url(url).let { "${it.host.lowercase()}:${it.port}" } }.getOrNull()
    }
}

private val RequestOrigin = AttributeKey<Pair<Url, Set<String>>>("FetchJetRequestOrigin")

internal fun io.ktor.client.request.HttpRequestBuilder.bindRequestHeaders(names: Set<String>) {
    if (names.isNotEmpty()) attributes.put(RequestOrigin, url.build() to names)
}

internal fun Url.sameOriginAs(other: Url) =
    protocol == other.protocol && host.equals(other.host, ignoreCase = true) && port == other.port

private val HeaderScope = AttributeKey<String>("FetchJetHeaderScope")

/** Runs on every hop of a redirect, which copies the attributes: the first scope stays known. */
internal val CapturedHeaderGuard = createClientPlugin("FetchJetCapturedHeaders") {
    on(Send) { request ->
        request.attributes.getOrNull(RequestOrigin)?.let { (origin, names) ->
            if (!origin.sameOriginAs(request.url.build())) names.forEach { request.headers.remove(it) }
        }
        request.headers[CapturedHeaders.SCOPE]?.let {
            request.attributes.put(HeaderScope, it)
            request.headers.remove(CapturedHeaders.SCOPE)
        }
        val scope = request.attributes.getOrNull(HeaderScope)
        // Old authority-only scopes cannot prove the original scheme: fail closed.
        if (scope != null && CapturedHeaders.originOf(request.url.buildString()) != scope.substringBefore('|')) {
            scope.substringAfter('|').split(',').forEach { request.headers.remove(it) }
        }
        proceed(request)
    }
}
