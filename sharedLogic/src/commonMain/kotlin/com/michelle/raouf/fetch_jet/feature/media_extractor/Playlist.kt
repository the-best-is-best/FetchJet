package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.michelle.raouf.fetch_jet.core.util.MiniJson
import com.michelle.raouf.fetch_jet.domain.model.isAudioOnly
import com.michelle.raouf.fetch_jet.core.util.getArray
import com.michelle.raouf.fetch_jet.core.util.getLong
import com.michelle.raouf.fetch_jet.core.util.getString
import com.tbib.kmp_localization.LocalizationManager

data class PlaylistEntry(
    val index: Int,
    val title: String,
    val url: String,
    val durationSeconds: Long = 0L,
    val isSelected: Boolean = true,
    /** yt-dlp gave the video's name (false: only its id, e.g. SoundCloud's personal lists). */
    val titled: Boolean = true,
    /** Already in the downloads list (finished or not): left unticked. */
    val downloadedBefore: Boolean = false,
    /** Bytes for the chosen quality; -1 = not read yet, -2 = could not be read. */
    val size: Long = -1L,
    /** A private / deleted video the list still names, or one that gave no quality: left unticked. */
    val unavailable: Boolean = false,
    /** "Check" of a saved playlist: this video is already in it and cannot be ticked. */
    val locked: Boolean = false,
    val fileName: String = "",
    val imageWidth: Int = 0,
    val imageHeight: Int = 0,
)

val PlaylistEntry.isFile: Boolean get() = fileName.isNotBlank()

fun PlaylistEntry.shownName(fromBrowser: Boolean): String = when {
    isFile -> fileName
    fromBrowser -> "$title.mp4"
    else -> title
}

fun PlaylistEntry.fileTag(): String {
    val ext = fileName.trim().substringAfterLast('.', "")
    return if (ext.isNotEmpty() && ext.length <= 5 && ext.all { it.isLetterOrDigit() && it.code < 128 })
        ext.uppercase() + if (imageWidth > 0 && imageHeight > 0) " · " + imageWidth + "×" + imageHeight else ""
    else LocalizationManager.Strings.linkTagFile
}

/** "Select all" ticks only these: not a video downloaded before, gone, or already in the playlist. */
val PlaylistEntry.selectableByAll: Boolean get() = !unavailable && !locked && !downloadedBefore

/** Every video "Select all" would tick is ticked (the button then offers "Select none"). */
val MediaPlaylist.allTicked: Boolean
    get() = entries.any { it.isSelected } && entries.filter { it.selectableByAll }.all { it.isSelected }

val MediaPlaylist.anySelectable: Boolean
    get() = entries.any { it.selectableByAll }

fun playlistDoneText(title: String, done: Int, failed: Int): String {
    val s = LocalizationManager.Strings
    val count = s.sysPlaylistDoneCount.replace("%1", title).replace("%2", done.toString())
    return if (failed > 0) count + " · " + s.sysPlaylistDoneFailed.replace("%1", failed.toString()) else count
}

fun playlistStartText(playlist: MediaPlaylist?, count: Int, scheduled: Boolean): String {
    val s = LocalizationManager.Strings
    return when {
        playlist?.photoPost == true -> if (scheduled) s.scheduleFiles(count) else s.downloadFiles(count)
        scheduled -> s.scheduleVideos(count)
        else -> s.downloadVideos(count)
    }
}

private val HEIGHT = Regex("""(\d{3,4})p""")

/**
 * The size of one video for a playlist quality, from that video's own qualities: the largest
 * height not above the cap (any height for Best), the biggest file at that height; the
 * biggest sound-only file for Audio. -2 when nothing fits or no size is known.
 */
fun playlistSizeFor(
    quality: PlaylistQuality,
    qualities: List<com.michelle.raouf.fetch_jet.domain.model.MediaQualityEntry>
): Long {
    val known = qualities.filter { it.size > 0 }
    if (quality == PlaylistQuality.AUDIO) {
        return known.filter { it.isAudioOnly }.maxOfOrNull { it.size } ?: -2L
    }
    val cap = when (quality) {
        PlaylistQuality.P1080 -> 1080
        PlaylistQuality.P720 -> 720
        PlaylistQuality.P480 -> 480
        PlaylistQuality.P360 -> 360
        else -> Int.MAX_VALUE
    }
    val videos = known.filter { !it.isAudioOnly }
        .mapNotNull { q -> HEIGHT.find(q.qualityLabel)?.groupValues?.get(1)?.toIntOrNull()?.let { it to q } }
        .filter { it.first <= cap }
    val best = videos.maxOfOrNull { it.first } ?: return -2L
    return videos.filter { it.first == best }.maxOf { it.second.size }
}


/** Marks the videos that are already in the downloads list and leaves them unticked. */
fun MediaPlaylist.markDownloadedBefore(known: List<String>): MediaPlaylist {
    val keys = known.map { MediaUrls.canonical(it).lowercase() }.toSet()
    if (keys.isEmpty()) return this
    return copy(entries = entries.map { e ->
        if (MediaUrls.canonical(e.url).lowercase() in keys) e.copy(downloadedBefore = true, isSelected = false) else e
    })
}

data class MediaPlaylist(
    val title: String,
    val entries: List<PlaylistEntry>,
    /** Read by the browser extension: the entries are the videos' own stream links. */
    val fromBrowser: Boolean = false,
    /** The folder the videos go into, under the chosen one; null = the title, "" = none. */
    val folderName: String? = null,
    /** The pictures (and music) of a photo post: files, not videos. */
    val photoPost: Boolean = false,
    val imageAlbumCoverage: GalleryAlbumCoverage? = null,
)

/**
 * The videos of a playlist / channel link, read with `yt-dlp --flat-playlist -J` (titles and
 * links only, no formats: fast even for hundreds of videos). null = not a playlist.
 */
expect suspend fun inspectPlatformPlaylist(
    url: String,
    headers: Map<String, String>
): MediaPlaylist?

/**
 * A bare YouTube channel link ("youtube.com/@name") lists the channel's tabs; its videos are
 * under ".../videos".
 */
fun normalizePlaylistUrl(url: String): String {
    val u = url.trim()
    val lower = u.lowercase()
    if (!lower.contains("youtube.com")) return u
    val path = u.substringBefore('?').substringBefore('#').trimEnd('/')
    val afterHost = path.substringAfter("youtube.com", "")
    val segments = afterHost.split('/').filter { it.isNotBlank() }
    val isChannelRoot = when {
        segments.size == 1 && segments[0].startsWith("@") -> true
        segments.size == 2 && segments[0].lowercase() in listOf("channel", "c", "user") -> true
        else -> false
    }
    return if (isChannelRoot) "$path/videos" else u
}

/**
 * A YouTube channel's videos (`/@name`, `/channel/`, `/c/`, `/user/`, with or without `/videos`):
 * yt-dlp lists them newest first. A playlist (`list=`) keeps its own order.
 */
fun isChannelVideosUrl(url: String): Boolean {
    val u = url.trim().lowercase()
    if (!u.contains("youtube.com") || u.contains("list=")) return false
    val segments = u.substringBefore('?').substringBefore('#').substringAfter("youtube.com", "")
        .split('/').filter { it.isNotBlank() }
    val first = segments.firstOrNull() ?: return false
    val rest = when {
        first.startsWith("@") -> segments.drop(1)
        first in listOf("channel", "c", "user") && segments.size >= 2 -> segments.drop(2)
        else -> return false
    }
    return rest.isEmpty() || rest == listOf("videos")
}

/** Links that are (or may be) a list of videos rather than one video. */
fun looksLikePlaylistUrl(url: String): Boolean {
    val u = url.trim().lowercase()
    val youtube = u.contains("youtube.com") || u.contains("youtu.be")
    return u.contains("list=") ||
            u.contains("/playlist") ||
            (youtube && (u.contains("/@") || u.contains("/channel/") || u.contains("/c/") || u.contains(
                "/user/"
            ))) ||
            (u.contains("soundcloud.com") && u.contains("/sets/"))
}

/**
 * A list the browser extension already read (a Udemy course: `{title, entries: [{title, url, fileName?}]}`
 * in the request's `playlist`), shown like a playlist without asking yt-dlp.
 */
fun parseExternalPlaylist(raw: Any?): MediaPlaylist? {
    @Suppress("UNCHECKED_CAST")
    val root = raw as? Map<String, Any?> ?: return null
    val entries = (root["entries"] as? List<*>).orEmpty().take(2000).mapNotNull { e ->
        @Suppress("UNCHECKED_CAST")
        val m = e as? Map<String, Any?> ?: return@mapNotNull null
        val url = m.getString("url")?.trim().orEmpty()
        if (!url.startsWith("https://", true) && !url.startsWith(
                "http://",
                true
            )
        ) return@mapNotNull null
        Triple(m.getString("title")?.trim().orEmpty().take(200), url, m.getString("fileName")?.trim().orEmpty().take(240))
    }.mapIndexed { i, (title, url, fileName) ->
        PlaylistEntry(index = i, title = title.ifBlank { fileName.ifBlank { "Video ${i + 1}" } }, url = url, fileName = fileName)
    }
    if (entries.isEmpty()) return null
    val title = root.getString("title")?.trim()?.take(200)?.ifBlank { null }
        ?: LocalizationManager.Strings.sysPlaylistFallbackTitle
    return MediaPlaylist(title, entries, fromBrowser = true)
}

/** Parses yt-dlp's `-J --flat-playlist` answer. */
fun parsePlaylistJson(output: String): MediaPlaylist? {
    val line =
        output.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("{") } ?: return null

    @Suppress("UNCHECKED_CAST")
    val root = try {
        MiniJson.parse(line) as? Map<String, Any?>
    } catch (_: Exception) {
        null
    } ?: return null
    val rawEntries = root.getArray("entries") ?: return null
    if (root["fetchjet_photo_post"] == true) return photoPostPlaylist(root, rawEntries)
    val entries = mutableListOf<PlaylistEntry>()
    for (raw in rawEntries) {
        @Suppress("UNCHECKED_CAST")
        val e = raw as? Map<String, Any?> ?: continue
        // A channel link lists its tabs ("Videos", "Shorts"...) as sub-playlists, not videos.
        if (e.getString("_type") == "playlist" || e.getString("ie_key") == "YoutubeTab") continue
        val title = e.getString("title")?.trim().orEmpty()
        // Removed videos stay in playlists as placeholders.
        if (title == "[Private video]" || title == "[Deleted video]") continue
        val id = e.getString("id").orEmpty()
        val link = listOfNotNull(e.getString("url"), e.getString("webpage_url"))
            .firstOrNull { it.startsWith("http", ignoreCase = true) }
            ?: if (id.isNotBlank() && (e.getString("ie_key") ?: "").equals(
                    "Youtube",
                    ignoreCase = true
                )
            )
                "https://www.youtube.com/watch?v=$id" else null
        if (link.isNullOrBlank()) continue
        val duration = e.getLong("duration") ?: 0L
        val youtube = (e.getString("ie_key") ?: "").equals("Youtube", ignoreCase = true) || MediaUrls.youTubeVideoId(link) != null
        val unavailable = youtube && title.isBlank() && duration <= 0L
        entries.add(
            PlaylistEntry(
                index = entries.size,
                title = title.ifBlank { id.ifBlank { "Video ${entries.size + 1}" } },
                url = link,
                durationSeconds = duration,
                titled = title.isNotBlank(),
                isSelected = !unavailable,
                unavailable = unavailable
            )
        )
    }
    if (entries.isEmpty()) return null
    val title = root.getString("title")?.trim()?.ifBlank { null }
        ?: LocalizationManager.Strings.sysPlaylistFallbackTitle
    return MediaPlaylist(title, entries)
}

/** Choices offered for a whole playlist (the formats of every video are not inspected). */
enum class PlaylistQuality(
    private val baseLabel: String,
    val formatSelector: String,
    val extension: String
) {
    BEST("Best", "bestvideo[ext=mp4]+bestaudio[ext=m4a]/bestvideo+bestaudio/best", "mp4"),
    P1080(
        "1080p",
        "bestvideo[height<=1080][ext=mp4]+bestaudio[ext=m4a]/bestvideo[height<=1080]+bestaudio/best[height<=1080]/best",
        "mp4"
    ),
    P720(
        "720p",
        "bestvideo[height<=720][ext=mp4]+bestaudio[ext=m4a]/bestvideo[height<=720]+bestaudio/best[height<=720]/best",
        "mp4"
    ),
    P480(
        "480p",
        "bestvideo[height<=480][ext=mp4]+bestaudio[ext=m4a]/bestvideo[height<=480]+bestaudio/best[height<=480]/best",
        "mp4"
    ),
    P360(
        "360p",
        "bestvideo[height<=360][ext=mp4]+bestaudio[ext=m4a]/bestvideo[height<=360]+bestaudio/best[height<=360]/best",
        "mp4"
    ),
    AUDIO("Audio only", "bestaudio[ext=m4a]/bestaudio", "m4a");

    val label: String
        get() = when (this) {
            BEST -> LocalizationManager.Strings.sysPlaylistQualityBest
            AUDIO -> LocalizationManager.Strings.sysPlaylistQualityAudioOnly
            else -> baseLabel
        }
}
