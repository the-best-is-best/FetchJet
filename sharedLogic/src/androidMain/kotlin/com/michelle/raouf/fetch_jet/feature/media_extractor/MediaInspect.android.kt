package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.deniscerri.ytdl.core.RuntimeManager
import com.deniscerri.ytdl.core.models.YTDLRequest
import com.michelle.raouf.fetch_jet.core.filesystem.PathResolver
import com.michelle.raouf.fetch_jet.core.log.AppLog
import com.michelle.raouf.fetch_jet.core.log.LogRedact
import com.michelle.raouf.fetch_jet.core.util.MiniJson
import com.michelle.raouf.fetch_jet.domain.model.MediaQualityEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun probeContentLength(url: String): Long {
    val head = probeContentLengthHead(url)
    if (head > 0L) return head
    return probeContentLengthRange(url)
}

private fun probeContentLengthRange(url: String): Long {
    return try {
        val uri = java.net.URI(encodeStrictProbeUrl(url)).toURL()
        val conn = com.michelle.raouf.fetch_jet.core.network.openAppConnection(uri)
        conn.requestMethod = "GET"
        conn.connectTimeout = 4000
        conn.readTimeout = 4000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("Range", "bytes=0-0")
        conn.setRequestProperty(
            "User-Agent",
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
        )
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
    val safe = encodeStrictProbeUrl(url)
    return try {
        val uri = java.net.URI(safe).toURL()
        val conn = com.michelle.raouf.fetch_jet.core.network.openAppConnection(uri)
        conn.requestMethod = "HEAD"
        conn.connectTimeout = 4000
        conn.readTimeout = 4000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty(
            "User-Agent",
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
        )
        conn.connect()
        val len = conn.contentLengthLong
        val type = (conn.contentType ?: "").lowercase()
        conn.disconnect()
        val notMedia = type.startsWith("text/") || type.contains("json") || type.contains("mpegurl") ||
                type.contains("dash+xml") || type.contains("xml")
        if (len > 4096L && !notMedia) len else -1L
    } catch (_: Exception) {
        -1L
    }
}

private val contentLengthCache = java.util.concurrent.ConcurrentHashMap<String, Long>()
private fun getCachedContentLength(u: String): Long {
    val clean = u.trim()
    if (clean.isBlank()) return -1L
    if (contentLengthCache.size > 500) contentLengthCache.clear()
    return contentLengthCache.getOrPut(clean) {
        val started = System.currentTimeMillis()
        probeContentLength(clean).also { len ->
            AppLog.d {
                "Inspect: size probe ${System.currentTimeMillis() - started}ms -> $len ${
                    clean.substringBefore('?').take(120)
                }"
            }
        }
    }
}

actual suspend fun inspectPlatformQualities(
    url: String,
    requestHeaders: Map<String, String>
): List<MediaQualityEntry> =
    withContext(Dispatchers.IO) {
        val trimmedUrl = url.trim()
        val initStarted = System.currentTimeMillis()
        lastYtDlpError = null
        if (trimmedUrl.isEmpty() || !ensureRuntimeInitialized()) {
            return@withContext emptyList()
        }
        AppLog.d { "Inspect: runtime ready in ${System.currentTimeMillis() - initStarted}ms" }

        val context = PathResolver.appContext ?: return@withContext emptyList()

        val request = YTDLRequest(trimmedUrl)
        request.addOption("-j")
        request.addOption("--no-warnings")
        request.addOption("--no-playlist")
        androidYtDlpHeaderArgs(requestHeaders, url).chunked(2)
            .forEach { (k, v) -> request.addOption(k, v) }
        addAndroidCookies(context, request, requestHeaders, url)

        val timed = AppLog.verbose
        if (timed) request.addOption("-v")
        val startedAt = System.currentTimeMillis()
        val response = try {
            if (timed) {
                AppLog.d { "Inspect: yt-dlp start $trimmedUrl" }
                RuntimeManager.getInstance()
                    .execute(request, redirectErrorStream = true) { _, _, line ->
                        if (!line.startsWith("{") && !line.contains("Command-line config")) {
                            AppLog.d {
                                val safe = LogRedact.redact(line)
                                "Inspect +${System.currentTimeMillis() - startedAt}ms ${safe.take(300)}"
                            }
                        }
                    }
            } else {
                RuntimeManager.getInstance().execute(request)
            }
        } catch (e: Exception) {
            lastYtDlpError = ytDlpErrorLine(e.message)
            MediaRefusal.note(e.message)
            if (timed) AppLog.d {
                val safe = LogRedact.redact(e.message.orEmpty())
                "Inspect: yt-dlp failed after ${System.currentTimeMillis() - startedAt}ms: ${safe.take(300)}"
            }
            null
        } ?: return@withContext emptyList()
        if (timed) AppLog.d { "Inspect: yt-dlp done in ${System.currentTimeMillis() - startedAt}ms (exit ${response.exitCode})" }

        val output = response.out.trim()
        if (output.isBlank()) {
            lastYtDlpError = ytDlpErrorLine(response.err)
            return@withContext emptyList()
        }
        if (ytDlpSaysTooManyRequests(output) && output.lineSequence().none { it.startsWith("{") }) {
            throw SiteBusyException(linkHost(url))
        }

        val jsonLine = output.lineSequence().firstOrNull { it.startsWith("{") } ?: output
        @Suppress("UNCHECKED_CAST")
        val parsedRoot = try {
            MiniJson.parse(jsonLine) as? Map<String, Any?>
        } catch (_: Exception) {
            null
        } ?: return@withContext emptyList()

        val formatCount = (parsedRoot["formats"] as? List<*>)?.size ?: 0
        val parseStarted = System.currentTimeMillis()
        val list = parseInspectedMediaQualities(
            parsedRoot = parsedRoot,
            rawOutput = output,
            subtitleRecordUrl = url,
            originalUrl = trimmedUrl,
            options = MediaInspectOptions.Android,
            getCachedContentLength = { getCachedContentLength(it) }
        )
        AppLog.d { "Inspect: $formatCount formats parsed in ${System.currentTimeMillis() - parseStarted}ms" }
        list
    }
