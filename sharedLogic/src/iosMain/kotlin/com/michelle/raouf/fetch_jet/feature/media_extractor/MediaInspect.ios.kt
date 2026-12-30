@file:OptIn(ExperimentalForeignApi::class)

package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.core.network.useNetworkSettings
import com.michelle.raouf.fetch_jet.core.util.MiniJson
import com.michelle.raouf.fetch_jet.domain.model.MediaQualityEntry
import io.ktor.client.HttpClient
import io.ktor.client.request.head
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.http.HttpHeaders
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext

private val probeClients = com.michelle.raouf.fetch_jet.core.network.NetworkClient {
    HttpClient { useNetworkSettings() }
}
private val probeClient get() = probeClients.current

private suspend fun probeContentLength(urlStr: String): Long {
    val clean = urlStr.trim()
    if (clean.isBlank()) return -1L
    return try {
        val response = probeClient.head(clean) {
            header(HttpHeaders.UserAgent, "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X)")
        }
        val len = response.headers[HttpHeaders.ContentLength]?.toLongOrNull() ?: -1L
        if (len > 4096L && !com.michelle.raouf.fetch_jet.domain.model.looksLikeNotMedia(response.headers[HttpHeaders.ContentType])) len
        else {
            probeClient.prepareGet(clean) {
                header(HttpHeaders.UserAgent, "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X)")
                header(HttpHeaders.Range, "bytes=0-0")
            }.execute { ranged ->
                val total = com.michelle.raouf.fetch_jet.domain.model.totalFromContentRange(ranged.headers[HttpHeaders.ContentRange])
                if (ranged.status.value == 206 && total > 4096L) total else -1L
            }
        }
    } catch (_: Exception) {
        -1L
    }
}

private fun probeMediaDurationWithFfmpeg(url: String): Long {
    val bridge = IosMediaBridgeRegistry.bridge
    if (bridge != null && bridge.isAvailable()) {
        val dur = bridge.probeMediaDuration(url)
        if (dur > 0L) return dur
    }
    val ffmpeg = getExistingFfmpegBinary() ?: return 0L
    val cmd = "${escapeShellArg(ffmpeg)} -hide_banner -i ${escapeShellArg(url)}"
    val sb = StringBuilder()
    executeCommandStreaming(cmd) { sb.append(it) }
    return parseDurationFromFfmpegOutput(sb.toString())
}

actual suspend fun inspectPlatformQualities(
    url: String,
    requestHeaders: Map<String, String>
): List<MediaQualityEntry> =
    withContext(Dispatchers.IO) {
        requireIosMediaEngine()
        val trimmedUrl = url.trim()
        lastYtDlpError = null
        if (trimmedUrl.isEmpty()) return@withContext emptyList()

        val args = mutableListOf(
            "-j",
            "--no-warnings",
            "--no-playlist",
            "--geo-bypass"
        )
        args.addAll(ytDlpHeaderArgs(requestHeaders, url))
        getIosCookieFile()?.let { cookiePath ->
            args.add("--cookies")
            args.add(cookiePath)
        }
        args.add("--")
        args.add(trimmedUrl)
        val bridge = IosMediaBridgeRegistry.bridge
        val output = if (bridge != null && bridge.isAvailable()) {
            bridge.captureYtDlp(com.michelle.raouf.fetch_jet.core.network.NetworkSettings.ytDlpArgs() + args)
        } else {
            runYtDlpCapture(args)
        }
        if (output == null) {
            val reason = bridge?.lastErrorText()?.lineSequence()
                ?.map { it.trim() }
                ?.lastOrNull { it.isNotBlank() }
            if (reason != null && ytDlpSaysTooManyRequests(reason)) throw SiteBusyException(linkHost(trimmedUrl))
            lastYtDlpError = reason
            throw Exception(reason ?: "yt-dlp returned no metadata")
        }

        val jsonLine = extractJsonObjectLine(output)
        @Suppress("UNCHECKED_CAST")
        val parsedRoot = try {
            MiniJson.parse(jsonLine) as? Map<String, Any?>
        } catch (_: Exception) {
            null
        } ?: run {
            lastYtDlpError = output.lineSequence().lastOrNull { it.contains("ERROR", ignoreCase = true) }?.trim()?.take(400)
            throw Exception("yt-dlp returned no video metadata for this URL")
        }

        val contentLengthCache = mutableMapOf<String, Long>()
        parseInspectedMediaQualities(
            parsedRoot = parsedRoot,
            rawOutput = output,
            subtitleRecordUrl = url,
            originalUrl = trimmedUrl,
            options = MediaInspectOptions.Ios,
            getCachedContentLength = { u ->
                val clean = u.trim()
                if (clean.isBlank()) -1L
                else contentLengthCache.getOrPut(clean) { probeContentLength(clean) }
            },
            probeDuration = { probeMediaDurationWithFfmpeg(it) },
            resolveStream = { resolvePlatformStream(it) }
        )
    }
