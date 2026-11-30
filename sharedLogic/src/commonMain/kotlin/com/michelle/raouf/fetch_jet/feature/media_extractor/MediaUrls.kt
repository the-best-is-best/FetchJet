package com.michelle.raouf.fetch_jet.feature.media_extractor

import io.ktor.http.decodeURLQueryComponent

/** Link spellings of the video sites, reduced to one canonical form. */
object MediaUrls {
    private val ytId = Regex("""^[A-Za-z0-9_-]{11}$""")

    /** The 11-character video id of any YouTube link, or null when it is not a single video. */
    fun youTubeVideoId(url: String): String? {
        val u = url.trim()
        val host = u.substringAfter("://", "").substringBefore('/').substringBefore('?').lowercase()
        if (!host.endsWith("youtube.com") && host != "youtu.be" && !host.endsWith("youtube-nocookie.com")) return null
        val pathAndQuery = u.substringAfter("://", "").substringAfter('/', "")
        val path = pathAndQuery.substringBefore('?').substringBefore('#')
        val query = pathAndQuery.substringAfter('?', "").substringBefore('#')
        fun check(s: String?) = s?.takeIf { ytId.matches(it) }
        if (host == "youtu.be") return check(path.substringBefore('/'))
        val segs = path.split('/').filter { it.isNotBlank() }
        if (segs.size >= 2 && segs[0] in setOf(
                "shorts",
                "live",
                "embed",
                "v"
            )
        ) return check(segs[1])
        if (segs.firstOrNull() == "watch" || segs.isEmpty()) {
            return query.split('&').firstOrNull { it.startsWith("v=") }?.substringAfter("v=")
                ?.let { check(it) }
        }
        return null
    }

    /** One spelling per video for caches: YouTube → watch?v=ID, everything else trimmed as is. */
    fun canonical(url: String): String =
        youTubeVideoId(url)?.let { "https://www.youtube.com/watch?v=$it" } ?: url.trim()

    /** The HLS / DASH link a player page carries in its query (?manifest=https%3A...m3u8). */
    fun streamInside(url: String): String? =
        url.substringAfter('?', "").split('&', '#')
            .map { part -> part.substringAfter('=', "") }
            .map { runCatching { it.decodeURLQueryComponent() }.getOrDefault(it) }
            .firstOrNull {
                (it.startsWith("https://", true) || it.startsWith("http://", true)) &&
                        (MediaDrm.looksLikeHls(it) || MediaDrm.looksLikeDash(it))
            }

    private val pageAssetExts = setOf(
        "css", "js", "mjs", "html", "htm", "php", "asp", "aspx", "json", "xml", "txt",
        "svg", "png", "jpg", "jpeg", "gif", "webp", "ico", "avif", "bmp",
        "woff", "woff2", "ttf", "otf", "eot", "map", "wasm",
    )

    fun isPageAsset(ext: String?, url: String): Boolean {
        val e = ext?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            ?: url.substringBefore('?').substringBefore('#').substringAfterLast('/').substringAfterLast('.', "").lowercase()
        return e in pageAssetExts
    }
}
