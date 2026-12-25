package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings
import com.michelle.raouf.fetch_jet.core.settings.VideoPreference
import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.core.filesystem.checkCapacity
import com.michelle.raouf.fetch_jet.core.filesystem.storageAt
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.isAudioOnly
import com.michelle.raouf.fetch_jet.feature.video_cut.VideoCut
import com.tbib.kmp_localization.LocalizationManager
import okio.Path

internal const val WEBM_SECTION_OUTPUT = "ffmpeg_o:-ss 0"

internal val clipVideoFormats = setOf("webm", "mkv", "mp4", "m4v", "mov")

internal fun clipMergeFormat(name: String, clipping: Boolean): String =
    name.substringAfterLast('.', "").lowercase().takeIf { it in clipVideoFormats && (clipping || it == "webm") } ?: "mp4"

internal fun defaultVideoSelector(container: String): String {
    if (container == "webm") return "bestvideo[ext=webm]+bestaudio[ext=webm]/best[ext=webm]"
    val any = "bestvideo+bestaudio/best"
    return when (BehaviorSettings.videoPreference.value) {
        VideoPreference.ORIGINAL -> any
        VideoPreference.COMPATIBLE -> "bestvideo[vcodec^=avc1]+bestaudio[acodec^=mp4a]/best[vcodec^=avc1]/$any"
        VideoPreference.EFFICIENT -> "bestvideo[vcodec^=av01]+bestaudio[acodec^=opus]/bestvideo[vcodec^=vp9]+bestaudio[acodec^=opus]/$any"
    }
}

fun blocksWebmClip(qualities: List<com.michelle.raouf.fetch_jet.domain.model.MediaQualityEntry>, section: Boolean): Boolean =
    section && qualities.any { it.isSelected && !it.isAudioOnly && it.format.equals("webm", true) }

internal fun DownloadTask.clipFormat(): String {
    val format = fileName.substringAfterLast('.', "").lowercase()
    require(format in clipVideoFormats && (selectedClipFormat.isEmpty() || selectedClipFormat == format)) {
        LocalizationManager.Strings.clipContainerMismatch
    }
    return format
}

internal fun DownloadTask.legacySection(dir: Path): Path? {
    if (!fileName.endsWith(".webm", true) || fileName.any { it == '/' || it == '\\' || it == ':' }) return null
    return (dir / "$fileName.mp4").takeIf { AppFileSystem.metadataOrNull(it)?.isRegularFile == true }
}

internal fun DownloadTask.stagedSection(dir: Path): Path {
    require(fileName.isNotBlank() && fileName.none { it == '/' || it == '\\' || it == ':' })
    val named = dir / fileName
    val legacy = legacySection(dir)
    val exact = AppFileSystem.metadataOrNull(named)
    val file = if (legacy != null && exact == null) legacy else named
    val metadata = AppFileSystem.metadataOrNull(file)
    check(file.parent == dir && metadata?.isRegularFile == true && metadata.symlinkTarget == null &&
        (legacy == null || exact == null)
    ) { LocalizationManager.Strings.clipSavedFileUnavailable }
    return file
}

internal data class ClipContainer(val format: String, val codecs: List<String>) {
    fun matches(target: String) = format == target || (format == "mp4" && target in setOf("m4v", "mov"))
}

internal suspend fun probeClipContainer(file: Path): ClipContainer {
    val size = AppFileSystem.metadata(file).size ?: 0L
    val header = AppFileSystem.read(file) { readByteArray(minOf(size, 256L)) }
    val text = header.decodeToString()
    val format = when {
        header.size >= 12 && header.decodeToString(4, 8) == "ftyp" -> "mp4"
        header.size >= 12 && header[0] == 0x1a.toByte() && header[1] == 0x45.toByte() &&
            header[2] == 0xdf.toByte() && header[3] == 0xa3.toByte() -> when {
            "webm" in text -> "webm"
            "matroska" in text -> "mkv"
            else -> null
        }
        else -> null
    }
    checkNotNull(format) { LocalizationManager.Strings.clipContainerMismatch }
    val codecs = VideoCut.clipCodecs(file.toString(), if (format == "mp4") "mov" else "matroska")
    check(codecs.isNotEmpty() && (format != "webm" || webmCodecs(codecs))) {
        LocalizationManager.Strings.clipContainerMismatch
    }
    return ClipContainer(format, codecs)
}

private fun webmCodecs(codecs: List<String>) =
    codecs.firstOrNull() in setOf("vp8", "vp9", "av1") && codecs.drop(1).all { it == "opus" || it == "vorbis" }

internal suspend fun copyClipContainer(file: Path, source: ClipContainer, out: Path, target: String) {
    val reason = LocalizationManager.Strings.clipContainerMismatch
    check(target == "webm" && webmCodecs(source.codecs)) { reason }
    val size = checkNotNull(AppFileSystem.metadata(file).size)
    storageAt(out.parent)?.checkCapacity(size, size, "WebM")
    check(runLocalFfmpeg(listOf(
        "-n", "-nostdin", "-v", "error", "-xerror", "-protocol_whitelist", "file",
        "-i", file.toString(), "-map", "0:v:0", "-map", "0:a?", "-c", "copy", "-f", target, out.toString()
    ))) { reason }
    val result = probeClipContainer(out)
    check(result.format == target && result.codecs == source.codecs) { reason }
}
