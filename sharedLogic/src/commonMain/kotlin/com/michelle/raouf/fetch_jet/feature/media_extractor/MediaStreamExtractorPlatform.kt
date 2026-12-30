package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.core.network.CapturedHeaders
import com.michelle.raouf.fetch_jet.core.network.NetworkSettings
import com.michelle.raouf.fetch_jet.domain.model.MediaQualityEntry
import kotlin.concurrent.Volatile

expect suspend fun resolvePlatformStream(url: String): String?
internal expect suspend fun resolveRedditShareInBrowser(url: String): String?

/** The reason the last inspection failed, as the media engine printed it; null when unknown. */
expect fun lastMediaInspectionError(): String?

/**
 * yt-dlp "--add-headers Key:Value" pairs for the captured browser headers. The Cookie is left
 * out for YouTube: yt-dlp's own YouTube client does the sign-in dance itself, and a raw Cookie
 * header there makes it answer "no formats" (it needs a cookie *file*, not a header).
 */
fun ytDlpHeaderArgs(
    headers: Map<String, String>,
    url: String = "",
    redditBrowserCookie: String? = null
): List<String> = buildList {
    val host = url.substringAfter("://", "").substringBefore('/').lowercase()
    val youtube =
        host.endsWith("youtube.com") || host.endsWith("youtu.be") || host.endsWith("googlevideo.com")
    val captured = CapturedHeaders.strip(headers)
    val withSession = if (isRedditSessionOrigin(url)) {
        val cookie = captured.entries.firstOrNull { it.key.equals("Cookie", ignoreCase = true) }
        val session = redditSessionCookie(headers, url, redditBrowserCookie)
        if (session == null || session == cookie?.value) captured
        else captured.filterKeys { !it.equals("Cookie", ignoreCase = true) } + ("Cookie" to session)
    } else {
        captured
    }
    withSession.forEach { (k, v) ->
        if (youtube && k.equals("Cookie", true)) return@forEach
        if (k.isNotBlank() && v.isNotBlank() && !k.contains(':') &&
            !k.contains('\n') && !k.contains('\r') && !v.contains('\n') && !v.contains('\r')
        ) {
            add("--add-headers"); add("$k:$v")
        }
    }
}

/**
 * The Cookie string to use for a Reddit link: a captured one, the in-app browser's, or the saved
 * sign-in, preferring one that holds a real `reddit_session`. yt-dlp's Reddit extractor reads the
 * login from its cookie jar (a `--cookies` file), not from a Cookie header, so callers also write it
 * to a cookie file.
 */
internal fun redditSessionCookie(
    headers: Map<String, String>,
    url: String,
    redditBrowserCookie: String? = null
): String? {
    if (!isRedditSessionOrigin(url)) return null
    val captured = CapturedHeaders.strip(headers).entries
        .firstOrNull { it.key.equals("Cookie", ignoreCase = true) }?.value
    val saved = NetworkSettings.cookieFor("www.reddit.com")?.cookie
    return listOf(captured, redditBrowserCookie, saved).firstOrNull(::hasRedditSession)
        ?: captured ?: saved
}

/** Netscape cookie-file lines (what yt-dlp's `--cookies` reads) for a `a=b; c=d` Cookie string. */
internal fun redditNetscapeCookies(cookie: String, expiresAt: Long): String = buildString {
    appendLine("# Netscape HTTP Cookie File")
    cookie.split(';').forEach { part ->
        val name = part.substringBefore('=').trim()
        val value = part.substringAfter('=', "").trim()
        if (name.isNotEmpty() && '=' in part && name.none { it.isWhitespace() } &&
            '\t' !in value && '\n' !in value && '\r' !in value
        ) appendLine(".reddit.com\tTRUE\t/\tTRUE\t$expiresAt\t$name\t$value")
    }
}

internal fun isRedditSessionOrigin(url: String): Boolean =
    url.startsWith("https://", ignoreCase = true) && CapturedHeaders.serverOf(url) == "www.reddit.com:443"

private fun hasRedditSession(cookie: String?): Boolean = cookie?.split(';')?.any {
    val part = it.trim()
    part.startsWith("reddit_session=") && part.substringAfter('=').isNotBlank()
} == true

/**
 * [requestHeaders]: Cookie / Referer / User-Agent the browser extension captured for the page.
 * Passed to yt-dlp (--add-headers) so sites that need a login (Udemy, Vimeo private ...) work.
 */
expect suspend fun inspectPlatformQualities(
    url: String,
    requestHeaders: Map<String, String> = emptyMap()
): List<MediaQualityEntry>

/**
 * The last "ERROR:" line yt-dlp printed, per output folder (one task = one folder), so a failed
 * download can say *why* instead of "the media tool reported a failure".
 */
object MediaToolErrors {
    private val byDir = kotlinx.coroutines.flow.MutableStateFlow<Map<String, String>>(emptyMap())
    fun clear(dir: String) {
        while (true) {
            val prev = byDir.value
            if (byDir.compareAndSet(prev, prev - dir)) break
        }
    }

    fun record(dir: String, line: String) {
        val t = line.trim()
        if (t.startsWith("ERROR", ignoreCase = true) || t.contains(": error:")) {
            val value = t.take(300)
            while (true) {
                val prev = byDir.value
                if (byDir.compareAndSet(prev, prev + (dir to value))) break
            }
        }
    }

    fun last(dir: String): String? = byDir.value[dir]
}

expect suspend fun downloadMediaWithPlatformTool(
    url: String,
    destinationDir: String,
    fileName: String,
    formatId: String?,
    clipStart: String? = null,
    clipEnd: String? = null,
    /**
     * true: download the whole video at full speed and cut it locally afterwards
     * (MediaClipCut.kt). false: --download-sections, which only
     * fetches the part but through ffmpeg on one connection that YouTube throttles.
     */
    clipByCutting: Boolean = false,
    speedLimitBytesPerSec: Long = 0L,
    speedLimitProvider: (() -> Long)? = null,
    onProgress: (Float, Long, Long, Long, String?) -> Unit,
    /** After the download: (step label, fraction 0..1 or -1 when unknown). See PostProcessTracker. */
    onPostProcess: ((String, Float) -> Unit)? = null,
    /** Cookie / Referer / User-Agent from the browser extension (see [inspectPlatformQualities]). */
    requestHeaders: Map<String, String> = emptyMap(),
    boundaryProbe: Boolean = false
): Boolean
