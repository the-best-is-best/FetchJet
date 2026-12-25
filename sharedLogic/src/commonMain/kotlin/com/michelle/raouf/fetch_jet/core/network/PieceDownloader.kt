package com.michelle.raouf.fetch_jet.core.network

import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.feature.http_downloader.ChunkLayout
import com.michelle.raouf.fetch_jet.feature.http_downloader.FileIdentity
import com.michelle.raouf.fetch_jet.feature.http_downloader.httpResourceKey
import com.michelle.raouf.fetch_jet.feature.http_downloader.localDigest
import okio.ByteString.Companion.encodeUtf8
import com.michelle.raouf.fetch_jet.feature.http_downloader.localWrite
import com.michelle.raouf.fetch_jet.feature.http_downloader.LocalWriteFailure
import com.michelle.raouf.fetch_jet.feature.http_downloader.matchesPieceRange
import com.michelle.raouf.fetch_jet.feature.http_downloader.trimFile
import com.michelle.raouf.fetch_jet.domain.model.DownloadChunk
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.request
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.Path
import okio.Path.Companion.toPath
import okio.buffer
import okio.use
import kotlin.concurrent.Volatile
import kotlin.math.min
import kotlin.time.TimeSource

/**
 * Downloads one URL into one file with several connections, IDM-style: the file is cut into
 * pieces, each connection writes its piece to its own `.partN` file, a connection that
 * finishes takes half of the biggest piece still running, and the piece map is saved so a
 * later call continues where it stopped. A piece the server turns away (429 / 503) is retried
 * with a growing delay while the others keep going; a link that expired (403 / 410) is
 * renewed through [urlProvider]. Used for direct video/audio streams (YouTube & co.); the
 * plain-file engine has the same algorithm inside HttpChunkDownloader.
 */
class PieceDownloader(private val client: HttpClient) {

    class Progress(
        val downloaded: Long,
        val total: Long,
        val speedBytesPerSec: Long,
        val chunks: List<DownloadChunk>,
        val connections: Int
    )

    /**
     * @param urlProvider the current URL; called with `refresh = true` after a 403/410 so the
     *   caller can resolve a fresh link (return the same URL if it cannot).
     * @param partBase path prefix for the `.partN` files and the `.chunks` map.
     * @param totalLength known size, or <= 0 to find out with a ranged request.
     */
    suspend fun download(
        urlProvider: suspend (refresh: Boolean) -> String,
        headers: Map<String, String>,
        partBase: String,
        outputFile: String,
        totalLength: Long = -1L,
        connections: Int = 8,
        rateLimiter: RateLimiter? = null,
        onProgress: (Progress) -> Unit
    ) {
        var url = urlProvider(false)
        var hdrs = headers
        // googlevideo (and other signed CDNs) sometimes answer 403 to a link that is seconds
        // old: the edge node has not seen the new signature yet. That is not a dead link — a
        // short wait, then a fresh link, almost always clears it. Only then give up.
        var probe: Probe? = null
        var attempt = 0
        while (probe == null) {
            try {
                probe = probe(url, hdrs)
            } catch (e: ExpiredLinkException) {
                attempt++
                com.michelle.raouf.fetch_jet.core.log.AppLog.d { "PieceDownloader: probe failed (attempt $attempt)" }
                when (attempt) {
                    1, 2 -> delay(2_000L * attempt)                       // same link, a moment later
                    3 -> {
                        url = refreshedUrl(url, urlProvider(true)); delay(1_000L)
                    }       // fresh link
                    4 -> {
                        hdrs = hdrs.filterKeys { it.equals("User-Agent", true) }; delay(3_000L)
                    }

                    5 -> {
                        url = refreshedUrl(url, urlProvider(true)); delay(5_000L)
                    }

                    else -> throw e
                }
            }
        }
        val total = if (probe.length > 0) probe.length else totalLength
        if (total <= 0) throw Exception("The server did not say how big the stream is")
        com.michelle.raouf.fetch_jet.core.log.AppLog.d {
            "PieceDownloader: ${total / 1048576} MB, ranges=${probe.ranges}, connections=${if (probe.ranges) connections else 1}, host=${
                url.substringAfter(
                    "://"
                ).substringBefore('/')
            }"
        }
        val currentUrl = kotlinx.coroutines.flow.MutableStateFlow(url)
        val startedAtMs = TimeSource.Monotonic.markNow()

        val tag = probe.identity.strongETag
        val fingerprint = probe.identity.encode().encodeUtf8().sha256().hex()
        val verified = tag != null && probe.identity.resource.isNotEmpty() && probe.ranges
        val base = if (verified) "$partBase.$fingerprint" else "$partBase.fresh"
        val manifestPath = "$base.chunks".toPath()
        val ready = "$partBase.ready".toPath()
        val output = outputFile.toPath()
        if (verified && AppFileSystem.exists(ready) && AppFileSystem.metadataOrNull(output)?.size == total) {
            val saved = AppFileSystem.read(ready) { readUtf8() }
            if (saved.startsWith("$fingerprint ") && saved == "$fingerprint ${localDigest(output)}") {
                onProgress(Progress(total, total, 0, emptyList(), 0))
                return
            }
        }
        fun partPath(i: Int) = "$base.part$i".toPath()
        fun partSize(i: Int) = AppFileSystem.metadataOrNull(partPath(i))?.size ?: 0L
        manifestPath.parent?.let {
            try {
                AppFileSystem.createDirectories(it)
            } catch (_: Exception) {
            }
        }

        val wanted = connections.coerceIn(1, MAX_CONNECTIONS)
            .coerceAtMost((total / (512L * 1024)).toInt().coerceAtLeast(1))
        val n = if (probe.ranges) wanted else 1

        if (!verified || !AppFileSystem.exists(manifestPath)) {
            localWrite {
                val prefix = base.toPath().name + ".part"
                for (part in AppFileSystem.list(checkNotNull(manifestPath.parent))) {
                    if (part.name.startsWith(prefix) && part.name.removePrefix(prefix).toIntOrNull() != null)
                        AppFileSystem.delete(part)
                }
            }
        }
        val resumed = if (verified && AppFileSystem.exists(manifestPath)) {
            checkNotNull(ChunkLayout.fromManifest(AppFileSystem.read(manifestPath) { readUtf8() }, total, ::partSize)) {
                "Invalid saved media ranges"
            }
        } else null
        val initial = resumed ?: run {
            val size = total / n
            (0 until n).map { i ->
                val s = i * size
                val e = if (i == n - 1) total - 1 else s + size - 1
                val have = min(partSize(i), e - s + 1)
                DownloadChunk(i, s, e, have, have >= e - s + 1)
            }
        }
        val layout = Layout(initial, splittable = probe.ranges)
        fun persist(text: String) = localWrite {
            val tmp = "$manifestPath.tmp".toPath()
            AppFileSystem.write(tmp) { writeUtf8(text) }
            AppFileSystem.atomicMove(tmp, manifestPath)
        }
        persist(layout.manifest())

        val startMark = TimeSource.Monotonic.markNow()
        var lastSampleMs = 0L
        var lastSampleBytes = layout.total()
        var speed = 0L

        coroutineScope {
            val ticker = launch {
                while (isActive) {
                    delay(250)
                    val now = startMark.elapsedNow().inWholeMilliseconds
                    val got = layout.total()
                    if (now - lastSampleMs >= 1000) {
                        speed =
                            (got - lastSampleBytes) * 1000 / (now - lastSampleMs).coerceAtLeast(1)
                        lastSampleMs = now; lastSampleBytes = got
                    }
                    onProgress(Progress(got, total, speed, layout.snapshot(), n))
                    layout.manifestIfChanged()?.let(::persist)
                }
            }
            val refreshLock = Mutex()
            var lastRefreshMs = -60_000L
            layout.lastProgressMs = layout.nowMs()
            val workers = (0 until n).map {
                async {
                    var backoff = 1_000L
                    while (true) {
                        val piece = layout.next()
                        if (piece == null) {
                            if (!layout.hasPending()) break
                            delay(300); continue
                        }
                        try {
                            downloadPiece(
                                currentUrl.value,
                                hdrs,
                                piece,
                                partPath(piece.index),
                                rateLimiter,
                                total,
                                tag,
                                layout
                            )
                            layout.release(piece)
                            backoff = 1_000L
                        } catch (e: CancellationException) {
                            layout.release(piece); throw e
                        } catch (e: LocalWriteFailure) {
                            layout.release(piece)
                            throw e
                        } catch (e: ExpiredLinkException) {
                            if (layout.nowMs() - layout.lastProgressMs >= STALL_FAIL_MS) throw e
                            // The signed link ran out: ask for a new one (once a minute at most).
                            layout.fail(piece, "link expired", backoff)
                            backoff = (backoff * 2).coerceAtMost(20_000L)
                            refreshLock.withLock {
                                if (layout.nowMs() - lastRefreshMs > 60_000) {
                                    lastRefreshMs = layout.nowMs()
                                    val refreshed = try {
                                        urlProvider(true)
                                    } catch (cancel: CancellationException) {
                                        throw cancel
                                    } catch (_: Exception) {
                                        url
                                    }
                                    if (!verified || !probe.identity.canResume(probe(refreshedUrl(url, refreshed), hdrs).identity)) throw e
                                    url = refreshed
                                    currentUrl.value = refreshed
                                }
                            }
                        } catch (e: Exception) {
                            val stalled = layout.nowMs() - layout.lastProgressMs
                            if (stalled > STALL_FAIL_MS) throw Exception(
                                "No data for ${stalled / 1000}s · ${
                                    short(
                                        e
                                    )
                                }"
                            )
                            layout.fail(piece, short(e), backoff)
                            delay(backoff)
                            backoff = (backoff * 2).coerceAtMost(20_000L)
                        }
                    }
                }
            }
            try {
                workers.awaitAll()
            } finally {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    ticker.cancel()
                    ticker.join()
                    persist(layout.manifest())
                }
            }
        }

        val out = outputFile.toPath()
        assembleMediaParts(layout.ordered().map { it.index to it.length }, ::partPath, out, total)
        if (verified) localWrite {
            val tmp = "$ready.tmp".toPath()
            val digest = localDigest(out)
            currentCoroutineContext().ensureActive()
            AppFileSystem.write(tmp) { writeUtf8("$fingerprint $digest") }
            AppFileSystem.atomicMove(tmp, ready)
        }
        val secs = startedAtMs.elapsedNow().inWholeMilliseconds.coerceAtLeast(1) / 1000.0
        val mbps = ((total / 1048576.0 / secs) * 10).toLong() / 10.0
        com.michelle.raouf.fetch_jet.core.log.AppLog.d { "PieceDownloader: done ${total / 1048576} MB in ${secs.toLong()}s ($mbps MB/s)" }
        for (p in layout.ordered()) try {
            AppFileSystem.delete(partPath(p.index))
        } catch (_: Exception) {
        }
        try {
            AppFileSystem.delete(manifestPath)
        } catch (_: Exception) {
        }
        onProgress(
            Progress(
                total,
                total,
                0L,
                layout.snapshot().map { it.copy(isCompleted = true, isActive = false) },
                n
            )
        )
    }

    private fun refreshedUrl(original: String, candidate: String): String {
        if (original == candidate || original.substringBefore("://").lowercase() != candidate.substringBefore("://").lowercase() ||
            CapturedHeaders.serverOf(original) != CapturedHeaders.serverOf(candidate))
            throw ExpiredLinkException("Media link could not be renewed")
        return candidate
    }

    private class Probe(val length: Long, val ranges: Boolean, val identity: FileIdentity)

    /** One tiny ranged request: tells the size and whether the server honours Range. */
    private suspend fun probe(url: String, headers: Map<String, String>): Probe {
        return client.prepareGet(url) {
            applyHeaders(headers)
            header(HttpHeaders.Range, "bytes=0-0")
        }.execute { r ->
            val code = r.status.value
            if (code == 403 || code == 410) {
                val body = try {
                    r.bodyAsText().take(200)
                } catch (_: Exception) {
                    ""
                }
                throw ExpiredLinkException("HTTP $code", body)
            }
            if (code !in 200..299) throw Exception("HTTP $code")
            val range = r.headers["Content-Range"] // bytes 0-0/12345
            val len = range?.substringAfter('/')?.trim()?.toLongOrNull()
                ?: r.headers[HttpHeaders.ContentLength]?.toLongOrNull() ?: -1L
            if (code == 206) check(matchesPieceRange(range, 0L, 0L, len)) { "Invalid media probe range" }
            Probe(len, code == 206, FileIdentity(r.headers[HttpHeaders.ETag]?.trim().orEmpty(), "", len,
                httpResourceKey(r.request.url.toString())))
        }
    }

    private suspend fun downloadPiece(
        url: String,
        headers: Map<String, String>,
        piece: Layout.Piece,
        partPath: Path,
        rateLimiter: RateLimiter?,
        total: Long,
        tag: String?,
        layout: Layout
    ) {
        val existing = AppFileSystem.metadataOrNull(partPath)?.size ?: 0L
        piece.downloaded = min(existing, piece.length)
        if (piece.downloaded < existing) trimFile(partPath, piece.downloaded)
        if (piece.isCompleted) return
        val from = piece.start + piece.downloaded
        val end = piece.end
        client.prepareGet(url) {
            applyHeaders(headers)
            if (layout.splittable || from > 0) {
                header(HttpHeaders.Range, "bytes=$from-$end")
                if (tag != null) header(HttpHeaders.IfRange, tag)
            }
        }.execute { r ->
            val code = r.status.value
            if (code == 403 || code == 410) throw ExpiredLinkException("HTTP $code")
            if (code == 200 && (layout.splittable || from > 0)) throw Exception("HTTP 200 to a Range request")
            if (code != 206 && code != 200) throw Exception("HTTP $code")
            if (tag != null && r.headers[HttpHeaders.ETag]?.trim()?.let { it != tag } == true)
                throw IllegalStateException("Media changed during transfer")
            val range = r.headers[HttpHeaders.ContentRange]
            if (code == 206 && !matchesPieceRange(range, from, end, total)) {
                throw IllegalStateException("Invalid media Content-Range")
            }
            val last = if (code == 206) range!!.substringBefore('/').substringAfter('-').trim().toLong() else end
            if (code == 206 && r.headers[HttpHeaders.ContentLength]?.toLongOrNull()?.let { it != last - from + 1 } == true) {
                throw IllegalStateException("Invalid media Content-Length")
            }
            val ch: ByteReadChannel = r.downloadChannel()
            val sink = localWrite { AppFileSystem.appendingSink(partPath).buffer() }
            try {
                val buf = ByteArray(64 * 1024)
                var winStart = TimeSource.Monotonic.markNow();
                var winBytes = 0L
                while (!ch.isClosedForRead) {
                    val read = ch.readAvailable(buf, 0, buf.size)
                    if (read <= 0) break
                    val allowed = min(piece.end, last) - piece.start + 1 - piece.downloaded
                    if (allowed <= 0) break
                    val w = min(read.toLong(), allowed).toInt()
                    localWrite { sink.write(buf, 0, w) }
                    piece.downloaded += w
                    piece.lastError = null
                    layout.lastProgressMs = layout.nowMs()
                    winBytes += w
                    val ms = winStart.elapsedNow().inWholeMilliseconds
                    if (ms >= 1000) {
                        piece.speed = winBytes * 1000 / ms; winStart =
                            TimeSource.Monotonic.markNow(); winBytes = 0
                    }
                    rateLimiter?.acquire(w)
                    if (piece.isCompleted) break
                }
            } finally {
                localWrite { sink.close() }
            }
            if (piece.start + piece.downloaded <= from) throw IllegalStateException("Empty media range response")
        }
    }

    private fun io.ktor.client.request.HttpRequestBuilder.applyHeaders(extra: Map<String, String>) {
        headers[HttpHeaders.AcceptEncoding] = "identity"
        headers[HttpHeaders.Accept] = "*/*"
        if (extra.keys.none { it.equals("User-Agent", true) }) headers[HttpHeaders.UserAgent] = UA
        for ((k, v) in extra) {
            if (k.isBlank() || v.isBlank() || v.any { it == '\r' || it == '\n' }) continue
            if (k.equals("Accept-Encoding", true)) continue // we must get raw bytes
            headers[k] = v
        }
    }

    private fun short(e: Exception) = (e.message ?: "error").substringBefore('\n').take(60)

    class ExpiredLinkException(msg: String, val body: String = "") : Exception(msg)

    /** The live piece map (see HttpChunkDownloader.ChunkLayout). */
    class Layout(initial: List<DownloadChunk>, val splittable: Boolean) {
        class Piece(val index: Int, val start: Long, initialEnd: Long, initialDownloaded: Long) {
            @Volatile
            var end: Long = initialEnd
            @Volatile
            var downloaded: Long = initialDownloaded
            @Volatile
            var running = false
            @Volatile
            var speed = 0L
            @Volatile
            var lastError: String? = null
            @Volatile
            var retryAtMs = 0L
            val length: Long get() = end - start + 1
            val isCompleted: Boolean get() = downloaded >= length
            val remaining: Long get() = (length - downloaded).coerceAtLeast(0L)
        }

        private val mutex = Mutex()
        private val pieces = ArrayList<Piece>()
        private var changed = false
        private val clock = TimeSource.Monotonic.markNow()
        fun nowMs(): Long = clock.elapsedNow().inWholeMilliseconds
        @Volatile
        var lastProgressMs: Long = 0L

        init {
            initial.forEach {
                pieces.add(
                    Piece(
                        it.chunkIndex,
                        it.startByte,
                        it.endByte,
                        it.downloadedBytes
                    )
                )
            }
        }

        suspend fun total(): Long =
            mutex.withLock { pieces.sumOf { min(it.downloaded, it.length) } }

        suspend fun snapshot(): List<DownloadChunk> = mutex.withLock {
            pieces.sortedBy { it.start }.map {
                DownloadChunk(
                    it.index, it.start, it.end, min(it.downloaded, it.length), it.isCompleted,
                    isActive = it.running && !it.isCompleted,
                    speedBytesPerSec = if (it.running) it.speed else 0L,
                    note = if (!it.isCompleted && !it.running) it.lastError else null
                )
            }
        }

        suspend fun ordered(): List<Piece> = mutex.withLock { pieces.sortedBy { it.start } }
        suspend fun next(): Piece? = mutex.withLock {
            val now = nowMs()
            pieces.firstOrNull { !it.running && !it.isCompleted && it.retryAtMs <= now }
                ?.also { it.running = true }
                ?: (if (splittable) split()?.also { it.running = true } else null)
        }

        suspend fun hasPending(): Boolean =
            mutex.withLock { pieces.any { !it.running && !it.isCompleted } }

        suspend fun release(p: Piece) = mutex.withLock { p.running = false; p.speed = 0L }
        suspend fun fail(p: Piece, error: String, delayMs: Long) = mutex.withLock {
            p.running = false; p.speed = 0L; p.lastError = error; p.retryAtMs = nowMs() + delayMs
        }

        private fun split(): Piece? {
            val victim = pieces.filter { it.running && it.remaining >= MIN_SPLIT_BYTES * 2 }
                .maxByOrNull { it.remaining } ?: return null
            val pos = victim.start + victim.downloaded
            val mid = pos + victim.remaining / 2
            val p = Piece(pieces.maxOf { it.index } + 1, mid, victim.end, 0L)
            victim.end = mid - 1
            pieces.add(p); changed = true
            return p
        }

        suspend fun manifestIfChanged(): String? = mutex.withLock {
            if (!changed) null else {
                changed = false; text()
            }
        }

        suspend fun manifest(): String = mutex.withLock { text() }
        private fun text() = pieces.joinToString("\n") { "${it.index} ${it.start} ${it.end}" }

        companion object {
            fun fromManifest(m: String, partSize: (Int) -> Long): List<DownloadChunk>? =
                ChunkLayout.fromManifest(m, 0L, partSize)
        }
    }

    companion object {
        const val MAX_CONNECTIONS = 32
        const val MIN_SPLIT_BYTES = 1L * 1024 * 1024
        const val STALL_FAIL_MS = 180_000L
        private const val UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    }
}

internal suspend fun assembleMediaParts(
    pieces: List<Pair<Int, Long>>,
    partPath: (Int) -> Path,
    out: Path,
    total: Long
) {
    currentCoroutineContext().ensureActive()
    out.parent?.let {
        try {
            AppFileSystem.createDirectories(it)
        } catch (_: Exception) {
        }
    }
    AppFileSystem.sink(out).buffer().use { sink ->
        for ((index, length) in pieces) {
            val pp = partPath(index)
            if (!AppFileSystem.exists(pp)) throw Exception("Piece $index is missing")
            AppFileSystem.source(pp).buffer().use { src ->
                var left = length
                val buf = ByteArray(256 * 1024)
                while (left > 0) {
                    currentCoroutineContext().ensureActive()
                    val r = src.read(buf, 0, min(buf.size.toLong(), left).toInt())
                    check(r > 0) { "Incomplete media part" }
                    sink.write(buf, 0, r); left -= r
                }
            }
        }
    }
    currentCoroutineContext().ensureActive()
    val size = AppFileSystem.metadataOrNull(out)?.size ?: 0L
    if (size != total) throw Exception("Assembled $size bytes, expected $total")
}
