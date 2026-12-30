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
        val outcome = parseOutcome(json)
        val parsed = outcome.media
        if (parsed != null && parsed.hlsUrl == null) return parsed
        if (!audioOnly && !formatId.isNullOrBlank()) return parsed
        val hlsOnly = parsed
        com.michelle.raouf.fetch_jet.core.log.AppLog.d { "DirectMediaResolver: not a plain stream (-f $sel): ${outcome.reject}" }
        val h = outcome.rejectHeight
        if (outcome.reject.contains("protocol=") || outcome.reject.contains("playlist")) {
            val httpsSel = httpsFallbackSelector(h, audioOnly)
            val json2 = runYtDlpJson(url, httpsSel, headers) ?: return hlsOnly
            val outcome2 = parseOutcome(json2)
            val parsed2 = outcome2.media?.takeIf { it.hlsUrl == null }
            com.michelle.raouf.fetch_jet.core.log.AppLog.d {
                if (parsed2 != null) "DirectMediaResolver: https formats found with -f $httpsSel"
                else "DirectMediaResolver: still no plain stream (-f $httpsSel): ${outcome2.reject}"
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

    private data class ParseOutcome(
        val media: ResolvedMedia?,
        val reject: String = "",
        val rejectHeight: Int = 0
    )

    fun parse(output: String): ResolvedMedia? = parseOutcome(output).media

    @Suppress("UNCHECKED_CAST")
    private fun parseOutcome(output: String): ParseOutcome {
        val line = output.lineSequence().map { it.trim() }
            .firstOrNull { it.startsWith("{") && it.endsWith("}") }
            ?: output.trim()
        val root = try {
            MiniJson.parse(line) as? Map<String, Any?>
        } catch (_: Exception) {
            null
        } ?: return ParseOutcome(null, reject = "bad json (${line.take(60)})")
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
                val hdrs = (f["http_headers"] as? Map<String, Any?>)
                    ?.mapNotNull { (k, v) -> (v as? String)?.let { k to it } }?.toMap()
                    ?: emptyMap()
                return ParseOutcome(
                    ResolvedMedia(title, emptyList(), duration, hlsUrl = u, hlsHeaders = hdrs),
                    reject = "protocol=$protocol format=${f.getString("format_id")}",
                    rejectHeight = (f["height"] as? Number)?.toInt() ?: 0
                )
            }
        }
        val streams = ArrayList<ResolvedStream>(chosen.size)
        for (f in chosen) {
            val protocol = (f.getString("protocol") ?: "https").lowercase()
            val height = (f["height"] as? Number)?.toInt() ?: 0
            if (protocol != "https" && protocol != "http") {
                return ParseOutcome(null, reject = "protocol=$protocol format=${f.getString("format_id")}", rejectHeight = height)
            }
            val u = f.getString("url")?.takeIf { it.startsWith("http") }
                ?: return ParseOutcome(null, reject = "no url for format=${f.getString("format_id")}", rejectHeight = height)
            if (u.contains(".m3u8", true) || u.contains(".mpd", true)) {
                return ParseOutcome(null, reject = "playlist url format=${f.getString("format_id")}", rejectHeight = height)
            }
            val vcodec = f.getString("vcodec") ?: "none"
            val acodec = f.getString("acodec") ?: "none"
            val hdrs = (f["http_headers"] as? Map<String, Any?>)
                ?.mapNotNull { (k, v) -> (v as? String)?.let { k to it } }?.toMap() ?: emptyMap()
            val cookie = cookieHeader(f.getString("cookies"))
                .takeIf { it.isNotEmpty() && hdrs.keys.none { name -> name.equals("Cookie", true) } }
            streams.add(
                ResolvedStream(
                    url = u,
                    ext = f.getString("ext") ?: "mp4",
                    size = f.getLong("filesize") ?: f.getLong("filesize_approx") ?: -1L,
                    sizeExact = f.getLong("filesize") != null,
                    hasVideo = !vcodec.equals("none", true),
                    hasAudio = !acodec.equals("none", true),
                    headers = if (cookie == null) hdrs else hdrs + ("Cookie" to cookie),
                    height = height
                )
            )
        }
        if (streams.isEmpty() || streams.size > 2) {
            return ParseOutcome(null, reject = "${streams.size} streams")
        }
        return ParseOutcome(ResolvedMedia(title, streams, duration))
    }
}

/** Runs `yt-dlp -j -f <selector> <url>` and returns its JSON line, or null when the tool failed. */
expect suspend fun runYtDlpJson(
    url: String,
    selector: String,
    headers: Map<String, String>
): String?
