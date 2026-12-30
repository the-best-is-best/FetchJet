package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.core.util.MiniJson
import com.michelle.raouf.fetch_jet.domain.model.MediaQualityEntry
import java.util.concurrent.TimeUnit

fun probeContentLength(url: String): Long {
    val head = probeContentLengthHead(url)
    if (head > 0L) return head
    return try {
        val conn = com.michelle.raouf.fetch_jet.core.network.openAppConnection(java.net.URI(encodeMediaProbeUrl(url)).toURL())
        conn.requestMethod = "GET"
        conn.connectTimeout = 4000
        conn.readTimeout = 4000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("Range", "bytes=0-0")
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
        conn.connect()
        val code = conn.responseCode
        val total = com.michelle.raouf.fetch_jet.domain.model.totalFromContentRange(conn.getHeaderField("Content-Range"))
        val plain = conn.contentLengthLong
        val notMedia = com.michelle.raouf.fetch_jet.domain.model.looksLikeNotMedia(conn.contentType)
        conn.disconnect()
        when {
            code == 206 && total > 4096L -> total
            code == 200 && !notMedia && plain > 4096L -> plain
            else -> -1L
        }
    } catch (_: Exception) {
        -1L
    }
}

private fun probeContentLengthHead(url: String): Long {
    val safe = encodeMediaProbeUrl(url)
    return try {
        val uri = java.net.URI(safe).toURL()
        val conn = com.michelle.raouf.fetch_jet.core.network.openAppConnection(uri)
        conn.requestMethod = "HEAD"
        conn.connectTimeout = 4000
        conn.readTimeout = 4000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
        conn.connect()
        val len = conn.contentLengthLong
        val notMedia = com.michelle.raouf.fetch_jet.domain.model.looksLikeNotMedia(conn.contentType)
        conn.disconnect()
        if (len > 4096L && !notMedia) len else -1L
    } catch (_: Exception) {
        -1L
    }
}

fun probeMediaDurationWithFfmpeg(url: String): Long {
    val ffmpegBin = getExistingFfmpegBinary()
    val command = mutableListOf<String>()

    if (ffmpegBin != null) {
        command.add(ffmpegBin.absolutePath)
    } else if (isSystemFfmpegInstalled()) {
        command.add("ffmpeg")
    } else {
        return 0L
    }

    command.add("-hide_banner")
    command.add("-i")
    command.add(encodeMediaProbeUrl(url))

    return try {
        val process = ProcessBuilder(command)
            .redirectErrorStream(true)
            .start()

        val outputBuilder = StringBuilder()
        val readerThread = Thread {
            try {
                process.inputStream.bufferedReader().use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        outputBuilder.append(line ?: "").append("\n")
                    }
                }
            } catch (_: Exception) {
            }
        }
        readerThread.start()

        val finished = process.waitFor(12, TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
            readerThread.interrupt()
        }
        readerThread.join(1000)

        parseDurationFromFfmpegOutput(outputBuilder.toString())
    } catch (_: Exception) {
        0L
    }
}

actual suspend fun inspectPlatformQualities(
    url: String,
    requestHeaders: Map<String, String>
): List<MediaQualityEntry> {
    getExistingYtDlpBinary()
        ?: throw MediaToolMissingException("yt-dlp is not installed. Open Settings > Media tools and click Download tools.")

    val output = runYtDlp(
        ytDlpRuntimeArgs() + listOf(
            "-j",
            "--no-warnings",
            "--no-playlist"
        ) + ytDlpHeaderArgs(requestHeaders, url) + listOf("--", url),
        timeoutSec = 90L
    ) ?: return emptyList()

    @Suppress("UNCHECKED_CAST")
    val parsedRoot = try {
        MiniJson.parse(output) as? Map<String, Any?>
    } catch (_: Exception) {
        null
    }

    val contentLengthCache = mutableMapOf<String, Long>()
    return parseInspectedMediaQualities(
        parsedRoot = parsedRoot,
        rawOutput = output,
        subtitleRecordUrl = url,
        originalUrl = url,
        options = MediaInspectOptions.Desktop,
        getCachedContentLength = { u ->
            val clean = u.trim()
            if (clean.isBlank()) -1L
            else contentLengthCache.getOrPut(clean) { probeContentLength(clean) }
        },
        probeDuration = { probeMediaDurationWithFfmpeg(it) },
        resolveStream = { resolvePlatformStream(it) }
    )
}
