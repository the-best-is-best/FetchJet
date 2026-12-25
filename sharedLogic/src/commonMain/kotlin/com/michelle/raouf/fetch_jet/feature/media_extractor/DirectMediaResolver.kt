package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.core.util.MiniJson
import com.michelle.raouf.fetch_jet.core.util.getLong
import com.michelle.raouf.fetch_jet.core.util.getObjectArray
import com.michelle.raouf.fetch_jet.core.util.getString

/** One plain HTTP(S) stream of a video page: a file FetchJet's own engine can fetch in pieces. */
data class ResolvedStream(
    val url: String,
    val ext: String,
    val size: Long,
    /** False when [size] is yt-dlp's estimate (`filesize_approx`): the real length must be asked from the server. */
    val sizeExact: Boolean = true,
    val hasVideo: Boolean,
    val hasAudio: Boolean,
    val headers: Map<String, String>,
    val height: Int = 0
)

data class ResolvedMedia(
    val title: String?,
    val streams: List<ResolvedStream>,
    val durationSeconds: Long,
    val hlsUrl: String? = null,
    val hlsHeaders: Map<String, String> = emptyMap()
)

/**
 * yt-dlp as a *resolver only*: `-j -f <selector>` gives the direct stream URL(s) for the
 * chosen quality; the download itself is done by [com.michelle.raouf.fetch_jet.core.network.PieceDownloader]
 * (several connections, pause/resume, piece map) and the merge by the local ffmpeg.
 * Returns null when the page needs yt-dlp's own downloader (HLS/DASH fragments, DRM…).
 */
object DirectMediaResolver {
    /** The selector yt-dlp gets, same choices as the download path. */
    fun selector(formatId: String?, audioOnly: Boolean, container: String = "mp4"): String = when {
        formatId.isNullOrBlank() -> if (audioOnly) "bestaudio/best" else defaultVideoSelector(container)
        audioOnly -> "$formatId/bestaudio/best"
        else -> videoWithAudioSelector(formatId, strict = true, container = container)
    }

    suspend fun resolve(
        url: String,
        formatId: String?,
        audioOnly: Boolean,
        headers: Map<String, String>,
        container: String = "mp4"
    ): ResolvedMedia? {
        val sel = selector(formatId, audioOnly, container)
        val json = runYtDlpJson(url, sel, headers)
        if (json == null) {
            com.michelle.raouf.fetch_jet.core.log.AppLog.d { "DirectMediaResolver: yt-dlp gave no JSON for -f $sel" }
            return null
        }
        val parsed = parse(json)
        if (parsed != null && parsed.hlsUrl == null) return parsed
        if (!audioOnly && !formatId.isNullOrBlank()) return parsed
        val hlsOnly = parsed
        com.michelle.raouf.fetch_jet.core.log.AppLog.d { "DirectMediaResolver: not a plain stream (-f $sel): $lastReject" }
        // The chosen format is an HLS/DASH manifest (Android's yt-dlp often picks the iOS
        // client's m3u8 itags): ask for the same picture size as plain https files instead.
        val h = lastRejectHeight
        if (lastReject.contains("protocol=") || lastReject.contains("playlist")) {
            val httpsSel = httpsFallbackSelector(h, audioOnly)
            val json2 = runYtDlpJson(url, httpsSel, headers) ?: return hlsOnly
            val parsed2 = parse(json2)?.takeIf { it.hlsUrl == null }
            com.michelle.raouf.fetch_jet.core.log.AppLog.d {
                if (parsed2 != null) "DirectMediaResolver: https formats found with -f $httpsSel"
                else "DirectMediaResolver: still no plain stream (-f $httpsSel): $lastReject"
            }
            return parsed2 ?: hlsOnly
        }
        return hlsOnly
    }

    /** The page's HLS stream of the same picture size, for when its plain file link is refused. */
    suspend fun resolveHls(url: String, height: Int, headers: Map<String, String>): ResolvedMedia? {
        val json = runYtDlpJson(url, hlsFallbackSelector(height), headers) ?: return null
        return parse(json)?.takeIf { it.hlsUrl != null }
    }

    private val COOKIE_ATTRIBUTES =
        setOf("domain", "path", "expires", "secure", "version", "max-age", "httponly", "samesite")

    fun cookieHeader(cookies: String?): String = cookies.orEmpty().split(';')
        .mapNotNull { part ->
            val name = part.substringBefore('=', "").trim()
            if (name.isEmpty() || name.lowercase() in COOKIE_ATTRIBUTES) return@mapNotNull null
            "$name=${part.substringAfter('=').trim().removeSurrounding("\"")}"
        }
        .joinToString("; ")

    /** Why the last [parse] said no (for the log), and the rejected format's height. */
    private var lastReject: String = ""
    private var lastRejectHeight: Int = 0

    @Suppress("UNCHECKED_CAST")
    fun parse(output: String): ResolvedMedia? {
        val line = output.lineSequence().map { it.trim() }
            .firstOrNull { it.startsWith("{") && it.endsWith("}") }
            ?: output.trim()
        val root = try {
            MiniJson.parse(line) as? Map<String, Any?>
        } catch (_: Exception) {
            null
        } ?: run { lastReject = "bad json (${line.take(60)})"; return null }
        val title = root.getString("title")
        val duration = root.getLong("duration") ?: 0L
        val chosen: List<Map<String, Any?>> = root.getObjectArray("requested_formats")
            ?.takeIf { it.isNotEmpty() }
            ?: listOf(root)
        if (chosen.size == 1) {
            val f = chosen[0]
            val protocol = (f.getString("protocol") ?: "").lowercase()
            val u = f.getString("url")
            if (protocol.startsWith("m3u8") && u != null && u.startsWith("http")) {
                lastReject = "protocol=$protocol format=${f.getString("format_id")}"
                lastRejectHeight = (f["height"] as? Number)?.toInt() ?: 0
                val hdrs = (f["http_headers"] as? Map<String, Any?>)
                    ?.mapNotNull { (k, v) -> (v as? String)?.let { k to it } }?.toMap()
                    ?: emptyMap()
                return ResolvedMedia(title, emptyList(), duration, hlsUrl = u, hlsHeaders = hdrs)
            }
        }
        val streams = chosen.map { f ->
            val protocol = (f.getString("protocol") ?: "https").lowercase()
            lastRejectHeight = (f["height"] as? Number)?.toInt() ?: 0
            if (protocol != "https" && protocol != "http") {
                lastReject = "protocol=$protocol format=${f.getString("format_id")}"; return null
            }
            val u = f.getString("url")?.takeIf { it.startsWith("http") } ?: run {
                lastReject = "no url for format=${f.getString("format_id")}"; return null
            }
            if (u.contains(".m3u8", true) || u.contains(".mpd", true)) {
                lastReject = "playlist url format=${f.getString("format_id")}"; return null
            }
            val vcodec = f.getString("vcodec") ?: "none"
            val acodec = f.getString("acodec") ?: "none"
            val hdrs = (f["http_headers"] as? Map<String, Any?>)
                ?.mapNotNull { (k, v) -> (v as? String)?.let { k to it } }?.toMap() ?: emptyMap()
            val cookie = cookieHeader(f.getString("cookies"))
                .takeIf { it.isNotEmpty() && hdrs.keys.none { name -> name.equals("Cookie", true) } }
            ResolvedStream(
                url = u,
                ext = f.getString("ext") ?: "mp4",
                size = f.getLong("filesize") ?: f.getLong("filesize_approx") ?: -1L,
                sizeExact = f.getLong("filesize") != null,
                hasVideo = !vcodec.equals("none", true),
                hasAudio = !acodec.equals("none", true),
                headers = if (cookie == null) hdrs else hdrs + ("Cookie" to cookie),
                height = (f["height"] as? Number)?.toInt() ?: 0
            )
        }
        if (streams.isEmpty() || streams.size > 2) {
            lastReject = "${streams.size} streams"; return null
        }
        return ResolvedMedia(title, streams, duration)
    }
}

/** Runs `yt-dlp -j -f <selector> <url>` and returns its JSON line, or null when the tool failed. */
expect suspend fun runYtDlpJson(
    url: String,
    selector: String,
    headers: Map<String, String>
): String?
