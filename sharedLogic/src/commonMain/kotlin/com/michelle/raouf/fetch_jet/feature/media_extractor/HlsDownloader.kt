package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.core.filesystem.storageAt
import com.michelle.raouf.fetch_jet.core.filesystem.checkCapacity
import com.michelle.raouf.fetch_jet.feature.http_downloader.localWrite
import com.michelle.raouf.fetch_jet.feature.http_downloader.localDigest
import com.michelle.raouf.fetch_jet.core.log.AppLog
import com.michelle.raouf.fetch_jet.feature.http_downloader.HostTransfers
import com.michelle.raouf.fetch_jet.feature.http_downloader.ServerBusyException
import com.michelle.raouf.fetch_jet.feature.http_downloader.Speedometer
import com.michelle.raouf.fetch_jet.feature.http_downloader.parseRetryAfterMs
import com.michelle.raouf.fetch_jet.core.network.bindRequestHeaders
import com.michelle.raouf.fetch_jet.core.network.sameOriginAs
import com.michelle.raouf.fetch_jet.core.network.CapturedHeaders
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.tbib.kmp_localization.LocalizationManager
import io.ktor.http.Url
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.head
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okio.ByteString.Companion.encodeUtf8
import okio.Path.Companion.toPath

/**
 * FetchJet's own HLS (.m3u8) engine, for sites whose CDN turns yt-dlp / ffmpeg away
 * (Cloudflare "anti-bot" on Udemy and others) while the app's HTTP client, like the browser,
 * gets through. Shared by every platform:
 *  1. the master playlist is read and its renditions become the quality list,
 *  2. the chosen rendition's segments (and AES-128 key, if any) are fetched in parallel with
 *     the browser's Cookie / Referer, into the task's cache folder,
 *  3. a local copy of the playlist points at those files and ffmpeg (offline) joins them
 *     into one .mp4 - ffmpeg never touches the network, so the CDN cannot block it.
 */
object HlsDownloader {

    /** Marks a quality entry / task that this engine handles. */
    const val FORMAT_ID = "fjhls"

    private const val BROWSER_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"

    data class Variant(
        val url: String,
        val bandwidth: Long,
        val width: Int,
        val height: Int,
        val codecs: String,
        val audioUrl: String? = null
    ) {
        val label: String
            get() = when {
                height > 0 -> "${com.michelle.raouf.fetch_jet.domain.model.pictureLines(width, height)}p"
                bandwidth > 0 -> "${bandwidth / 1000} kbps"
                else -> "Stream"
            }
    }

    fun isHlsUrl(url: String): Boolean =
        url.substringBefore('?').substringBefore('#').lowercase().endsWith(".m3u8")

    private fun resolve(base: String, ref: String): String {
        if (ref.startsWith("http://", true) || ref.startsWith("https://", true)) return ref
        val b = base.substringBefore('?').substringBefore('#')
        if (ref.startsWith("//")) return b.substringBefore("://") + ":" + ref
        if (ref.startsWith("/")) {
            val schemeHost =
                b.substringBefore("://") + "://" + b.substringAfter("://").substringBefore('/')
            return schemeHost + ref
        }
        return b.substringBeforeLast('/') + "/" + ref
    }

    private fun attrs(line: String): Map<String, String> {
        // KEY=VALUE,KEY="quoted, value",...
        val out = mutableMapOf<String, String>()
        var i = 0
        val s = line.substringAfter(':', "")
        while (i < s.length) {
            val eq = s.indexOf('=', i); if (eq < 0) break
            val key = s.substring(i, eq).trim()
            var j = eq + 1
            val value: String
            if (j < s.length && s[j] == '"') {
                val end = s.indexOf('"', j + 1).let { if (it < 0) s.length else it }
                value = s.substring(j + 1, end); j = end + 1
            } else {
                val end = s.indexOf(',', j).let { if (it < 0) s.length else it }
                value = s.substring(j, end); j = end
            }
            out[key] = value
            if (j < s.length && s[j] == ',') j++
            i = j
        }
        return out
    }

    private suspend fun fetchText(
        client: HttpClient,
        url: String,
        headers: Map<String, String>
    ): String {
        val r = client.get(url) { applyHeaders(headers) }
        if (!r.status.isSuccess()) throw Exception("HTTP ${r.status.value} for playlist")
        return r.bodyAsText()
    }

    internal fun headersFor(source: String, target: String, headers: Map<String, String>): Map<String, String> {
        if (headers.isEmpty() || CapturedHeaders.serverOf(source) == null || CapturedHeaders.serverOf(target) == null ||
            !Url(source).sameOriginAs(Url(target))
        ) return emptyMap()
        val scope = headers[CapturedHeaders.SCOPE]?.substringBefore('|')
        return if (scope == null || scope == CapturedHeaders.serverOf(target)) headers else emptyMap()
    }

    private fun io.ktor.client.request.HttpRequestBuilder.applyHeaders(h: Map<String, String>) {
        bindRequestHeaders(h.keys)
        h.forEach { (k, v) -> if (v.isNotBlank()) header(k, v) }
        if (h.keys.none { it.equals("User-Agent", true) }) header(HttpHeaders.UserAgent, BROWSER_UA)
        header(HttpHeaders.Accept, "*/*")
    }

    /**
     * Renditions of a master playlist, best first. A media playlist (segments, no renditions)
     * gives one variant = the URL itself. Throws when the playlist cannot be read.
     */
    suspend fun listVariants(
        client: HttpClient,
        url: String,
        headers: Map<String, String>
    ): List<Variant> {
        val text = fetchText(client, url, headers)
        if (!text.trimStart().startsWith("#EXTM3U")) throw Exception("Not an HLS playlist")
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        // Sound kept in its own playlists: URI per group, the default rendition first. A group
        // without a URI means the sound is inside the video segments.
        val audioGroups = lines.filter { it.startsWith("#EXT-X-MEDIA:") }.map { attrs(it) }
            .filter { it["TYPE"] == "AUDIO" && !it["GROUP-ID"].isNullOrBlank() }
            .groupBy { it.getValue("GROUP-ID") }
            .mapValues { (_, renditions) ->
                val best = renditions.firstOrNull { it["DEFAULT"] == "YES" }
                    ?: renditions.firstOrNull { it["AUTOSELECT"] == "YES" } ?: renditions.first()
                best["URI"]?.takeIf { it.isNotBlank() }?.let { resolve(url, it) }
            }
        val variants = mutableListOf<Variant>()
        var i = 0
        while (i < lines.size) {
            val l = lines[i]
            if (l.startsWith("#EXT-X-STREAM-INF")) {
                val a = attrs(l)
                val res = a["RESOLUTION"]?.split('x')
                val next = lines.drop(i + 1).takeWhile { !it.startsWith("#EXT") }.firstOrNull { !it.startsWith("#") }.orEmpty()
                if (next.isNotBlank()) variants.add(
                    Variant(
                        url = resolve(url, next),
                        bandwidth = (a["AVERAGE-BANDWIDTH"] ?: a["BANDWIDTH"])?.toLongOrNull()
                            ?: 0L,
                        width = res?.getOrNull(0)?.toIntOrNull() ?: 0,
                        height = res?.getOrNull(1)?.toIntOrNull() ?: 0,
                        codecs = a["CODECS"] ?: "",
                        audioUrl = a["AUDIO"]?.let { audioGroups[it] }
                    )
                )
            }
            i++
        }
        if (variants.isEmpty()) {
            // a media playlist: one quality
            if (lines.any { it.startsWith("#EXT-X-STREAM-INF") } || lines.none { it.startsWith("#EXTINF") }) throw Exception("Playlist has no streams")
            return listOf(Variant(url, 0L, 0, 0, ""))
        }
        return variants.distinctBy { it.url }
            .sortedWith(compareByDescending<Variant> { it.height }.thenByDescending { it.bandwidth })
    }

    /** Total duration (seconds) of a rendition, from its playlist's #EXTINF lines. */
    suspend fun durationSeconds(
        client: HttpClient,
        playlistUrl: String,
        headers: Map<String, String>
    ): Long = try {
        val (segments, _) = readMedia(client, playlistUrl, headers)
        segments.sumOf { it.duration }.toLong()
    } catch (_: Exception) {
        0L
    }

    private const val SIZE_SAMPLES = 32
    private const val SIZE_SAMPLES_NEEDED = 20
    private const val SIZE_SAMPLES_AT_ONCE = 8

    /**
     * The bytes this stream will download, from the size of parts taken all along it (nothing is
     * downloaded: byte ranges say it, else the server is asked for one byte of a part). -1 when
     * the server does not tell.
     */
    suspend fun sampledBytes(client: HttpClient, url: String, headers: Map<String, String>): Long {
        val parts = readMedia(client, url, headers).first.filter { !it.isInit }
        val seconds = parts.sumOf { it.duration }
        if (parts.isEmpty() || seconds <= 0.0) return -1L
        val ranges = parts.map { it.byteRange?.substringBefore('@')?.trim()?.toLongOrNull() }
        if (ranges.all { it != null }) return ranges.sumOf { it ?: 0L }
        val picked = sampleIndexes(parts.size, SIZE_SAMPLES).map { parts[it] }
        val turns = Semaphore(SIZE_SAMPLES_AT_ONCE)
        val known = coroutineScope {
            picked.map { part ->
                async { turns.withPermit { partBytes(client, part.url, headersFor(url, part.url, headers))?.let { it to part.duration } } }
            }.awaitAll().filterNotNull()
        }
        if (known.size < minOf(SIZE_SAMPLES_NEEDED, picked.size)) return -1L
        return scaledBytes(known, seconds)
    }

    /** [count] places spread over [size] items, each in the middle of its share. */
    fun sampleIndexes(size: Int, count: Int): List<Int> =
        if (size <= count) (0 until size).toList()
        else (0 until count).map { ((it + 0.5) * size / count).toInt() }

    /** The bytes of [totalSeconds] at the rate of the sampled (bytes, seconds) parts. */
    fun scaledBytes(samples: List<Pair<Long, Double>>, totalSeconds: Double): Long {
        val sampledSeconds = samples.sumOf { it.second }
        if (sampledSeconds <= 0.0) return -1L
        return (samples.sumOf { it.first } / sampledSeconds * totalSeconds).toLong()
    }

    private suspend fun partBytes(client: HttpClient, url: String, headers: Map<String, String>): Long? = try {
        client.prepareGet(url) {
            applyHeaders(headers)
            header(HttpHeaders.Range, "bytes=0-0")
        }.execute { r ->
            when (r.status.value) {
                206 -> com.michelle.raouf.fetch_jet.domain.model
                    .totalFromContentRange(r.headers[HttpHeaders.ContentRange])
                200 -> r.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                else -> null
            }?.takeIf { it > 0L }
        }
    } catch (e: kotlin.coroutines.cancellation.CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    internal class Segment(
        val url: String,
        val duration: Double,
        val keyUrl: String?,
        val iv: String?,
        val byteRange: String?,
        val isInit: Boolean = false,
        val discontinuity: Boolean = false
    )

    private suspend fun readMedia(
        client: HttpClient,
        url: String,
        headers: Map<String, String>,
        onVod: (Boolean) -> Unit = {}
    ): Pair<List<Segment>, List<String>> {
        var text = fetchText(client, url, headers)
        var lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        // Given a master by mistake: follow its best rendition.
        if (lines.any { it.startsWith("#EXT-X-STREAM-INF") }) {
            val best = listVariants(client, url, headers).first()
            text = fetchText(client, best.url, headersFor(url, best.url, headers))
            lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
            onVod("#EXT-X-ENDLIST" in lines)
            return readMediaLines(best.url, lines)
        }
        onVod("#EXT-X-ENDLIST" in lines)
        return readMediaLines(url, lines)
    }

    internal fun resolvedRange(raw: String, previous: String? = null): String {
        val length = raw.substringBefore('@').toLongOrNull()
        require(length != null && length > 0) { "Invalid HLS range length" }
        val offset = if ('@' in raw) raw.substringAfter('@').toLongOrNull()
        else previous?.let { it.substringAfter('@').toLong() + it.substringBefore('@').toLong() }
        require(offset != null && offset >= 0 && offset <= Long.MAX_VALUE - length) { "Invalid HLS range offset" }
        return "$length@$offset"
    }

    internal fun checkRange(range: String, status: Int, header: String?, bytes: Long?) {
        val length = range.substringBefore('@').toLong()
        val start = range.substringAfter('@').toLong()
        val end = start + length - 1
        val value = header?.trim().orEmpty()
        check(status == 206 && value.substringBefore('/').equals("bytes $start-$end", true) &&
            ('/' in value) && (value.substringAfter('/') == "*" ||
                (value.substringAfter('/').toLongOrNull() ?: 0L) > end) &&
            (bytes == null || length == bytes)) { "Invalid HLS range response" }
    }

    internal fun readMediaLines(
        url: String,
        lines: List<String>
    ): Pair<List<Segment>, List<String>> {
        val segments = mutableListOf<Segment>()
        val header = mutableListOf<String>()
        var keyUrl: String? = null
        var iv: String? = null
        var duration = 0.0
        var byteRange: String? = null
        var discontinuity = false
        for (l in lines) {
            when {
                l == "#EXT-X-DISCONTINUITY" -> discontinuity = true
                l.startsWith("#EXT-X-KEY") -> {
                    val a = attrs(l)
                    if (a["METHOD"] == "NONE") {
                        keyUrl = null; iv = null
                    } else {
                        keyUrl = a["URI"]?.let { resolve(url, it) }; iv = a["IV"]
                        if (a["METHOD"] != null && a["METHOD"] != "AES-128") throw Exception("DRM-protected stream (${a["METHOD"]})")
                    }
                }

                l.startsWith("#EXTINF") -> duration =
                    l.substringAfter(':').substringBefore(',').toDoubleOrNull() ?: 0.0

                l.startsWith("#EXT-X-BYTERANGE") -> byteRange = l.substringAfter(':')
                l.startsWith("#EXT-X-MAP") -> {
                    val a = attrs(l); a["URI"]?.let {
                        segments.add(
                            Segment(
                                resolve(url, it),
                                0.0,
                                keyUrl,
                                iv,
                                a["BYTERANGE"]?.let { range -> resolvedRange(range) },
                                isInit = true,
                                discontinuity = discontinuity
                            )
                        )
                        discontinuity = false
                    }
                }

                l.startsWith("#EXT-X-TARGETDURATION") || l.startsWith("#EXT-X-VERSION") ||
                        l.startsWith("#EXT-X-PLAYLIST-TYPE") || l.startsWith("#EXT-X-MEDIA-SEQUENCE") ||
                        l.startsWith("#EXT-X-INDEPENDENT-SEGMENTS") -> header.add(l)

                l.startsWith("#") -> {}
                else -> {
                    val resource = resolve(url, l)
                    val previous = segments.lastOrNull { !it.isInit }?.takeIf { it.url == resource }
                    segments.add(
                        Segment(
                            resource,
                            duration,
                            keyUrl,
                            iv,
                            byteRange?.let { resolvedRange(it, previous?.byteRange) },
                            discontinuity = discontinuity
                        )
                    ); duration = 0.0; byteRange = null; discontinuity = false
                }
            }
        }
        if (segments.isEmpty()) throw Exception("Playlist has no segments")
        return segments to header
    }

    internal fun buildLocalPlaylist(
        headerLines: List<String>,
        segments: List<Segment>,
        keyFiles: Map<String, String>,
        segName: (Int) -> String
    ): String = buildString {
        appendLine("#EXTM3U")
        headerLines.filterNot { it.startsWith("#EXT-X-INDEPENDENT-SEGMENTS") }
            .forEach { appendLine(it) }
        var lastKey: String? = null
        segments.forEachIndexed { i, s ->
            if (s.discontinuity) appendLine("#EXT-X-DISCONTINUITY")
            if (s.keyUrl != lastKey) {
                if (s.keyUrl == null) appendLine("#EXT-X-KEY:METHOD=NONE")
                else appendLine("#EXT-X-KEY:METHOD=AES-128,URI=\"${keyFiles[s.keyUrl]}\"" + (s.iv?.let { ",IV=$it" }
                    ?: ""))
                lastKey = s.keyUrl
            }
            if (s.isInit) {
                appendLine("#EXT-X-MAP:URI=\"${segName(i)}\"")
            } else {
                appendLine("#EXTINF:${s.duration},")
                appendLine(segName(i))
            }
        }
        appendLine("#EXT-X-ENDLIST")
    }

    /**
     * Downloads [playlistUrl] into [outputFile] (.mp4). When the sound has its own playlist
     * ([audioUrl], or the one a master playlist names) both are downloaded and merged.
     * [onStep] names the part being downloaded.
     */
    suspend fun download(
        client: HttpClient,
        playlistUrl: String,
        headers: Map<String, String>,
        workDir: String,
        outputFile: String,
        parallel: Int = 6,
        isCancelled: () -> Boolean = { false },
        onProgress: (Float, Long, Long, Long) -> Unit = { _, _, _, _ -> },
        onPieces: ((List<com.michelle.raouf.fetch_jet.domain.model.DownloadChunk>, Int) -> Unit)? = null,
        onPostProcess: ((String, Float) -> Unit)? = null,
        clipStartSec: Double? = null,
        clipEndSec: Double? = null,
        onClipOffset: (Double) -> Unit = {},
        audioUrl: String? = null,
        onStep: (String) -> Unit = {},
        onVerifiedPart: () -> Unit = {},
        resumeTask: Boolean = false
    ): Boolean = withContext(Dispatchers.IO) {
        var videoUrl = playlistUrl
        var soundUrl = audioUrl?.takeIf { it.isNotBlank() }
        if (soundUrl == null && fetchText(client, playlistUrl, headers).contains("#EXT-X-STREAM-INF")) {
            val best = listVariants(client, playlistUrl, headers).first()
            videoUrl = best.url
            soundUrl = best.audioUrl
        }
        val fs = AppFileSystem
        val scope = buildString {
            appendLine(playlistUrl)
            appendLine(videoUrl)
            appendLine(soundUrl)
            headers.entries.sortedBy { it.key }.forEach { (key, value) ->
                appendLine(key.length.toString() + ":" + key + value.length + ":" + value)
            }
        }.encodeUtf8().sha256().hex()
        val root = workDir.toPath()
        fs.createDirectories(root)
        val source = root / "hls.source.part"
        val previousScope = if (fs.exists(source)) fs.read(source) { readUtf8() } else null
        val changed = previousScope != null && previousScope != scope
        val refreshed = changed && resumeTask
        val staging = if (changed && !resumeTask) root / "hls-$scope" else root
        if (previousScope == null) {
            if (resumeTask && (fs.exists(root / "hls-parts") || fs.list(root).any { cachedPart.matches(it.name) })) {
                unverifiedSource()
            }
            val temp = root / "hls.source.tmp"
            fs.write(temp) { writeUtf8(scope) }
            fs.atomicMove(temp, source)
        }
        if (soundUrl == null || soundUrl == videoUrl) {
            if (refreshed && fs.exists(root / "hls-parts")) unverifiedSource()
            return@withContext downloadRendition(
                client, videoUrl, headersFor(playlistUrl, videoUrl, headers), staging.toString(), outputFile, parallel, isCancelled,
                onProgress, onPieces, onPostProcess, clipStartSec, clipEndSec, onClipOffset, onVerifiedPart, refreshed
            )
        }

        if (refreshed && fs.exists(root / "hls.sha256.part")) unverifiedSource()
        val dir = staging / "hls-parts"
        fs.createDirectories(dir)
        val videoFile = dir / "video.mp4"
        val audioFile = dir / "audio.mp4"
        var videoOffset = 0.0
        var audioOffset = 0.0

        // A part joined on an earlier run is kept: it only gets its final name once complete.
        suspend fun part(
            url: String,
            name: String,
            target: okio.Path,
            offsetOf: (Double) -> Unit,
            progress: (Float, Long, Long, Long) -> Unit
        ): Boolean {
            val marker = dir / "$name.joined"
            var fingerprint = ""
            var validators: String? = null
            var reused = false
            val joining = dir / "$name.joining.mp4"
            val done = downloadRendition(
                client, url, headersFor(playlistUrl, url, headers), (dir / name).toString(), joining.toString(), parallel,
                isCancelled, progress, onPieces, null, clipStartSec, clipEndSec, offsetOf, onVerifiedPart,
                refreshed, onJoined = { validators = it }
            ) { identity, verify ->
                fingerprint = identity
                val size = fs.metadataOrNull(target)?.size ?: 0
                if (size > 0) {
                    if (!fs.exists(marker)) unverifiedSource()
                    val saved = fs.read(marker) { readUtf8() }
                    if (!saved.startsWith("$identity ")) unverifiedSource()
                    val current = verify() ?: unverifiedSource()
                    val digest = localDigest(target)
                    val stableProof = "$identity ${current.stable} $digest"
                    val exactProof = "$identity ${current.exact} $digest"
                    if (saved != stableProof && saved != exactProof) unverifiedSource()
                    if (saved != stableProof) {
                        val temp = dir / "$name.joined.tmp"
                        fs.write(temp) { writeUtf8(stableProof) }
                        fs.atomicMove(temp, marker)
                    }
                    reused = true
                    progress(1f, size, size, 0)
                }
                reused
            }
            if (done && !reused) localWrite {
                check((fs.metadata(joining).size ?: 0) > 0)
                val digest = localDigest(joining)
                fs.atomicMove(joining, target)
                val temp = dir / "$name.joined.tmp"
                fs.write(temp) { writeUtf8("$fingerprint $validators $digest") }
                fs.atomicMove(temp, marker)
            }
            return done
        }

        onStep("Downloading video (1/2)")
        var videoBytes = 0L
        val videoDone = part(videoUrl, "video", videoFile, { videoOffset = it }) { f, got, est, speed ->
            videoBytes = got
            onProgress(f * VIDEO_SHARE, got, est, speed)
        }
        if (!videoDone) return@withContext false
        videoBytes = fs.metadata(videoFile).size ?: videoBytes

        onStep("Downloading audio (2/2)")
        val audioDone = part(soundUrl, "audio", audioFile, { audioOffset = it }) { f, got, est, speed ->
            onProgress(
                VIDEO_SHARE + f * (1f - VIDEO_SHARE), videoBytes + got,
                if (est > 0L) videoBytes + est else 0L, speed
            )
        }
        if (!audioDone) return@withContext false

        onPostProcess?.invoke("Merging video and audio", -1f)
        onClipOffset(videoOffset)
        // A clip starts each part on its own segment boundary: the sound is shifted to match.
        val shift = audioOffset - videoOffset
        localWrite {
            val expected = (fs.metadata(videoFile).size ?: 0L) + (fs.metadata(audioFile).size ?: 0L)
            storageAt(outputFile.toPath().parent)?.checkCapacity(expected, expected, "HLS merge")
        }
        val merged = runLocalFfmpeg(
            buildList {
                addAll(listOf("-y", "-hide_banner", "-loglevel", "error", "-i", videoFile.toString()))
                if (shift != 0.0) addAll(listOf("-itsoffset", shift.toString()))
                addAll(
                    listOf(
                        "-i", audioFile.toString(), "-map", "0:v:0", "-map", "1:a:0",
                        "-c", "copy", "-movflags", "+faststart", outputFile
                    )
                )
            }
        )
        currentCoroutineContext().ensureActive()
        if (!merged) {
            if (isCancelled()) return@withContext false
            throw Exception("ffmpeg could not put the streams together")
        }
        try {
            fs.deleteRecursively(dir)
        } catch (_: Exception) {
        }
        true
    }

    /**
     * Downloads [playlistUrl] (a rendition or a media playlist) into [outputFile] (.mp4).
     * [workDir] keeps the segments between runs, so a paused / failed download continues where
     * it stopped. [isCancelled] is polled between segments. [onProgress](fraction, bytes so far,
     * estimated total, speed B/s).
     */
    private suspend fun downloadRendition(
        client: HttpClient,
        playlistUrl: String,
        headers: Map<String, String>,
        workDir: String,
        outputFile: String,
        parallel: Int = 6,
        isCancelled: () -> Boolean = { false },
        onProgress: (Float, Long, Long, Long) -> Unit = { _, _, _, _ -> },
        /** The segment map for the pieces bar: one chunk per segment (virtual, equal-sized units). */
        onPieces: ((List<com.michelle.raouf.fetch_jet.domain.model.DownloadChunk>, Int) -> Unit)? = null,
        onPostProcess: ((String, Float) -> Unit)? = null,
        /** Clip: only the parts between these seconds are fetched (null = whole video). */
        clipStartSec: Double? = null,
        clipEndSec: Double? = null,
        onClipOffset: (Double) -> Unit = {},
        onVerifiedPart: (() -> Unit)? = null,
        refreshed: Boolean = false,
        onJoined: ((String?) -> Unit)? = null,
        reuseJoined: suspend (String, suspend () -> ResourceStamp?) -> Boolean = { _, _ -> false }
    ): Boolean = withContext(Dispatchers.IO) {
        val fs = AppFileSystem
        val dir = workDir.toPath()
        fs.createDirectories(dir)
        var vod = false
        val (allSegments, headerLines) = readMedia(client, playlistUrl, headers) { vod = it }
        val clip = clipStartSec != null || clipEndSec != null
        // Clip = the segments that overlap [start, end] (init segment always kept); ffmpeg
        // then trims the few seconds at both edges exactly.
        var clipOffsetSec = 0.0
        val segments = if (clipStartSec == null && clipEndSec == null) allSegments else {
            val start = clipStartSec ?: 0.0
            val end = clipEndSec ?: Double.MAX_VALUE
            require(start.isFinite() && start >= 0.0 && end.isFinite() && end > start &&
                allSegments.all { it.isInit || (it.duration.isFinite() && it.duration > 0.0) }
            ) { "Cannot select a clip without valid segment timing" }
            var t = 0.0
            val kept = mutableListOf<Segment>()
            var firstKeptStart: Double? = null
            for (seg in allSegments) {
                if (seg.isInit) {
                    kept.add(seg); continue
                }
                val segEnd = t + seg.duration
                if (segEnd > start && t < end) {
                    if (firstKeptStart == null) firstKeptStart = t
                    kept.add(seg)
                }
                t = segEnd
            }
            clipOffsetSec = firstKeptStart ?: 0.0
            kept
        }
        if (segments.none { !it.isInit }) throw Exception("Nothing to download in that time range")
        AppLog.d { "HLS: ${segments.size}/${allSegments.size} segments" }

        val canVerify = vod && onVerifiedPart != null && segments.all { it.keyUrl == null }
        val identity = buildString {
            appendLine("hls-v2")
            if (clip) {
                appendLine("clip-v1 $clipStartSec $clipEndSec $clipOffsetSec")
            }
            appendLine(stableIdentityUrl(playlistUrl))
            headerLines.forEach { appendLine(it) }
            for (seg in segments) {
                appendLine(stableIdentityUrl(seg.url))
                appendLine(seg.keyUrl?.let(::stableIdentityUrl))
                appendLine("${seg.byteRange} ${seg.iv} ${seg.duration} ${seg.isInit} ${seg.discontinuity}")
            }
        }.encodeUtf8().sha256().hex()
        val segName: (Int) -> String = { i -> "seg${i.toString().padStart(6, '0')}.ts" }
        suspend fun verifyJoined(): ResourceStamp? {
            if (!canVerify) return null
            val stableStamps = StringBuilder()
            val exactStamps = StringBuilder()
            for (segment in segments) {
                if (isCancelled()) throw CancellationException("paused")
                val scoped = headersFor(playlistUrl, segment.url, headers)
                val stamp = remoteStamp(client, segment, scoped) ?: return null
                stableStamps.append(stamp.stable)
                exactStamps.append(stamp.exact)
            }
            return ResourceStamp(stableStamps.toString().encodeUtf8().sha256().hex(),
                exactStamps.toString().encodeUtf8().sha256().hex())
        }
        if (reuseJoined(identity, ::verifyJoined)) {
            onClipOffset(clipOffsetSec)
            return@withContext true
        }
        val manifest = dir / "hls.sha256.part"
        val previous = if (fs.exists(manifest)) fs.read(manifest) { readUtf8() } else null
        val checked = mutableMapOf<Int, String>()
        if (refreshed) {
            val savedParts = fs.list(dir).filter { cachedPart.matches(it.name) && !it.name.endsWith(".verified") }
            if (savedParts.isNotEmpty()) {
                if (!canVerify || previous != identity) unverifiedSource()
                for ((index, segment) in segments.withIndex()) {
                    if (isCancelled()) throw CancellationException("paused")
                    val file = dir / segName(index)
                    if (!fs.exists(file)) continue
                    val record = dir / (file.name + ".verified")
                    val scoped = headersFor(playlistUrl, segment.url, headers)
                    checked[index] = verifiedPart(client, segment, scoped, file, record, identity) ?: unverifiedSource()
                }
                if (checked.size != savedParts.size) unverifiedSource()
            }
        }
        if (previous != identity) {
            val old = fs.list(dir).filter { cachedPart.matches(it.name) }
            if (old.isNotEmpty()) {
                val isolated = dir / "hls-old-${kotlin.random.Random.nextLong()}"
                fs.createDirectory(isolated, mustCreate = true)
                old.forEach { fs.atomicMove(it, isolated / it.name) }
            }
            val tmpManifest = dir / "hls.sha256.tmp.part"
            fs.write(tmpManifest) { writeUtf8(identity) }
            fs.atomicMove(tmpManifest, manifest)
        }

        // Keys (usually one) first: tiny, and needed by ffmpeg.
        val keyFiles = mutableMapOf<String, String>()
        segments.mapNotNull { it.keyUrl }.distinct().forEachIndexed { idx, k ->
            val name = "key$idx.bin"
            val p = dir / name
            val key = fetchKey(client, k, headersFor(playlistUrl, k, headers), isCancelled)
            val tmp = dir / "$name.part"
            fs.write(tmp) { write(key) }
            fs.atomicMove(tmp, p)
            keyFiles[k] = name
        }

        val total = segments.size
        var done = 0
        var bytes = 0L
        var reusedBytes = 0L
        val start = kotlin.time.TimeSource.Monotonic.markNow()
        fun elapsedMs() = start.elapsedNow().inWholeMilliseconds
        val speedometer = Speedometer(windowDurationMs = 4000L)
        val lock = Mutex()
        val limit = parallel.coerceIn(1, 16)
        val owner = Any()
        var workers = minOf(4, limit)
        val stamps = if (onJoined != null) arrayOfNulls<String>(total) else null

        // 0 = waiting, 1 = downloading, 2 = done — one byte per segment, read by the ticker.
        val segState = ByteArray(total)
        var lastPiecesMs = -250L
        fun pieces(): List<com.michelle.raouf.fetch_jet.domain.model.DownloadChunk> =
            List(total) { i ->
                val st = segState[i].toInt()
                com.michelle.raouf.fetch_jet.domain.model.DownloadChunk(
                    chunkIndex = i,
                    startByte = i * UNIT,
                    endByte = i * UNIT + UNIT - 1,
                    downloadedBytes = if (st == 2) UNIT else 0L,
                    isCompleted = st == 2,
                    isActive = st == 1
                )
            }

        fun publishPieces(force: Boolean = false) {
            val cb = onPieces ?: return
            val now = elapsedMs()
            if (!force && now - lastPiecesMs < 250) return
            lastPiecesMs = now
            cb(pieces(), workers)
        }

        onProgress(if (total > 0) done.toFloat() / total else 0f, bytes, 0L, 0L)
        publishPieces(force = true)

        speedometer.recordSample(elapsedMs(), bytes)
        var notified = false
        var pending = segments.indices.filter { segState[it].toInt() != 2 }
        var attempt = 0
        while (pending.isNotEmpty()) {
            val failed = mutableListOf<Int>()
            var lastError: Exception? = null
            var next = 0
            val queued = pending.groupingBy { com.michelle.raouf.fetch_jet.feature.http_downloader.HostLimits.hostOf(segments[it].url) }
                .eachCount().toMutableMap()

            suspend fun downloadParts() {
                while (true) {
                    if (isCancelled()) throw CancellationException("paused")
                    val (i, remaining) = lock.withLock {
                        if (next == pending.size) return
                        val index = pending[next++]
                        val host = com.michelle.raouf.fetch_jet.feature.http_downloader.HostLimits.hostOf(segments[index].url)
                        val count = queued.getValue(host) - 1
                        queued[host] = count
                        index to count
                    }
                    val seg = segments[i]
                    val file = dir / segName(i)
                    val record = dir / (segName(i) + ".verified")
                    var validator: String? = null
                    val data = try {
                        HostTransfers.shared.transfer(seg.url, owner, limit, hls = true, pending = remaining) { capacity ->
                            if (isCancelled()) throw CancellationException("paused")
                            lock.withLock {
                                workers = capacity
                                segState[i] = 1
                                publishPieces()
                            }
                            val scoped = headersFor(playlistUrl, seg.url, headers)
                            if (canVerify) {
                                validator = checked[i] ?: verifiedPart(client, seg, scoped, file, record, identity)
                            }
                            if (validator != null) null
                            else fetchBytes(client, seg.url, scoped, seg.byteRange) { validator = it }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        lock.withLock {
                            segState[i] = 0
                            failed.add(i)
                            lastError = e
                            if (e is ServerBusyException && (e.retryAfterMs ?: 0L) > 60_000L) {
                                throw HlsSegmentFailure(i, total, e)
                            }
                            publishPieces()
                        }
                        continue
                    }
                    if (data != null) {
                        val tmp = dir / (segName(i) + ".part")
                        fs.write(tmp) { write(data) }
                        fs.delete(record, mustExist = false)
                        fs.atomicMove(tmp, file)
                        val tag = validator
                        if (canVerify && tag != null) {
                            val digest = localDigest(file)
                            fs.write(tmp) { writeUtf8("$identity ${file.name} $tag $digest") }
                            fs.atomicMove(tmp, record)
                        }
                    }
                    if (stamps != null && canVerify) stamps[i] = validator
                    val size = data?.size?.toLong() ?: checkNotNull(fs.metadata(file).size)
                    lock.withLock {
                        if (!notified && !seg.isInit && canVerify && (data == null || validator != null)) {
                            notified = true
                            onVerifiedPart?.invoke()
                        }
                        segState[i] = 2
                        done++
                        bytes += size
                        val now = elapsedMs()
                        publishPieces(force = canVerify && done == 1)
                        if (data == null) reusedBytes += size
                        val speed = speedometer.recordSample(now, bytes - reusedBytes)
                        val est = (bytes.toDouble() / done * total).toLong()
                        onProgress(done.toFloat() / total, bytes, est, speed)
                    }
                }
            }

            coroutineScope {
                List(minOf(limit, pending.size)) {
                    async { downloadParts() }
                }.awaitAll()
            }
            if (failed.isEmpty()) break
            publishPieces(force = true)
            onProgress(done.toFloat() / total, bytes, if (done > 0) bytes / done * total else 0L, 0L)
            if (++attempt >= 6) throw HlsSegmentFailure(failed.last(), total, checkNotNull(lastError))
            delay((1000L shl (attempt - 1)) + kotlin.random.Random.nextLong(250L))
            pending = failed
        }
        if (isCancelled()) return@withContext false
        publishPieces(force = true)

        // Here and not as each part arrives: parts kept from an earlier run are cleaned too.
        segments.forEachIndexed { i, s -> if (s.keyUrl == null) removeDisguise(dir / segName(i)) }

        if (stamps != null && stamps.all { it != null }) {
            onJoined?.invoke(stamps.joinToString("").encodeUtf8().sha256().hex())
        }
        // Local playlist: same tags, files instead of URLs, local key.
        val local = buildLocalPlaylist(headerLines, segments, keyFiles, segName)
        val localPlaylist = dir / "local.m3u8"
        fs.write(localPlaylist) { writeUtf8(local) }

        onPostProcess?.invoke("Joining ${total} parts into MP4…", -1f)
        onClipOffset(clipOffsetSec)
        val input = listOf(
            "-y", "-hide_banner", "-loglevel", "error",
            "-allowed_extensions", "ALL", "-protocol_whitelist", "file,crypto,data",
            "-i", localPlaylist.toString()
        )
        localWrite {
            storageAt(outputFile.toPath().parent)?.checkCapacity(bytes, bytes, "HLS join")
        }
        val joined = try {
            runLocalFfmpeg(
                input + listOf(
                    "-c",
                    "copy",
                    "-bsf:a",
                    "aac_adtstoasc",
                    "-movflags",
                    "+faststart",
                    outputFile
                )
            ) ||
                    // Without the bitstream filter (streams that are not AAC-in-TS).
                    runLocalFfmpeg(input + listOf("-c", "copy", outputFile))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.e("HLS: ffmpeg join failed: ${e.message}")
            false
        }
        // A pause kills ffmpeg too: keep the segments then, Resume joins them again.
        currentCoroutineContext().ensureActive()
        if (!joined && isCancelled()) return@withContext false
        if (!joined || (fs.metadataOrNull(outputFile.toPath())?.size ?: 0L) <= 0)
            throw Exception("ffmpeg could not join the parts")
        try {
            fs.list(dir)
                .filter { it.name.startsWith("seg") || it.name.startsWith("key") || it.name == "local.m3u8" || it.name == "hls.sha256.part" }
                .forEach { fs.delete(it) }
        } catch (_: Exception) {
        }
        true
    }

    private suspend fun removeDisguise(part: okio.Path) {
        val context = currentCoroutineContext()
        val fs = AppFileSystem
        val size = checkNotNull(fs.metadata(part).size)
        val head = fs.read(part) { readByteArray(minOf(size, DISGUISE_HEAD.toLong())) }
        val extra = disguiseLength(head)
        if (extra == 0) return
        val clean = part.parent!! / (part.name + ".part")
        fs.read(part) {
            val source = this
            source.skip(extra.toLong())
            fs.write(clean) {
                val buffer = ByteArray(64 * 1024)
                var left = size - extra
                while (left > 0) {
                    context.ensureActive()
                    val read = source.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                    check(read > 0)
                    write(buffer, 0, read)
                    left -= read
                }
            }
        }
        fs.atomicMove(clean, part)
    }

    private data class ResourceStamp(val stable: String, val exact: String)

    private fun responseStamp(response: io.ktor.client.statement.HttpResponse): ResourceStamp? {
        val etag = response.headers.getAll(HttpHeaders.ETag)?.singleOrNull() ?: return null
        if (response.status.value == 200 && response.headers[HttpHeaders.ContentRange] != null) return null
        if (etag.length <= 2 || etag.first() != '"' || etag.last() != '"' ||
            etag.substring(1, etag.lastIndex).any { it == '"' || it.code <= 32 || it.code == 127 }
        ) return null
        if (response.headers[HttpHeaders.ContentEncoding]?.lowercase()?.let { it != "identity" } == true) return null
        val size = (response.headers[HttpHeaders.ContentRange]?.substringAfterLast('/')
            ?: response.headers[HttpHeaders.ContentLength])?.toLongOrNull()?.takeIf { it > 0 } ?: return null
        val url = response.call.request.url.toString()
        fun proof(identityUrl: String) = "$identityUrl $etag $size".encodeUtf8().sha256().hex()
        return ResourceStamp(proof(stableIdentityUrl(url)), proof(url))
    }

    private suspend fun verifiedPart(
        client: HttpClient, segment: Segment, headers: Map<String, String>,
        file: okio.Path, record: okio.Path, identity: String
    ): String? {
        val fs = AppFileSystem
        val size = fs.metadataOrNull(file)?.takeIf { it.isRegularFile }?.size ?: return null
        if (size <= 0L || (fs.metadataOrNull(record)?.takeIf { it.isRegularFile }?.size ?: 0L) !in 1L..256L) return null
        val expected = segment.byteRange?.substringBefore('@')?.toLongOrNull()
        if (expected != null && expected != size) return null
        val saved = fs.read(record) { readUtf8() }
        val stamp = remoteStamp(client, segment, headers) ?: return null
        val digest = localDigest(file)
        val stableProof = "$identity ${file.name} ${stamp.stable} $digest"
        val exactProof = "$identity ${file.name} ${stamp.exact} $digest"
        if (saved != stableProof && saved != exactProof) return null
        if (saved != stableProof) {
            val temp = checkNotNull(record.parent) / "${record.name}.tmp"
            fs.write(temp) { writeUtf8(stableProof) }
            fs.atomicMove(temp, record)
        }
        return stamp.stable
    }

    private fun unverifiedSource(): Nothing = throw IllegalStateException(LocalizationManager.Strings.hlsSourceUnverified)

    private suspend fun remoteStamp(client: HttpClient, segment: Segment, headers: Map<String, String>): ResourceStamp? {
        val response = client.head(segment.url) {
            applyHeaders(headers)
            timeout { connectTimeoutMillis = 15_000L; socketTimeoutMillis = 15_000L }
        }
        if (response.status.value == 429 || response.status.value == 503) {
            throw ServerBusyException("HTTP ${response.status.value}", parseRetryAfterMs(response.headers[HttpHeaders.RetryAfter], nowMs()))
        }
        if (response.status.value != 200) return null
        return responseStamp(response)
    }

    private class HlsHttpFailure(val status: Int) : Exception("HTTP $status")

    private suspend fun fetchKey(
        client: HttpClient,
        url: String,
        headers: Map<String, String>,
        isCancelled: () -> Boolean,
    ): ByteArray {
        for (attempt in 0..2) {
            currentCoroutineContext().ensureActive()
            if (isCancelled()) throw CancellationException("paused")
            val key = try {
                fetchBytes(client, url, headers, null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val retryAfter = (e as? ServerBusyException)?.retryAfterMs ?: 0L
                if (attempt == 2 || retryAfter > 60_000L ||
                    e is HlsHttpFailure && e.status !in 500..599 ||
                    e is IllegalArgumentException || e is IllegalStateException
                ) throw e
                var wait = maxOf(500L shl attempt, retryAfter)
                while (wait > 0) {
                    if (isCancelled()) throw CancellationException("paused")
                    val slice = minOf(wait, 250L)
                    delay(slice)
                    wait -= slice
                }
                continue
            }
            check(key.size == 16) { "Invalid HLS key length" }
            return key
        }
        error("HLS key attempts exhausted")
    }


    private suspend fun fetchBytes(
        client: HttpClient,
        url: String,
        headers: Map<String, String>,
        byteRange: String?,
        onValidator: ((String?) -> Unit)? = null
    ): ByteArray {
        val r = client.get(url) {
            applyHeaders(headers)
            timeout {
                connectTimeoutMillis = 15_000L
                socketTimeoutMillis = 15_000L
            }
            // "#EXT-X-BYTERANGE:<length>@<offset>"
            byteRange?.let { br ->
                val len = br.substringBefore('@').toLongOrNull();
                val off = br.substringAfter('@', "0").toLongOrNull() ?: 0L
                if (len != null) header(HttpHeaders.Range, "bytes=$off-${off + len - 1}")
            }
        }
        if (r.status.value == 503 || r.status.value == 429) {
            throw ServerBusyException("HTTP ${r.status.value}", parseRetryAfterMs(r.headers[HttpHeaders.RetryAfter], nowMs()))
        }
        if (!r.status.isSuccess()) throw HlsHttpFailure(r.status.value)
        val contentRange = r.headers[HttpHeaders.ContentRange]
        if (byteRange != null) checkRange(byteRange, r.status.value, contentRange, r.headers[HttpHeaders.ContentLength]?.toLongOrNull())
        else check(r.status.value != 206) { "Unexpected partial HLS response" }
        val data = r.bodyAsBytes()
        if (byteRange != null) checkRange(byteRange, r.status.value, contentRange, data.size.toLong())
        if (data.isEmpty()) throw Exception("Empty HLS response")
        if (r.headers[HttpHeaders.ContentLength]?.toLongOrNull() == data.size.toLong()) {
            onValidator?.invoke(responseStamp(r)?.stable)
        }
        return data
    }

    private fun nowMs(): Long = com.michelle.raouf.fetch_jet.feature.queue_manager.nowEpochMs()

    /** Size of one virtual segment slot in the pieces map (segments have unknown byte sizes). */
    private const val UNIT = 1000L

    private val VOLATILE_QUERY_PARAMS = setOf(
        "signature", "sig", "policy", "key-pair-id", "expires", "exp", "token", "auth",
        "hdnts", "hdnea", "st", "e", "h",
        "x-amz-signature", "x-amz-credential", "x-amz-date", "x-amz-security-token", "x-amz-expires",
        "x-goog-signature", "x-goog-credential", "x-goog-date", "x-goog-expires"
    )

    internal fun stableIdentityUrl(url: String): String {
        val base = url.substringBefore('#')
        val qIdx = base.indexOf('?')
        if (qIdx < 0) return base
        val prefix = base.substring(0, qIdx)
        val kept = base.substring(qIdx + 1).split('&').filter { part ->
            val key = part.substringBefore('=').lowercase()
            key !in VOLATILE_QUERY_PARAMS
        }
        return if (kept.isEmpty()) prefix else "$prefix?${kept.joinToString("&")}"
    }

    private val cachedPart = Regex("""(?:seg[0-9]+[.]ts(?:[.]verified)?|key[0-9]+[.]bin)""")
    private const val VIDEO_SHARE = 0.9f
}

/** Runs the platform's ffmpeg on local files only (no network). true = exit code 0. */
expect suspend fun runLocalFfmpeg(args: List<String>, timeoutMs: Long = 30L * 60 * 1000): Boolean

internal class HlsSegmentFailure(index: Int, total: Int, cause: Exception) :
    Exception("Segment ${index + 1}/$total failed: ${cause.message}", cause)
