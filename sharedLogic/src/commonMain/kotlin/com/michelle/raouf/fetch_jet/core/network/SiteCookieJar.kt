package com.michelle.raouf.fetch_jet.core.network

/**
 * The browser's Cookie / Referer / User-Agent for each site, as the extension sent them with
 * a link, kept in memory only while the app runs (never written to disk). A link of the same
 * site typed or pasted later - the next lesson of a course, a quality picked again, a playlist
 * entry - then still opens pages that need the login.
 */
object SiteCookieJar {
    private val SHARED_HOSTS = setOf(
        "github.io", "gitlab.io", "herokuapp.com", "netlify.app", "vercel.app", "pages.dev",
        "workers.dev", "web.app", "firebaseapp.com", "appspot.com", "blogspot.com",
        "azurewebsites.net", "cloudfront.net", "amazonaws.com", "onrender.com", "glitch.me",
        "fly.dev", "neocities.org", "wordpress.com", "tumblr.com", "ngrok.io", "ngrok-free.app"
    )

    // Copy-on-write map: reads need no lock, a lost write only re-saves the same site.
    @kotlin.concurrent.Volatile
    private var bySite: Map<String, Map<String, String>> = emptyMap()

    /** "www.udemy.com" and "udemy.com" are one site; "m.youtube.com" / "youtu.be" -> "youtube.com". */
    private val ipv4 = Regex("""^\d{1,3}(\.\d{1,3}){3}(:\d+)?$""")

    fun siteOf(url: String): String {
        val authority = url.substringAfter("://", "").substringBefore('/').substringBefore('?')
            .substringBefore('#').substringAfterLast('@').lowercase()
        // An address, localhost or a port on it is its own site: never share a cookie jar slot with another one.
        if (authority.startsWith("[") || ipv4.matches(authority) || authority == "localhost" || authority.startsWith("localhost:")) return authority
        val host = authority.substringBefore(':').removePrefix("www.").removePrefix("m.")
        if (host == "youtu.be") return "youtube.com"
        val parts = host.split('.')
        // Hosting domains where every sub-domain is someone else's site: keep one more label.
        if (parts.size >= 3 && parts.takeLast(2).joinToString(".") in SHARED_HOSTS) {
            return parts.takeLast(3).joinToString(".")
        }
        // keep the last two labels (three for co.uk-style suffixes)
        return when {
            parts.size <= 2 -> host
            parts[parts.size - 2].length <= 3 && parts.size >= 3 -> parts.takeLast(3)
                .joinToString(".")

            else -> parts.takeLast(2).joinToString(".")
        }
    }

    /** Remembers the headers that came with [url] (only those worth keeping). */
    fun remember(url: String, headers: Map<String, String>) {
        val keep = headers.filterKeys {
            it.equals("Cookie", true) || it.equals(
                "Referer",
                true
            ) || it.equals("User-Agent", true)
        }
            .filterValues { it.isNotBlank() }
        if (keep.none { it.key.equals("Cookie", true) }) return
        val site = origin(url) ?: return
        bySite = bySite + (site to keep)
    }

    /** Sites where the browser's cookie made yt-dlp see *less* (Facebook logged in): use none. */
    @kotlin.concurrent.Volatile
    private var cookieHurts: Set<String> = emptySet()

    fun markCookieUnhelpful(url: String) {
        siteOf(url).ifBlank { return }.let { cookieHurts = cookieHurts + it }
    }

    fun cookieUnhelpful(url: String): Boolean = siteOf(url) in cookieHurts

    /** [headers] minus Cookie/Referer when this site is known to do worse with them. */
    fun effective(url: String, headers: Map<String, String>): Map<String, String> =
        if (cookieUnhelpful(url)) headers.filterKeys {
            !it.equals(
                "Cookie",
                true
            ) && !it.equals("Referer", true)
        } else headers

    /** Headers remembered for [url]'s site, or [fallback] when none. */
    fun headersFor(url: String, fallback: Map<String, String> = emptyMap()): Map<String, String> {
        if (cookieUnhelpful(url)) return effective(url, fallback)
        if (fallback.any { it.key.equals("Cookie", true) }) return fallback
        val site = origin(url) ?: return fallback
        val saved = bySite[site] ?: return fallback
        // Referer of the saved page may not fit this link: keep the site's root instead.
        val root = saved["Referer"]?.let { r ->
            r.substringBefore("://") + "://" + r.substringAfter("://").substringBefore('/') + "/"
        }
        return buildMap {
            putAll(fallback)
            saved["Cookie"]?.let { put("Cookie", it) }
            if (!containsKey("Referer")) root?.let { put("Referer", it) }
            saved["User-Agent"]?.let { if (!containsKey("User-Agent")) put("User-Agent", it) }
        }
    }

    private fun origin(url: String): String? {
        val server = CapturedHeaders.serverOf(url) ?: return null
        return url.substringBefore("://").lowercase() + "://" + server
    }

    fun clear() {
        bySite = emptyMap()
    }
}
