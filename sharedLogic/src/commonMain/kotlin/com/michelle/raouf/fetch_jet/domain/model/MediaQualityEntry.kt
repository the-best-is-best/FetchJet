package com.michelle.raouf.fetch_jet.domain.model

import com.michelle.raouf.fetch_jet.core.util.MediaExtensions

data class MediaQualityEntry(
    val index: Int,
    val qualityLabel: String,
    val directUrl: String,
    val format: String,
    val size: Long = -1L,
    val isSelected: Boolean = true,
    val formatId: String? = null,
    val originalUrl: String? = null,
    val videoTitle: String? = null,
    val durationSeconds: Long = 0L,
    val sizeApprox: Boolean = false,
    /** The separate sound stream of this quality (HLS), downloaded and merged with it. */
    val audioUrl: String? = null,
    /** A Referer the download must send, when the stream was found inside a page link. */
    val referer: String? = null,
    /** The stream (HLS) size of the same quality, for when the plain file link is refused. */
    val streamSize: Long = 0L,
    /** The stream playlist behind [streamSize]. */
    val streamUrl: String? = null,
    val streamFormatId: String? = null,
    /** [size] was worked out from the stream's own parts. */
    val sizeMeasured: Boolean = false
)

/** One stream of a quality; of several, the last one listed is the best, the one yt-dlp takes. */
data class StreamEstimate(val size: Long, val url: String, val formatId: String? = null)

/** The playlist whose parts tell the size of what will be downloaded, or null when the size is a file's. */
val MediaQualityEntry.playlistToMeasure: String?
    get() = when {
        directUrl.contains(".m3u8", ignoreCase = true) -> directUrl
        sizeApprox && streamSize > 0L && size == streamSize -> streamUrl
        else -> null
    }?.takeIf { it.startsWith("http") }

val MediaQualityEntry.isAudioOnly: Boolean
    get() = qualityLabel.contains("Audio", ignoreCase = true) ||
            format.lowercase() in MediaExtensions.AUDIO

fun List<MediaQualityEntry>.isAllAudio(): Boolean = isNotEmpty() && all { it.isAudioOnly }

fun List<MediaQualityEntry>.anyVideoSelected(): Boolean = any { it.isSelected && !it.isAudioOnly }

fun pictureLines(width: Int, height: Int): Int = if (width in 1 until height) width else height

/** Plain words for a resolution so the choice reads at a glance: 720 -> "HD", 2160 -> "4K". */
fun qualityTag(height: Int): String = when {
    height <= 0 -> ""
    height < 720 -> "SD"
    height < 1080 -> "HD"
    height < 1440 -> "Full HD"
    height < 2160 -> "2K"
    height < 4320 -> "4K"
    else -> "8K"
}

/** "1080p" -> "1080p · Full HD"; labels without a height are returned as they are. */
fun withQualityTag(label: String): String {
    val h = Regex("""(\d{3,4})p""").find(label)?.groupValues?.get(1)?.toIntOrNull() ?: return label
    val tag = qualityTag(h)
    return if (tag.isBlank() || label.contains(tag)) label else "$label · $tag"
}

const val MIN_REAL_MEDIA_BYTES = 4096L

fun totalFromContentRange(header: String?): Long =
    header?.substringAfter('/', "")?.trim()?.toLongOrNull()?.takeIf { it > 0L } ?: -1L

fun looksLikeNotMedia(contentType: String?): Boolean {
    val t = (contentType ?: "").lowercase()
    return t.startsWith("text/") || t.contains("json") || t.contains("mpegurl") || t.contains("xml")
}

val MediaQualityEntry.hasShownSize: Boolean get() = size > MIN_REAL_MEDIA_BYTES

val MediaQualityEntry.sizeIsEstimate: Boolean
    get() = sizeApprox || formatId?.contains("hls", ignoreCase = true) == true ||
            directUrl.contains(".m3u8", ignoreCase = true)

val MediaQualityEntry.sizeMark: String get() = if (sizeIsEstimate) "~" else ""

fun estimateStreamBytes(bitsPerSecond: Double, durationSeconds: Long): Long =
    if (bitsPerSecond > 0.0 && durationSeconds > 0L) (bitsPerSecond / 8.0 * durationSeconds).toLong() else -1L

fun fillSizeEstimates(list: MutableList<MediaQualityEntry>, estimates: Map<String, StreamEstimate>) {
    for (i in list.indices) {
        val e = list[i]
        val guess = estimates[e.qualityLabel] ?: continue
        list[i] = if (e.size > MIN_REAL_MEDIA_BYTES) {
            if (e.sizeIsEstimate) e
            else e.copy(streamSize = guess.size, streamUrl = guess.url, streamFormatId = guess.formatId)
        } else {
            // A file link that does not even tell its size is likely refused: keep the stream too.
            val stream = if (e.directUrl.contains(".m3u8", ignoreCase = true)) null else guess
            e.copy(
                size = guess.size, sizeApprox = true, streamSize = stream?.size ?: 0L,
                streamUrl = stream?.url, streamFormatId = stream?.formatId
            )
        }
    }
}

/** A refused file link is downloaded from the stream: show that size, not the file's. */
fun showStreamSizes(list: List<MediaQualityEntry>): List<MediaQualityEntry> =
    list.map { if (it.streamSize > 0L) it.copy(size = it.streamSize, sizeApprox = true) else it }
