package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.tbib.kmp_localization.LocalizationManager
import kotlinx.coroutines.withTimeoutOrNull
import okio.Path
import kotlin.random.Random

internal expect val ffmpegDemuxerTimeBase: String

internal const val PROBE_INPUT = "-seekable 1 -noaccurate_seek"

internal fun probeVideoSelector(id: String, format: String) =
    "$id[vcodec!=none][acodec=none][ext=$format][protocol~='^https?$']"

internal fun probeVideoOutput(format: String): String {
    val key = if (format == "webm") "*key" else ""
    return "ffmpeg_o:-xerror -an -vf 'trim=end_frame=602,trim=end=0.12,select=(not(n)+gte(t\\,0))$key' " +
        "-frames:v 2 -c:v rawvideo -fps_mode:v passthrough -enc_time_base:v $ffmpegDemuxerTimeBase -avoid_negative_ts disabled -f framehash"
}

private fun readBoundary(file: Path): String? {
    val metadata = AppFileSystem.metadataOrNull(file) ?: return null
    if (!metadata.isRegularFile || metadata.symlinkTarget != null || metadata.size !in 1L..16384L) return null
    val lines = AppFileSystem.read(file) { readUtf8() }.lines()
    val timebase = lines.singleOrNull { it.startsWith("#tb 0: ") }?.removePrefix("#tb 0: ") ?: return null
    val num = timebase.substringBefore('/').toIntOrNull() ?: return null
    val den = timebase.substringAfter('/').toIntOrNull() ?: return null
    if (num <= 0 || den <= 0) return null
    val frames = lines.filter { it.isNotBlank() && !it.startsWith('#') }
    if (frames.size !in 1..2) return null
    for (line in frames) {
        val fields = line.split(',').map { it.trim() }
        if (fields.size != 6 || fields[0] != "0") return null
        val pts = fields[2].toLongOrNull() ?: return null
        val duration = fields[3].toLongOrNull() ?: return null
        val seconds = pts.toDouble() * num / den
        if (seconds < -10.0) return null
        if (pts < 0L) continue
        if (pts >= duration || seconds >= 0.12) return null
        return fields.last().takeIf { it.matches(Regex("[0-9a-f]{64}")) }
    }
    return null
}

internal suspend fun MediaStreamDownloader.probeClipStart(
    task: DownloadTask, url: String, cache: Path, limit: Long
): String? {
    val format = task.clipFormat()
    if (format != "webm" && format != "mp4") return null
    val start = clipTimeMs(task.clipStart) ?: 0L
    val cccRecording = cccDirectRecording(task)
    // For an exact CCC direct file, the generic media tool has only that file to inspect.
    val id = if (cccRecording != null) null else
        task.formatId?.takeIf { it.matches(Regex("[0-9A-Za-z_-]{1,64}")) && "best" !in it } ?: return null
    val unavailable = LocalizationManager.Strings.clipStartUnavailable
    val end = start + 10120L
    val dir = cache / "boundary-${Random.nextLong()}"
    val name = "frame.$format"
    AppFileSystem.createDirectory(dir, mustCreate = true)
    reportPostProcess(task.id, LocalizationManager.Strings.stepCheckingFile, -1f)
    try {
        val ok = withTimeoutOrNull(30000L) {
            downloadMediaWithPlatformTool(
                url, dir.toString(), name, id, task.clipStart, (end / 1000.0).toString(),
                speedLimitBytesPerSec = limit, speedLimitProvider = { speedLimitProvider(task.id) },
                requestHeaders = task.requestHeaders, onProgress = { _, _, _, _, _ -> }, boundaryProbe = true
            )
        }
        check(ok == true) { unavailable }
        return checkNotNull(readBoundary(dir / name)) { unavailable }
    } finally {
        reportPostProcess(task.id, "", POST_PROCESS_CLEAR)
        MediaToolErrors.clear(dir.toString())
        AppFileSystem.deleteRecursively(dir)
    }
}

internal suspend fun matchesClipStart(file: Path, expected: String): Boolean {
    val report = checkNotNull(file.parent) / "frame-${Random.nextLong()}.txt"
    try {
        return runLocalFfmpeg(listOf(
            "-n", "-nostdin", "-v", "error", "-xerror", "-protocol_whitelist", "file",
            "-i", file.toString(), "-map", "0:v:0", "-an", "-frames:v", "1", "-c:v", "rawvideo",
            "-fps_mode:v", "passthrough", "-enc_time_base:v", ffmpegDemuxerTimeBase, "-avoid_negative_ts", "disabled",
            "-f", "framehash", report.toString()
        )) && readBoundary(report) == expected
    } finally {
        AppFileSystem.delete(report)
    }
}
