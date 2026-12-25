package com.michelle.raouf.fetch_jet.feature.torrent_engine

import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.core.network.useNetworkSettings
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okio.Path
import okio.buffer

expect suspend fun streamUrlToFile(
    urlStr: String,
    targetPath: Path,
    userAgent: String,
    speedLimitProvider: () -> Long = { 0L },
    startByte: Long = 0L,
    onProgress: (downloaded: Long, speed: Long) -> Unit
): Result<Unit>

/** Web-seed client settings: no overall timeout, the app's proxy and site logins. */
internal fun HttpClientConfig<*>.webSeedDefaults() {
    install(HttpTimeout) {
        requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
        connectTimeoutMillis = 20_000
        socketTimeoutMillis = 60_000
    }
    useNetworkSettings()
}

/** Absolute offset of the response body; a 200 deliberately restarts the file. */
internal fun webSeedWriteOffset(code: Int, contentRange: String?, requested: Long): Long? {
    if (code == 200) return 0L
    if (code != 206) return null
    val match = Regex("^bytes ([0-9]+)-([0-9]+)/([0-9]+|\\*)$", RegexOption.IGNORE_CASE)
        .matchEntire(contentRange?.trim().orEmpty()) ?: return null
    val (firstText, lastText, totalText) = match.destructured
    val first = firstText.toLongOrNull() ?: return null
    val last = lastText.toLongOrNull() ?: return null
    val total = if (totalText == "*") null else totalText.toLongOrNull() ?: return null
    return first.takeIf { first == requested && last >= first && (total == null || last < total) }
}

internal suspend fun streamUrlWithClient(
    client: HttpClient,
    urlStr: String,
    targetPath: Path,
    userAgent: String,
    speedLimitProvider: () -> Long,
    startByte: Long,
    onProgress: (downloaded: Long, speed: Long) -> Unit
): Result<Unit> {
    return try {
        val safeUrlStr = urlStr.replace(" ", "%20")
        // prepareGet().execute{} streams the body; client.get() would first buffer the whole
        // file in memory, which is why web-seed downloads looked stalled and then jumped, and
        // used RAM proportional to the file size.
        client.prepareGet(safeUrlStr) {
            header("User-Agent", userAgent)
            header("Referer", extractReferer(safeUrlStr))
            if (startByte > 0) {
                header(io.ktor.http.HttpHeaders.Range, "bytes=$startByte-")
            }
        }.execute { response ->
            val responseCode = response.status.value
            if (responseCode !in 200..299) {
                return@execute Result.failure<Unit>(Exception("HTTP $responseCode: Failed to download from $urlStr"))
            }
            val writeOffset = webSeedWriteOffset(responseCode, response.headers[io.ktor.http.HttpHeaders.ContentRange], startByte)
                ?: return@execute Result.failure<Unit>(Exception("Invalid WebSeed Content-Range"))
            val channel = response.bodyAsChannel()
            val useAppending = writeOffset > 0
            val sink = if (useAppending) {
                AppFileSystem.appendingSink(targetPath).buffer()
            } else {
                AppFileSystem.sink(targetPath).buffer()
            }
            val buffer = ByteArray(256 * 1024)
            var downloaded = 0L
            val startTime = kotlin.time.TimeSource.Monotonic.markNow()
            val rateLimiter =
                com.michelle.raouf.fetch_jet.core.network.RateLimiter(speedLimitProvider)
            var lastBytes = 0L
            var lastTime = startTime
            var activeSpeed = 0L
            try {
                while (!channel.isClosedForRead) {
                    currentCoroutineContext().ensureActive()
                    val read = channel.readAvailable(buffer, 0, buffer.size)
                    if (read < 0) break
                    if (read == 0) continue
                    currentCoroutineContext().ensureActive()
                    sink.write(buffer, 0, read)
                    downloaded += read
                    rateLimiter.acquire(read)
                    val now = kotlin.time.TimeSource.Monotonic.markNow()
                    val elapsed = (now - lastTime).inWholeMilliseconds
                    if (elapsed >= 150) {
                        val diff = downloaded - lastBytes
                        val instantaneous = (diff * 1000.0 / elapsed).toLong()
                        activeSpeed = if (activeSpeed > 0) {
                            (activeSpeed * 0.4 + instantaneous * 0.6).toLong()
                        } else {
                            instantaneous
                        }
                        onProgress(writeOffset + downloaded, activeSpeed)
                        lastBytes = downloaded
                        lastTime = now
                    }
                }
                sink.flush()
                onProgress(writeOffset + downloaded, activeSpeed)
            } finally {
                sink.close()
            }
            Result.success(Unit)
        }
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        Result.failure(e)
    }
}
