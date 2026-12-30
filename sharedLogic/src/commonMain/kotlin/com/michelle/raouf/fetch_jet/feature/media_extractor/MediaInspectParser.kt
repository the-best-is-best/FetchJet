package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.domain.model.MediaQualityEntry
import com.michelle.raouf.fetch_jet.domain.model.StreamEstimate
import com.michelle.raouf.fetch_jet.domain.model.estimateStreamBytes
import com.michelle.raouf.fetch_jet.domain.model.fillSizeEstimates
import com.michelle.raouf.fetch_jet.domain.model.pictureLines
import com.michelle.raouf.fetch_jet.domain.model.withQualityTag
import com.michelle.raouf.fetch_jet.utils.decodeUnicodeText

internal data class MediaInspectOptions(
    val allowApproxFilesize: Boolean,
    val extractClenFromUrl: Boolean,
    val hlsBitrateFromTbrOnly: Boolean,
    val fallbackDirectUrlToPageUrl: Boolean,
    val broadExistingHlsMatch: Boolean,
    val includeTopLevelSingleUrlFallback: Boolean,
    val includeStreamAndDirectExtFallback: Boolean,
    val decodeTitleUnicodeEscapes: Boolean,
    val checkFullTitleFallback: Boolean,
    val fallbackTitleDurationRegex: Boolean,
    val coerceScalarValues: Boolean = false,
    val trimStringValues: Boolean = false
) {
    companion object {
        val Android = MediaInspectOptions(
            allowApproxFilesize = false,
            extractClenFromUrl = true,
            hlsBitrateFromTbrOnly = false,
            fallbackDirectUrlToPageUrl = true,
            broadExistingHlsMatch = true,
            includeTopLevelSingleUrlFallback = true,
            includeStreamAndDirectExtFallback = false,
            decodeTitleUnicodeEscapes = false,
            checkFullTitleFallback = false,
            fallbackTitleDurationRegex = false,
            coerceScalarValues = true,
            trimStringValues = false
        )

        val Ios = MediaInspectOptions(
            allowApproxFilesize = true,
            extractClenFromUrl = true,
            hlsBitrateFromTbrOnly = true,
            fallbackDirectUrlToPageUrl = true,
            broadExistingHlsMatch = true,
            includeTopLevelSingleUrlFallback = true,
            includeStreamAndDirectExtFallback = true,
            decodeTitleUnicodeEscapes = true,
            checkFullTitleFallback = true,
            fallbackTitleDurationRegex = true,
            coerceScalarValues = true,
            trimStringValues = true
        )

        val Desktop = MediaInspectOptions(
            allowApproxFilesize = true,
            extractClenFromUrl = false,
            hlsBitrateFromTbrOnly = false,
            fallbackDirectUrlToPageUrl = false,
            broadExistingHlsMatch = false,
            includeTopLevelSingleUrlFallback = false,
            includeStreamAndDirectExtFallback = true,
            decodeTitleUnicodeEscapes = true,
            checkFullTitleFallback = false,
            fallbackTitleDurationRegex = true,
            coerceScalarValues = false,
            trimStringValues = false
        )
    }
}

private val AUDIO_EXTENSIONS = listOf("m4a", "mp3", "opus", "aac", "flac", "wav", "ogg")
private val KNOWN_MEDIA_EXTENSIONS = AUDIO_EXTENSIONS + listOf("mp4", "mkv", "webm", "avi", "mov")

private val TITLE_REGEX = Regex(""""title"\s*:\s*"([^"]+)"""")
private val DURATION_REGEX = Regex(""""duration"\s*:\s*([0-9.]+)""")
private val CLEN_REGEX = Regex("""[?&]clen=(\d+)""")
private val HEIGHT_P_REGEX = Regex("""(\d+)p""")
private val RESOLUTION_X_REGEX = Regex("""(\d+)x(\d+)""")

internal fun extractJsonObjectLine(output: String): String =
    output.lineSequence()
        .map { it.trim() }
        .firstOrNull { it.startsWith("{") && it.endsWith("}") }
        ?: output.indexOf('{').takeIf { it != -1 }?.let { start ->
            output.lastIndexOf('}').takeIf { it > start }?.let { end ->
                output.substring(start, end + 1)
            }
        }
        ?: output.trim()

internal suspend fun parseInspectedMediaQualities(
    parsedRoot: Map<String, Any?>?,
    rawOutput: String,
    subtitleRecordUrl: String,
    originalUrl: String,
    options: MediaInspectOptions,
    getCachedContentLength: suspend (String) -> Long,
    probeDuration: suspend (String) -> Long = { 0L },
    resolveStream: suspend (String) -> String? = { null }
): List<MediaQualityEntry> {
    MediaSubtitleStore.record(subtitleRecordUrl, parseSubtitlesFromRoot(parsedRoot))

    val videoTitle = extractVideoTitle(parsedRoot, rawOutput, options)
    var videoDuration = extractVideoDuration(parsedRoot, rawOutput, options)
    if (videoDuration <= 0L) {
        videoDuration = probeDuration(originalUrl)
    }

    val rawFormats = (parsedRoot?.get("formats") as? List<*>)
        ?.filterIsInstance<Map<String, Any?>>()
        .orEmpty()

    val list = mutableListOf<MediaQualityEntry>()
    val seenKeys = mutableSetOf<String>()
    val keptCodec = HashMap<String, String>()
    val hlsEstimates = HashMap<String, StreamEstimate>()

    for (formatMap in rawFormats) {
        parseFormatEntry(
            formatMap = formatMap,
            originalUrl = originalUrl,
            videoTitle = videoTitle,
            videoDuration = videoDuration,
            options = options,
            getCachedContentLength = getCachedContentLength,
            list = list,
            seenKeys = seenKeys,
            keptCodec = keptCodec,
            hlsEstimates = hlsEstimates
        )
    }

    if (list.isEmpty()) {
        appendFallbackEntry(
            parsedRoot = parsedRoot,
            originalUrl = originalUrl,
            videoTitle = videoTitle,
            videoDuration = videoDuration,
            options = options,
            getCachedContentLength = getCachedContentLength,
            probeDuration = probeDuration,
            resolveStream = resolveStream,
            list = list
        )
    }

    fillSizeEstimates(list, hlsEstimates)
    list.sortByDescending(::qualitySortRank)

    for (i in list.indices) {
        val entry = list[i]
        list[i] = entry.copy(
            index = i,
            isSelected = (i == 0),
            videoTitle = videoTitle,
            durationSeconds = if (entry.durationSeconds > 0L) entry.durationSeconds else videoDuration
        )
    }
    return list
}

private suspend fun parseFormatEntry(
    formatMap: Map<String, Any?>,
    originalUrl: String,
    videoTitle: String?,
    videoDuration: Long,
    options: MediaInspectOptions,
    getCachedContentLength: suspend (String) -> Long,
    list: MutableList<MediaQualityEntry>,
    seenKeys: MutableSet<String>,
    keptCodec: MutableMap<String, String>,
    hlsEstimates: MutableMap<String, StreamEstimate>
) {
    val formatId = readFormatId(formatMap, options.coerceScalarValues, options.trimStringValues) ?: return
    if (formatId.isBlank()) return

    val rawUrl = formatMap.readString("url", options.coerceScalarValues, options.trimStringValues)
    val directUrl = if (options.fallbackDirectUrlToPageUrl) {
        rawUrl?.takeIf { it.isNotBlank() }
            ?: formatMap.readString("manifest_url", options.coerceScalarValues, options.trimStringValues)
            ?: ""
    } else {
        rawUrl
            ?: formatMap.readString("manifest_url", options.coerceScalarValues, options.trimStringValues)
            ?: ""
    }
    val ext = formatMap.readString("ext", options.coerceScalarValues, options.trimStringValues)?.ifEmpty { null } ?: "mp4"
    val rawHeight = formatMap.readInt("height", options.coerceScalarValues) ?: 0
    val rawWidth = formatMap.readInt("width", options.coerceScalarValues) ?: 0
    val vcodec = formatMap.readString("vcodec", options.coerceScalarValues, options.trimStringValues) ?: "none"
    val acodec = formatMap.readString("acodec", options.coerceScalarValues, options.trimStringValues) ?: "none"
    val resolution = formatMap.readString("resolution", options.coerceScalarValues, options.trimStringValues) ?: ""
    val formatNote = formatMap.readString("format_note", options.coerceScalarValues, options.trimStringValues) ?: ""
    val protocol = formatMap.readString("protocol", options.coerceScalarValues, options.trimStringValues) ?: ""

    val explicitFilesize = readExplicitFilesize(formatMap, options)
    val clenFromUrl = if (options.extractClenFromUrl) {
        CLEN_REGEX.find(directUrl)?.groupValues?.get(1)?.toLongOrNull() ?: -1L
    } else {
        -1L
    }
    val isHlsFormat = protocol.contains("m3u8", ignoreCase = true) ||
        protocol == "mhtml" ||
        directUrl.contains(".m3u8", ignoreCase = true)

    val filesize = when {
        explicitFilesize > 0L -> explicitFilesize
        clenFromUrl > 0L -> clenFromUrl
        isHlsFormat -> estimateStreamBytes(computeBitrateBps(formatMap, options), videoDuration)
        else -> getCachedContentLength(directUrl.ifBlank { originalUrl })
    }

    val resolvedDirectUrl = if (options.fallbackDirectUrlToPageUrl) directUrl.ifBlank { originalUrl } else directUrl

    if (isAudioOnlyFormat(vcodec, acodec, resolution, formatNote, ext)) {
        val audioKey = "audio_${ext.lowercase()}"
        if (seenKeys.add(audioKey)) {
            list.add(
                MediaQualityEntry(
                    index = 0,
                    qualityLabel = "Audio Only (${ext.uppercase()})",
                    directUrl = resolvedDirectUrl,
                    format = ext,
                    size = filesize,
                    isSelected = false,
                    formatId = formatId,
                    originalUrl = originalUrl,
                    videoTitle = videoTitle,
                    durationSeconds = videoDuration
                )
            )
        }
        return
    }

    val (rank, label) = resolveVideoLabel(rawWidth, rawHeight, formatId, resolution, formatNote, ext) ?: return
    val key = "video_${rank}_${ext.lowercase()}"
    val taggedLabel = withQualityTag(label)
    val isHls = directUrl.contains(".m3u8", ignoreCase = true) ||
        protocol.contains("m3u8", ignoreCase = true) ||
        formatId.startsWith("hls", ignoreCase = true)
    val isDirectMp4 = !isHls && (ext.equals("mp4", ignoreCase = true) || directUrl.contains(".mp4", ignoreCase = true))

    if (isHlsFormat && filesize > 0L) {
        hlsEstimates[taggedLabel] = StreamEstimate(filesize, directUrl, formatId)
    }

    val existingIndex = list.indexOfFirst {
        it.qualityLabel == taggedLabel && it.format.equals(ext, ignoreCase = true)
    }
    if (existingIndex == -1) {
        keptCodec[formatId] = vcodec
        seenKeys.add(key)
        list.add(
            MediaQualityEntry(
                index = 0,
                qualityLabel = taggedLabel,
                directUrl = resolvedDirectUrl,
                format = ext,
                size = filesize,
                isSelected = false,
                formatId = formatId,
                originalUrl = originalUrl,
                videoTitle = videoTitle,
                durationSeconds = videoDuration
            )
        )
    } else if (isDirectMp4) {
        val existing = list[existingIndex]
        val existingIsHls = isExistingEntryHls(existing, options.broadExistingHlsMatch)
        if (existingIsHls || playsWiderThan(vcodec, keptCodec[existing.formatId.orEmpty()])) {
            keptCodec[formatId] = vcodec
            list[existingIndex] = MediaQualityEntry(
                index = 0,
                qualityLabel = taggedLabel,
                directUrl = resolvedDirectUrl,
                format = ext,
                size = filesize,
                isSelected = false,
                formatId = formatId,
                originalUrl = originalUrl,
                videoTitle = videoTitle,
                durationSeconds = videoDuration
            )
        }
    }
}

private suspend fun appendFallbackEntry(
    parsedRoot: Map<String, Any?>?,
    originalUrl: String,
    videoTitle: String?,
    videoDuration: Long,
    options: MediaInspectOptions,
    getCachedContentLength: suspend (String) -> Long,
    probeDuration: suspend (String) -> Long,
    resolveStream: suspend (String) -> String?,
    list: MutableList<MediaQualityEntry>
) {
    if (options.includeTopLevelSingleUrlFallback) {
        val singleUrl = parsedRoot?.readString("url", options.coerceScalarValues, options.trimStringValues) ?: ""
        val singleExt = parsedRoot?.readString("ext", options.coerceScalarValues, options.trimStringValues)?.ifEmpty { null } ?: "mp4"
        if (singleUrl.isNotBlank() && !MediaUrls.isPageAsset(singleExt, singleUrl)) {
            val rawSize = parsedRoot?.readLong("filesize", options.coerceScalarValues)
            val resolvedSize = if (options.allowApproxFilesize) {
                rawSize ?: getCachedContentLength(singleUrl)
            } else {
                rawSize?.takeIf { it > 0L } ?: getCachedContentLength(singleUrl)
            }
            list.add(
                MediaQualityEntry(
                    index = 0,
                    qualityLabel = "Best Quality (${singleExt.uppercase()})",
                    directUrl = singleUrl,
                    format = singleExt,
                    size = resolvedSize,
                    isSelected = true,
                    formatId = parsedRoot?.readString("format_id", options.coerceScalarValues, options.trimStringValues)?.ifEmpty { null } ?: "best",
                    originalUrl = originalUrl,
                    videoTitle = videoTitle,
                    durationSeconds = videoDuration
                )
            )
            return
        }
    }

    if (!options.includeStreamAndDirectExtFallback) return

    val bestStream = resolveStream(originalUrl)
    if (!bestStream.isNullOrBlank()) {
        list.add(
            MediaQualityEntry(
                index = 0,
                qualityLabel = "Best Quality (yt-dlp Native - MP4)",
                directUrl = bestStream,
                format = "mp4",
                size = -1L,
                isSelected = true,
                originalUrl = originalUrl,
                videoTitle = videoTitle,
                durationSeconds = videoDuration
            )
        )
        return
    }

    val clean = originalUrl.substringBefore('?')
    val ext = clean.substringAfterLast('.', "").lowercase()
    if (ext in KNOWN_MEDIA_EXTENSIONS) {
        val isAudio = ext in AUDIO_EXTENSIONS
        val dur = if (videoDuration > 0L) videoDuration else probeDuration(originalUrl)
        val size = getCachedContentLength(originalUrl)
        val label = if (isAudio) "Audio Only (${ext.uppercase()})" else "Direct Media (${ext.uppercase()})"
        val title = videoTitle ?: clean.substringAfterLast('/').substringBeforeLast('.')
        list.add(
            MediaQualityEntry(
                index = 0,
                qualityLabel = withQualityTag(label),
                directUrl = originalUrl,
                format = ext,
                size = size,
                isSelected = true,
                originalUrl = originalUrl,
                videoTitle = title,
                durationSeconds = dur
            )
        )
    }
}

private fun extractVideoTitle(
    parsedRoot: Map<String, Any?>?,
    rawOutput: String,
    options: MediaInspectOptions
): String? {
    val fromTitle = parsedRoot?.readString("title", options.coerceScalarValues, options.trimStringValues)?.ifBlank { null }
    val fromFullTitle = if (options.checkFullTitleFallback) {
        parsedRoot?.readString("fulltitle", options.coerceScalarValues, options.trimStringValues)?.ifBlank { null }
    } else {
        null
    }
    val raw = fromTitle ?: fromFullTitle ?: if (options.fallbackTitleDurationRegex) {
        TITLE_REGEX.find(rawOutput)?.groupValues?.get(1)
    } else {
        null
    }
    return raw?.let { if (options.decodeTitleUnicodeEscapes) decodeUnicodeText(it) else it }
}

private fun extractVideoDuration(
    parsedRoot: Map<String, Any?>?,
    rawOutput: String,
    options: MediaInspectOptions
): Long {
    parsedRoot?.readLong("duration", options.coerceScalarValues)?.let { return it }
    if (options.fallbackTitleDurationRegex) {
        DURATION_REGEX.find(rawOutput)?.groupValues?.get(1)?.toDoubleOrNull()?.toLong()?.let { return it }
    }
    return 0L
}

private fun readExplicitFilesize(formatMap: Map<String, Any?>, options: MediaInspectOptions): Long {
    val exact = formatMap.readLong("filesize", options.coerceScalarValues)
    if (exact != null && exact > 0L) return exact
    if (options.allowApproxFilesize) {
        val approx = formatMap.readLong("filesize_approx", options.coerceScalarValues)
        if (approx != null && approx > 0L) return approx
    }
    return -1L
}

private fun computeBitrateBps(formatMap: Map<String, Any?>, options: MediaInspectOptions): Double {
    if (options.hlsBitrateFromTbrOnly) {
        return (formatMap.readDouble("tbr", options.coerceScalarValues) ?: 0.0) * 1000.0
    }
    val bitrate = formatMap.readDouble("bitrate", options.coerceScalarValues)
    if (bitrate != null && bitrate > 0.0) {
        return if (bitrate > 100_000.0) bitrate else bitrate * 1000.0
    }
    val tbr = formatMap.readDouble("tbr", options.coerceScalarValues)
    if (tbr != null && tbr > 0.0) {
        return tbr * 1000.0
    }
    val vbr = formatMap.readDouble("vbr", options.coerceScalarValues)
    if (vbr != null && vbr > 0.0) {
        val abr = formatMap.readDouble("abr", options.coerceScalarValues) ?: 128.0
        return (if (vbr > 100_000.0) vbr else vbr * 1000.0) +
            (if (abr > 100_000.0) abr else abr * 1000.0)
    }
    return 0.0
}

private fun isAudioOnlyFormat(
    vcodec: String,
    acodec: String,
    resolution: String,
    formatNote: String,
    ext: String
): Boolean {
    val looksAudio = vcodec.equals("none", ignoreCase = true) ||
        resolution.contains("audio only", ignoreCase = true) ||
        formatNote.contains("audio", ignoreCase = true)
    return looksAudio && (!acodec.equals("none", ignoreCase = true) || ext in AUDIO_EXTENSIONS)
}

private fun resolveVideoLabel(
    rawWidth: Int,
    rawHeight: Int,
    formatId: String,
    resolution: String,
    formatNote: String,
    ext: String
): Pair<Int, String>? {
    val parsedHeightFromText = HEIGHT_P_REGEX.find(formatId)?.groupValues?.get(1)?.toIntOrNull()
        ?: HEIGHT_P_REGEX.find(resolution)?.groupValues?.get(1)?.toIntOrNull()
        ?: RESOLUTION_X_REGEX.find(resolution)?.groupValues?.get(2)?.toIntOrNull()
        ?: 0
    val effectiveRawHeight = if (rawHeight > 0) pictureLines(rawWidth, rawHeight) else parsedHeightFromText
    val height = when (effectiveRawHeight) {
        in 2100..2200 -> 2160
        in 1400..1500 -> 1440
        in 1050..1150 -> 1080
        in 700..750 -> 720
        in 520..560 -> 540
        in 460..500 -> 480
        in 340..380 -> 360
        in 220..260 -> 240
        in 130..160 -> 144
        else -> effectiveRawHeight
    }

    val extUpper = ext.uppercase()
    return when {
        height > 0 -> height to when {
            height >= 2160 -> "4K ($extUpper)"
            height >= 1440 -> "1440p (2K - $extUpper)"
            height >= 1080 -> "1080p (Full HD - $extUpper)"
            height >= 720 -> "720p (HD - $extUpper)"
            height >= 540 -> "540p ($extUpper)"
            height >= 480 -> "480p (SD - $extUpper)"
            height >= 360 -> "360p (SD - $extUpper)"
            height >= 240 -> "240p (Low - $extUpper)"
            height >= 144 -> "144p (Low - $extUpper)"
            else -> "${height}p ($extUpper)"
        }
        formatId.equals("hd", ignoreCase = true) || formatNote.contains("hd", ignoreCase = true) ->
            725 to "HD Quality (Direct $extUpper)"
        formatId.equals("sd", ignoreCase = true) || formatNote.contains("sd", ignoreCase = true) ->
            365 to "SD Quality (Direct $extUpper)"
        else -> null
    }
}

private fun isExistingEntryHls(entry: MediaQualityEntry, broadMatch: Boolean): Boolean =
    entry.directUrl.contains(".m3u8", ignoreCase = true) ||
        entry.formatId?.startsWith("hls", ignoreCase = true) == true ||
        (broadMatch && (
            entry.directUrl.contains("/hls", ignoreCase = true) ||
                entry.directUrl.contains("manifest.googlevideo", ignoreCase = true)
            ))

private fun qualitySortRank(entry: MediaQualityEntry): Int = when {
    entry.qualityLabel.contains("4K") -> 2160
    entry.qualityLabel.contains("1440p") -> 1440
    entry.qualityLabel.contains("1080p") -> 1080
    entry.qualityLabel.contains("HD Quality") -> 725
    entry.qualityLabel.contains("720p") -> 720
    entry.qualityLabel.contains("540p") -> 540
    entry.qualityLabel.contains("480p") -> 480
    entry.qualityLabel.contains("SD Quality") -> 365
    entry.qualityLabel.contains("360p") -> 360
    entry.qualityLabel.contains("240p") -> 240
    entry.qualityLabel.contains("144p") -> 144
    entry.qualityLabel.contains("Best Quality") -> 1000
    entry.qualityLabel.startsWith("Audio Only") -> -1
    else -> HEIGHT_P_REGEX.find(entry.qualityLabel)?.groupValues?.get(1)?.toIntOrNull() ?: 0
}

private fun readFormatId(map: Map<String, Any?>, coerce: Boolean, trim: Boolean): String? =
    if (coerce) map.readString("format_id", true, trim) else map["format_id"]?.toString()

private fun Map<String, Any?>.readString(key: String, coerce: Boolean, trim: Boolean): String? {
    val value = this[key] ?: return null
    if (!coerce) return value as? String
    val text = if (trim) value.toString().trim() else value.toString()
    return if (trim) text.ifEmpty { null } else text
}

private fun Map<String, Any?>.readInt(key: String, coerce: Boolean): Int? {
    val value = this[key] ?: return null
    if (value is Number) return value.toInt()
    return if (coerce) value.toString().trim().toDoubleOrNull()?.toInt() else null
}

private fun Map<String, Any?>.readLong(key: String, coerce: Boolean): Long? {
    val value = this[key] ?: return null
    if (value is Number) return value.toLong()
    return if (coerce) value.toString().trim().toDoubleOrNull()?.toLong() else null
}

private fun Map<String, Any?>.readDouble(key: String, coerce: Boolean): Double? {
    val value = this[key] ?: return null
    if (value is Number) return value.toDouble()
    return if (coerce) value.toString().trim().toDoubleOrNull() else null
}
