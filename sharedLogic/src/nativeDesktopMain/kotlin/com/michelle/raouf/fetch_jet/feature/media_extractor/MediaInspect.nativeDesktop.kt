package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.core.network.AppHttp
import com.michelle.raouf.fetch_jet.core.util.MiniJson
import com.michelle.raouf.fetch_jet.domain.model.MediaQualityEntry
import com.michelle.raouf.fetch_jet.platform.desktop.DesktopOs
import com.michelle.raouf.fetch_jet.platform.desktop.runProcess
import io.ktor.client.plugins.timeout
import io.ktor.client.request.head
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.http.HttpHeaders
import io.ktor.http.contentLength
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException

private suspend fun probeRangeTotal(safe: String): Long = try {
    AppHttp.client.prepareGet(safe) {
        timeout {
            connectTimeoutMillis = 4000
            socketTimeoutMillis = 4000
            requestTimeoutMillis = 8000
        }
        header(HttpHeaders.UserAgent, "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
        header(HttpHeaders.Range, "bytes=0-0")
    }.execute { response ->
        val total = com.michelle.raouf.fetch_jet.domain.model.totalFromContentRange(response.headers[HttpHeaders.ContentRange])
        if (response.status.value == 206 && total > 4096L) total else -1L
    }
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    -1L
}

suspend fun probeContentLength(url: String): Long {
    val safe = encodeMediaProbeUrl(url)
    return try {
        val response = AppHttp.client.head(safe) {
            timeout {
                connectTimeoutMillis = 4000
                socketTimeoutMillis = 4000
                requestTimeoutMillis = 8000
            }
            header(HttpHeaders.UserAgent, "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
        }
        val length = response.contentLength() ?: -1L
        if (length > 4096L && !com.michelle.raouf.fetch_jet.domain.model.looksLikeNotMedia(response.contentType()?.toString())) length
        else probeRangeTotal(safe)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        -1L
    }
}

suspend fun probeMediaDurationWithFfmpeg(url: String): Long {
    val binary = getExistingFfmpegBinary() ?: (if (isSystemFfmpegInstalled()) "ffmpeg" else return 0L)
    return try {
        val result = DesktopOs.runProcess(
            listOf(binary, "-hide_banner", "-i", encodeMediaProbeUrl(url)), mergeStderr = true, timeoutMs = 12_000
        )
        parseDurationFromFfmpegOutput(result.stdout)
    } catch (e: CancellationException) {
        throw e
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
            else contentLengthCache[clean] ?: probeContentLength(clean).also { contentLengthCache[clean] = it }
        },
        probeDuration = { probeMediaDurationWithFfmpeg(it) },
        resolveStream = { resolvePlatformStream(it) }
    )
}
