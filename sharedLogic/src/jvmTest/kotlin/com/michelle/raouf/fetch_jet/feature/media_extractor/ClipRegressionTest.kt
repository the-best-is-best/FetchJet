package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.michelle.raouf.fetch_jet.core.security.Secrets
import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.michelle.raouf.fetch_jet.domain.model.RetainedSectionState
import com.michelle.raouf.fetch_jet.feature.media_extractor.MediaStreamDownloader.SectionAction
import com.michelle.raouf.fetch_jet.feature.queue_manager.TaskCache
import com.michelle.raouf.fetch_jet.feature.queue_manager.toTask
import com.michelle.raouf.fetch_jet.feature.video_cut.VideoCut
import com.michelle.raouf.fetch_jet.feature.video_cut.VideoCut.SectionBounds
import com.sun.net.httpserver.HttpServer
import com.tbib.kmp_localization.LocalizationManager
import java.io.File
import okio.Path.Companion.toPath
import java.net.InetSocketAddress
import java.net.URLClassLoader
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class ClipRegressionTest {
    private val dir = java.nio.file.Files.createTempDirectory("fj-proof-").toFile()

    @kotlin.test.BeforeTest
    fun prepare() {
        LocalizationManager.registerProviders(com.michelle.raouf.fetch_jet.core.i18n.data_provider.EnglishProvider)
    }

    @kotlin.test.AfterTest
    fun cleanup() { dir.deleteRecursively() }

    private fun ff(vararg args: String): String {
        val binary = checkNotNull(getExistingFfmpegBinary())
        val proc = ProcessBuilder(listOf(binary.absolutePath, "-nostdin", "-hide_banner", "-y") + args)
            .directory(dir).redirectErrorStream(true).start()
        val text = proc.inputStream.bufferedReader().readText()
        check(proc.waitFor() == 0) { text.takeLast(800) }
        return text
    }

    private fun server(pool: java.util.concurrent.Executor? = null, handler: (com.sun.net.httpserver.HttpExchange) -> Unit) =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = pool
            createContext("/") { e -> e.use { handler(it) } }
            start()
        }

    private val HttpServer.origin get() = "http://127.0.0.1:" + address.port

    private fun com.sun.net.httpserver.HttpExchange.respond(data: ByteArray, tag: String) {
        responseHeaders.set("ETag", "\"$tag\"")
        responseHeaders.set("Content-Type", if (requestURI.path.endsWith(".ts")) "video/mp2t" else "application/vnd.apple.mpegurl")
        if (requestMethod == "HEAD") {
            responseHeaders.set("Content-Length", data.size.toString())
            sendResponseHeaders(200, -1)
        } else {
            sendResponseHeaders(200, data.size.toLong())
            responseBody.use { it.write(data) }
        }
    }

    private fun rendition(account: String, color: String, channels: String) {
        File(dir, account).mkdir()
        ff("-v", "error", "-f", "lavfi", "-i", "color=$color:size=96x64:rate=25:duration=6",
            "-an", "-c:v", "libx264", "-g", "50", "-bf", "0", "-hls_time", "2", "-hls_list_size", "0",
            "$account/video.m3u8")
        ff("-v", "error", "-f", "lavfi", "-i", "anullsrc=r=48000:cl=$channels", "-t", "6",
            "-c:a", "aac", "-hls_time", "2", "-hls_list_size", "0", "$account/audio.m3u8")
    }

    private fun frame(file: File) = ff("-v", "error", "-i", file.path, "-map", "0:v:0",
        "-frames:v", "1", "-f", "framemd5", "-").lineSequence().first { it.startsWith("0,") }.substringAfterLast(',').trim()

    @Test
    fun changedAccountMustNotCombineOldVideoWithNewAudio() = runBlocking {
        rendition("A", "red", "mono")
        rendition("B", "blue", "stereo")
        val log = ConcurrentLinkedQueue<String>()
        val host = server { ex ->
            val account = when (ex.requestHeaders.getFirst("Authorization")) {
                "Bearer synthetic-A" -> "A"
                "Bearer synthetic-B" -> "B"
                else -> { ex.sendResponseHeaders(403, -1); return@server }
            }
            val name = ex.requestURI.path.substringAfterLast('/')
            log.add("$account " + ex.requestMethod + " " + name)
            ex.respond(File(dir, "$account/$name").readBytes(), "$account-$name")
        }
        try {
            val output = File(dir, "resumed.mp4")
            suspend fun download(account: String, pause: Boolean): Boolean {
                var stopped = false
                return HlsDownloader.download(
                    MediaStreamDownloader().client, host.origin + "/video.m3u8?signature=$account",
                    mapOf("Authorization" to "Bearer synthetic-$account"), File(dir, "stage").path, output.path,
                    parallel = 1, clipStartSec = 2.0, clipEndSec = 4.0,
                    audioUrl = host.origin + "/audio.m3u8?signature=$account",
                    onStep = { if (pause && it.contains("2/2")) stopped = true },
                    isCancelled = { stopped }
                )
            }
            val completed = try { download("A", true) } catch (_: kotlinx.coroutines.CancellationException) { false }
            assertFalse(completed)
            assertTrue("A GET video1.ts" in log)
            assertTrue(download("B", false))
            val red = frame(File(dir, "A/video1.ts"))
            val blue = frame(File(dir, "B/video1.ts"))
            val actual = frame(output)
            assertTrue(red != blue)
            val info = ff("-i", output.path, "-t", "0.1", "-f", "null", "-")
            assertTrue(info.lineSequence().any { it.contains("Audio:") && it.contains("stereo") })
            assertTrue(log.any { it.startsWith("B GET audio") && it.endsWith(".ts") })
            assertEquals(blue, actual, "B stereo audio; video matches A=" + (actual == red) + "; requests=$log")
        } finally {
            host.stop(0)
        }
    }

    @Test
    fun changedLinkWithDifferentContentStopsTaskAndKeepsJoinedVideo() = runBlocking {
        rendition("A", "red", "mono")
        rendition("B", "blue", "stereo")
        val requests = ConcurrentLinkedQueue<String>()
        val host = server { ex ->
            val account = if (ex.requestHeaders.getFirst("Authorization") == "Bearer synthetic-A") "A" else "B"
            val name = ex.requestURI.path.substringAfterLast('/')
            requests.add("$account " + ex.requestMethod + " " + name)
            ex.respond(File(dir, "$account/$name").readBytes(), "$account-$name")
        }
        val engine = MediaStreamDownloader()
        val task = DownloadTask(
            id = dir.name, url = host.origin + "/video.m3u8?signature=B", fileName = "result.mp4",
            destinationPath = dir.path, engineType = EngineType.MEDIA_STREAM, status = DownloadStatus.PAUSED,
            clipStart = "2", clipEnd = "4", formatId = HlsDownloader.FORMAT_ID, maxConnections = 1,
            pairedAudioUrl = host.origin + "/audio.m3u8?signature=B",
            requestHeaders = mapOf("Authorization" to "Bearer synthetic-B")
        )
        val cache = File(engine.pathResolver.getDownloadTempDirectory(task.id, dir.path), "task_" + task.id)
        check(cache.mkdir())
        try {
            var stopped = false
            try {
                HlsDownloader.download(
                    engine.client, host.origin + "/video.m3u8?signature=A",
                    mapOf("Authorization" to "Bearer synthetic-A"), cache.path, File(cache, task.fileName).path,
                    parallel = 1, clipStartSec = 2.0, clipEndSec = 4.0,
                    audioUrl = host.origin + "/audio.m3u8?signature=A",
                    onStep = { if (it.contains("2/2")) stopped = true },
                    isCancelled = { stopped }
                )
            } catch (_: kotlinx.coroutines.CancellationException) {
                assertTrue(stopped)
            }
            val joined = File(cache, "hls-parts/video.mp4")
            val original = joined.readBytes()
            engine.enqueueTask(task)
            engine.resume(task.id).getOrThrow()
            withTimeout(15000) { engine.activeJobs.value.getValue(task.id).join() }
            val result = engine.tasksState.value.getValue(task.id)
            assertEquals(DownloadStatus.ERROR, result.status, "requests=$requests")
            assertTrue(result.errorMessage.orEmpty().contains("original account"), result.errorMessage)
            assertTrue(original.contentEquals(joined.readBytes()))
            assertFalse(requests.any { it.startsWith("B GET ") && it.endsWith(".ts") })
            assertFalse(File(dir, task.fileName).exists())
            requests.clear()
            val restored = result.copy(
                url = host.origin + "/video.m3u8?signature=A",
                pairedAudioUrl = host.origin + "/audio.m3u8?signature=A",
                requestHeaders = mapOf("Authorization" to "Bearer synthetic-A")
            )
            val retry = MediaStreamDownloader()
            retry.enqueueTask(restored)
            retry.resume(task.id).getOrThrow()
            withTimeout(15000) { retry.activeJobs.value.getValue(task.id).join() }
            val complete = retry.tasksState.value.getValue(task.id)
            assertEquals(DownloadStatus.COMPLETED, complete.status, complete.errorMessage)
            assertTrue("A HEAD video1.ts" in requests)
            assertFalse("A GET video1.ts" in requests)
            assertEquals(frame(File(dir, "A/video1.ts")), frame(File(dir, complete.fileName)))
        } finally {
            host.stop(0)
            cache.deleteRecursively()
        }
    }

    @Test
    fun redirectToDifferentOriginMustDropCredentials() = runBlocking {
        val seen = ConcurrentLinkedQueue<String>()
        val other = server { ex ->
            seen.add(ex.requestHeaders.keys.filter { it.lowercase() in setOf("authorization", "cookie", "x-api-key") }.sorted().joinToString())
            ex.respond("#EXTM3U\n#EXTINF:2.0,\npart.ts\n#EXT-X-ENDLIST\n".toByteArray(), "playlist")
        }
        val origin = server { ex ->
            ex.responseHeaders.add("Location", other.origin + "/redirected.m3u8")
            ex.sendResponseHeaders(302, -1)
        }
        try {
            HlsDownloader.listVariants(MediaStreamDownloader().client, origin.origin + "/start.m3u8",
                mapOf("Authorization" to "Bearer synthetic", "Cookie" to "session=synthetic", "X-Api-Key" to "synthetic"))
            assertEquals(listOf(""), seen.toList())
        } finally {
            other.stop(0)
            origin.stop(0)
        }
    }

    @Test
    fun foreignSegmentMustNotReceivePlaylistCredentials() = runBlocking {
        rendition("A", "green", "mono")
        val sent = ConcurrentLinkedQueue<String>()
        val received = ConcurrentLinkedQueue<String>()
        val segment = File(dir, "A/video1.ts").readBytes()
        fun credentials(ex: com.sun.net.httpserver.HttpExchange) = listOf("Authorization", "Cookie").filter {
            ex.requestHeaders.getFirst(it)?.contains("synthetic") == true
        }
        val other = server { ex ->
            received.add(ex.requestMethod + ":" + credentials(ex).joinToString())
            ex.respond(segment, "other")
        }
        val playlist = server { ex ->
            sent.addAll(credentials(ex))
            val list = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXTINF:2.0,\n" + other.origin + "/one.ts\n#EXT-X-ENDLIST\n"
            ex.respond(list.toByteArray(), "manifest")
        }
        try {
            assertTrue(playlist.origin != other.origin)
            assertTrue(HlsDownloader.download(
                MediaStreamDownloader().client, playlist.origin + "/test.m3u8",
                mapOf("Authorization" to "Bearer synthetic", "Cookie" to "session=synthetic"),
                File(dir, "stage").path, File(dir, "out.mp4").path, clipStartSec = 0.0, clipEndSec = 2.0
            ))
            assertTrue(sent.containsAll(listOf("Authorization", "Cookie")))
            assertEquals(listOf("GET:"), received.toList(), "credential names seen on second origin")
        } finally {
            playlist.stop(0)
            other.stop(0)
        }
    }

    private suspend fun measureClip(count: Int, ext: String, redistribute: Boolean = true): SectionBounds {
        val path = File(dir, "clip.$ext")
        val edit = when (count) {
            599 -> "select=not(eq(n\\,300)),"
            600 -> ""
            601 -> "loop=loop=1:size=1:start=300,"
            else -> error("unexpected test count")
        }
        val time = if (redistribute) "setpts=floor(N*10000/$count)" else "null"
        val codec = if (ext == "mkv") "libx264" else "libvpx-vp9"
        ff("-v", "error", "-f", "lavfi", "-i", "testsrc2=size=64x48:rate=60:duration=10",
            "-vf", edit + "settb=1/1000," + time, "-fps_mode", "passthrough", "-enc_time_base:v", "1/1000",
            "-c:v", codec, "-bf", "0", "-an", path.path)
        val decoded = ff("-v", "error", "-xerror", "-copyts", "-i", path.path, "-fps_mode", "passthrough",
            "-enc_time_base:v", "demux", "-f", "framemd5", "-")
        assertTrue("#tb 0: 1/1000" in decoded)
        assertEquals(count, decoded.lineSequence().count { it.startsWith("0,") }, "fixture frame count")
        return VideoCut.sectionBounds(path.path, 0, 10000)
    }

    @Test
    fun validSixtyFpsControl() = runBlocking {
        for (ext in listOf("mkv", "webm")) assertEquals(SectionBounds.MATCH, measureClip(600, ext), ext)
    }

    @Test
    fun missingFrameWithUnchangedPtsMustFail() = runBlocking {
        assertEquals(SectionBounds.INVALID, measureClip(599, "mkv", redistribute = false))
    }

    @Test
    fun missingFrameCannotBeCertifiedByDurationAlone() = runBlocking {
        val result = measureClip(599, "mkv")
        assertFalse(result == SectionBounds.MATCH, "599 frames accepted as exact")
    }

    @Test
    fun extraFrameCannotBeCertifiedByDurationAlone() = runBlocking {
        val result = measureClip(601, "webm")
        assertFalse(result == SectionBounds.MATCH, "601 frames accepted as exact")
    }

    private fun syntheticSection(file: File, type: String, seconds: Int = 2) {
        ff("-v", "error", "-f", "lavfi", "-i", "testsrc2=size=64x48:rate=30:duration=$seconds",
            "-f", "lavfi", "-i", "anullsrc=r=48000:cl=stereo", "-shortest", "-c:v", "libvpx-vp9",
            "-deadline", "realtime", "-cpu-used", "8", "-g", "30", "-c:a", "libopus", "-f", type, file.path)
    }

    private fun assertContainer(file: File, type: String) {
        val header = file.inputStream().use { it.readNBytes(64) }
        if (type == "webm") {
            assertEquals("1a45dfa3", header.take(4).joinToString("") { "%02x".format(it) })
            assertTrue(header.decodeToString().contains("webm"))
        } else assertEquals("ftyp", header.decodeToString(4, 8))
    }

    private fun packetHashes(file: File) = ff("-v", "error", "-i", file.path, "-map", "0:v",
        "-map", "0:a", "-c", "copy", "-f", "streamhash", "-")
        // FFmpeg 9.1 adds container-specific time bases to the report. A lossless
        // remux can change those units without changing a single encoded packet.
        // Preserve stream sizes, content hashes, codec and extradata checks.
        .lineSequence().filterNot { it.startsWith("#tb ") }.joinToString("\n").trim()

    @Test
    fun containerLegacyDoubleSuffixRestoresFromClearedState() = retainedContainer("clip.webm", "clip.webm.mp4", "mp4", 63)

    @Test
    fun containerWebmKeepsOriginalBytes() = retainedContainer("clip.webm", "clip.webm", "webm")

    @Test
    fun containerMp4KeepsOriginalBytes() = retainedContainer("clip.mp4", "clip.mp4", "mp4")

    @Test
    fun containerMislabeledMp4MustNotPublishAsWebm() = retainedContainer("clip.webm", "clip.webm", "mp4")

    private fun retainedContainer(name: String, actual: String, type: String, seconds: Int = 2) = runBlocking {
        val engine = MediaStreamDownloader()
        val task = DownloadTask(
            id = dir.name, url = "http://127.0.0.1/clip", fileName = name, formatId = "244",
            destinationPath = dir.path, engineType = EngineType.MEDIA_STREAM, status = DownloadStatus.ERROR,
            clipStart = "122", clipEnd = (122 + seconds).toString(),
            errorMessage = if (actual != name) "no such file: $name" else LocalizationManager.Strings.clipOriginalUnavailable
        )
        val cache = File(engine.pathResolver.getDownloadTempDirectory(task.id, dir.path), "task_" + task.id)
        check(cache.mkdir())
        try {
            val staged = File(cache, actual)
            syntheticSection(staged, type, seconds)
            assertContainer(staged, type)
            val before = staged.readBytes()
            val hashes = packetHashes(staged)
            val failed = task.copy(downloadedBytes = staged.length())
            engine.enqueueTask(failed)
            assertEquals(SectionAction.CHECK, engine.sectionRecovery(failed)?.action, "retained=$actual")
            assertTrue(engine.recoverSection(task.id, SectionAction.CHECK), engine.tasksState.value[task.id]?.errorMessage)
            val checked = engine.tasksState.value.getValue(task.id)
            assertTrue(checked.retainedSectionIdentity.isNotEmpty())
            assertTrue(staged.readBytes().contentEquals(before))
            assertFalse(File(dir, name).exists())
            val restored = TaskCache.decode(TaskCache.encode(listOf(checked))).single().toTask(dir.path)
            assertEquals(checked.url, restored.url)
            val retry = MediaStreamDownloader()
            retry.enqueueTask(restored)
            assertTrue(retry.start(restored).isFailure)
            assertTrue(retry.recoverSection(task.id, SectionAction.CHECK), retry.tasksState.value[task.id]?.errorMessage)
            assertTrue(retry.recoverSection(task.id, SectionAction.KEEP), retry.tasksState.value[task.id]?.errorMessage)
            val result = File(dir, name)
            assertEquals(name, retry.tasksState.value.getValue(task.id).fileName)
            assertContainer(result, result.extension)
            if (type == result.extension) assertTrue(before.contentEquals(result.readBytes()))
            assertEquals(hashes, packetHashes(result))
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test
    fun containerCheckDoubleSuffixWithOriginalError() = runBlocking {
        val engine = MediaStreamDownloader()
        val task = DownloadTask(id = dir.name, url = "http://127.0.0.1/v", fileName = "clip.webm",
            destinationPath = dir.path, engineType = EngineType.MEDIA_STREAM, status = DownloadStatus.ERROR,
            clipStart = "0", clipEnd = "2", errorMessage = LocalizationManager.Strings.clipOriginalUnavailable)
        val cache = File(engine.pathResolver.getDownloadTempDirectory(task.id, dir.path), "task_" + task.id)
        check(cache.mkdir())
        try {
            val staged = File(cache, "clip.webm.mp4")
            syntheticSection(staged, "mp4")
            engine.enqueueTask(task.copy(downloadedBytes = staged.length()))
            assertTrue(engine.recoverSection(task.id, SectionAction.CHECK), engine.tasksState.value[task.id]?.errorMessage)
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test
    fun containerMissingPathRetainsIdentityAndBlocksDestructiveRetry() = runBlocking {
        val engine = MediaStreamDownloader()
        val task = DownloadTask(id = dir.name, url = "http://127.0.0.1/v", fileName = "clip.webm",
            destinationPath = dir.path, engineType = EngineType.MEDIA_STREAM, status = DownloadStatus.ERROR,
            clipStart = "0", clipEnd = "2", retainedSection = RetainedSectionState.BOUNDED, retainedSectionIdentity = "a".repeat(64))
        val cache = File(engine.pathResolver.getDownloadTempDirectory(task.id, dir.path), "task_" + task.id)
        check(cache.mkdir())
        try {
            val other = File(cache, "clip.unrelated.webm")
            syntheticSection(other, "webm")
            val bytes = other.readBytes()
            engine.enqueueTask(task)
            assertFalse(engine.recoverSection(task.id, SectionAction.CHECK))
            val pending = engine.tasksState.value.getValue(task.id)
            assertEquals(task.retainedSection, pending.retainedSection)
            assertEquals(task.retainedSectionIdentity, pending.retainedSectionIdentity)
            assertEquals(SectionAction.CHECK, engine.sectionRecovery(pending)?.action)
            assertTrue(engine.start(pending).isFailure)
            assertTrue(bytes.contentEquals(other.readBytes()))
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test
    fun containerIncompatibleCodecCannotRewriteOrDiscardSavedData() = runBlocking {
        val engine = MediaStreamDownloader()
        val task = DownloadTask(id = dir.name, url = "http://127.0.0.1/v", fileName = "clip.webm",
            destinationPath = dir.path, engineType = EngineType.MEDIA_STREAM, status = DownloadStatus.ERROR,
            clipStart = "0", clipEnd = "2", selectedClipFormat = "webm", retainedSection = RetainedSectionState.UNVERIFIED)
        val cache = File(engine.pathResolver.getDownloadTempDirectory(task.id, dir.path), "task_" + task.id)
        check(cache.mkdir())
        try {
            val staged = File(cache, "clip.webm.mp4")
            ff("-v", "error", "-f", "lavfi", "-i", "testsrc2=size=64x48:rate=25:duration=2",
                "-an", "-c:v", "libx264", "-bf", "0", staged.path)
            val original = staged.readBytes()
            engine.enqueueTask(task)
            assertFalse(engine.recoverSection(task.id, SectionAction.CHECK))
            val failed = engine.tasksState.value.getValue(task.id)
            assertEquals(LocalizationManager.Strings.clipContainerMismatch, failed.errorMessage)
            assertFalse(engine.recoverSection(task.id, SectionAction.KEEP))
            assertTrue(engine.start(failed.copy(status = DownloadStatus.QUEUED)).isFailure)
            assertTrue(original.contentEquals(staged.readBytes()))
        } finally {
            engine.activeJobs.value[task.id]?.cancelAndJoin()
            cache.deleteRecursively()
        }
    }

    @Test
    fun containerInvalidExtensionIsNotPublished() = runBlocking {
        val engine = MediaStreamDownloader()
        val task = DownloadTask(id = dir.name, url = "http://127.0.0.1/v", fileName = "clip.exe",
            destinationPath = dir.path, engineType = EngineType.MEDIA_STREAM, status = DownloadStatus.ERROR,
            clipStart = "0", clipEnd = "2", retainedSection = RetainedSectionState.UNVERIFIED)
        val cache = File(engine.pathResolver.getDownloadTempDirectory(task.id, dir.path), "task_" + task.id)
        check(cache.mkdir())
        try {
            val staged = File(cache, task.fileName)
            syntheticSection(staged, "mp4")
            val original = staged.readBytes()
            engine.enqueueTask(task)
            assertFalse(engine.recoverSection(task.id, SectionAction.CHECK))
            assertFalse(engine.recoverSection(task.id, SectionAction.KEEP))
            assertFalse(File(dir, task.fileName).exists())
            assertTrue(staged.readBytes().contentEquals(original))
        } finally {
            cache.deleteRecursively()
        }
    }

    private fun webmFromStart(file: File) {
        val audio = File(dir, "silent.webm")
        ff("-v", "error", "-f", "lavfi", "-i", "anullsrc=r=48000:cl=stereo:d=11", "-c:a", "libopus", audio.path)
        ff("-v", "error", "-copyts", "-f", "lavfi", "-i", "color=c=blue:size=426x240:rate=30000/1001:duration=10",
            "-itsoffset", "0.007", "-i", audio.path, "-map", "0:v", "-map", "1:a", "-t", "10",
            "-c:v", "libvpx-vp9", "-deadline", "realtime", "-cpu-used", "8", "-g", "300", "-force_key_frames", "3.003",
            "-c:a", "copy", file.path)
    }

    @Test
    fun webmZeroStartConsentAfterRounding() = runBlocking {
        val file = File(dir, "zero.webm")
        webmFromStart(file)
        var measured: VideoCut.SectionTiming? = null
        assertEquals(SectionBounds.BOUNDED, VideoCut.sectionBounds(file.path, 0, 10000) { measured = it })
        val report = checkNotNull(measured)
        assertEquals(300L, report.frames)
        assertEquals(0L, report.firstMs)
        assertEquals(10010L, report.videoMs)
        assertEquals(7L, report.audioStartMs)
        assertEquals(7L, report.naturalDifferenceMs)
        var shifted: VideoCut.SectionTiming? = null
        assertEquals(SectionBounds.BOUNDED, VideoCut.sectionBounds(file.path, 1000, 10000) { shifted = it })
        assertEquals(0L, checkNotNull(shifted).naturalDifferenceMs)
        assertEquals(null, report.trimFrames)
    }

    @Test
    fun webmZeroStartOpusRequiresContinuousSamples() {
        fun track(second: Int = 21, third: Int = 41, codec: String = "opus") = VideoCut.ClipTimeline(1, 48000).apply {
            readAudioHeader("#tb 1: 1/1000\n#codec_id 1: $codec\n1,0,0,20,3\n1,$second,$second,20,3\n1,$third,$third,20,3", 1, 0)
        }
        assertFalse(track(second = 22).advance(336, 648))
        assertFalse(track(third = 42).advance(336, 648))
        assertFalse(track(codec = "aac").advance(336, 648))
        assertFalse(track().advance(335, 648))
        assertFalse(track().advance(337, 648))
        assertFalse(track().advance(336, 647))
        val audio = track()
        assertTrue(audio.advance(336, 648))
        assertFalse(audio.advance(983, 960))
        assertFalse(audio.advance(985, 960))
        assertTrue(audio.advance(984, 960))
        assertFalse(audio.advance(2904, 960))
        repeat(497) { assertTrue(audio.advance(1944 + it * 960L, 960)) }
        assertFalse(audio.audioMatches(10000, true))
        assertTrue(audio.advance(479064, 960))
        assertFalse(audio.audioMatches(10000))
        assertTrue(audio.audioMatches(10000, true))
        assertTrue(audio.advance(480024, 960))
        assertFalse(audio.audioMatches(10000, true))
    }

    @Test
    fun automaticTimingRequiresCodecAndContinuousPacketEvidence() {
        fun track(delay: Int, codec: String = "opus") = VideoCut.ClipTimeline(1, 48000).apply {
            readAudioHeader("#tb 1: 1/1000\n#codec_id 1: $codec\n1,0,$delay,20,3\n1,21,21,20,3\n1,41,41,20,3", 1, 0)
        }
        val delayed = track(1)
        assertTrue(delayed.advance(384, 648))
        repeat(49) { assertTrue(delayed.advance(1032L + it * 960L, 960)) }
        assertTrue(delayed.audioMatches(1000, true))
        assertEquals(0L, delayed.naturalAudioDifferenceMs(1000))
        val irregular = track(0)
        assertTrue(irregular.advance(336, 648))
        assertTrue(irregular.advance(984, 959))
        assertTrue(irregular.advance(1943, 961))
        repeat(47) { assertTrue(irregular.advance(2904L + it * 960L, 960)) }
        assertTrue(irregular.audioMatches(1000, true))
        assertEquals(0L, irregular.naturalAudioDifferenceMs(1000))
        val unproven = track(0, "unknown")
        repeat(50) { assertTrue(unproven.advance(it * 960L, 960)) }
        assertEquals(0L, unproven.naturalAudioDifferenceMs(990))
        val aac = VideoCut.ClipTimeline(1, 44100).apply {
            readAudioHeader("#tb 1: 1/44100\n#codec_id 1: aac\n1,0,0,1024,3\n1,1024,1024,1024,3", 1, 0)
        }
        repeat(44) { assertTrue(aac.advance(it * 1024L, 1024)) }
        assertEquals(22L, aac.naturalAudioDifferenceMs(1000))
        assertEquals(0L, aac.naturalAudioDifferenceMs(990))
        assertEquals(0L, aac.naturalAudioDifferenceMs(1030))
    }

    @Test
    fun automaticTimingAllowsExactNonzeroIsoFramePhase() {
        // Numeric fixture measured from the actual 05:00–06:00 29.97 fps MP4.
        // No source audio or video is copied into the regression fixture.
        val video = VideoCut.ClipTimeline(1, 30000)
        repeat(1797) { assertTrue(video.advance(it * 1001L, 1001L)) }
        assertTrue(video.advance(1797L * 1001L, 2013L))
        assertEquals(60027L, video.durationMs)
        val bounds = video.videoBounds(300000, 60000, 992, true)
        assertEquals(SectionBounds.MATCH, bounds)
        assertEquals(SectionBounds.INVALID, video.videoBounds(300000, 60000, 1001, true))
        val audio = VideoCut.ClipTimeline(1, 44100).apply {
            readAudioHeader("#tb 1: 1/44100\n#codec_id 1: aac\n1,-944,-944,1024,3\n1,80,80,1024,3\n1,1104,1104,1024,3", 1, 300000)
        }
        assertTrue(audio.advance(0, 80))
        repeat(2584) { assertTrue(audio.advance(80L + it * 1024L, 1024L)) }
        assertEquals(60002L, audio.durationMs)
        assertEquals(2L, audio.naturalAudioDifferenceMs(60000))
        assertEquals(2L, VideoCut.naturalSectionDifferenceMs(bounds, 60000, 992, true, audio))
        assertEquals(0L, VideoCut.naturalSectionDifferenceMs(SectionBounds.BOUNDED, 60000, 992, true, audio))
        assertEquals(0L, VideoCut.naturalSectionDifferenceMs(bounds, 60000, 992, false, audio))
    }

    @Test
    fun webmZeroStartRetainedCheckNeverPublishesUntilKeep() = runBlocking {
        val engine = MediaStreamDownloader()
        val task = DownloadTask(id = dir.name, url = "http://127.0.0.1/clip", fileName = "zero.webm", formatId = "242",
            destinationPath = dir.path, engineType = EngineType.MEDIA_STREAM, status = DownloadStatus.DOWNLOADING,
            clipStart = "", clipEnd = "00:00:10", selectedClipFormat = "webm", retainedSection = RetainedSectionState.UNVERIFIED)
        val cache = File(engine.pathResolver.getDownloadTempDirectory(task.id, dir.path), "task_" + task.id)
        check(cache.mkdir())
        try {
            val staged = File(cache, task.fileName)
            val result = File(dir, task.fileName)
            webmFromStart(staged)
            val before = staged.readBytes()
            val input = task.copy(downloadedBytes = staged.length())
            engine.enqueueTask(input)
            kotlin.test.assertFailsWith<Exception> {
                engine.cutClipExactly(task.id, input, staged.path.toPath(), 0L, true)
            }
            val offered = engine.tasksState.value.getValue(task.id)
            assertEquals(RetainedSectionState.BOUNDED, offered.retainedSection)
            assertEquals(DownloadStatus.PAUSED, offered.status)
            assertTrue(offered.retainedSectionIdentity.isNotEmpty())
            assertEquals(SectionAction.KEEP, engine.sectionRecovery(offered)?.action)
            assertFalse(result.exists())
            val failed = offered.copy(retainedSection = RetainedSectionState.UNVERIFIED, status = DownloadStatus.ERROR,
                errorMessage = LocalizationManager.Strings.clipOriginalUnavailable)
            val restored = TaskCache.decode(TaskCache.encode(listOf(failed))).single().toTask(dir.path)
            val retry = MediaStreamDownloader()
            retry.enqueueTask(restored)
            assertFalse(retry.recoverSection(task.id, SectionAction.KEEP))
            assertTrue(retry.recoverSection(task.id, SectionAction.CHECK))
            val checked = retry.tasksState.value.getValue(task.id)
            val offer = checkNotNull(retry.sectionRecovery(checked))
            assertEquals(SectionAction.KEEP, offer.action)
            assertFalse(offer.verified)
            assertTrue("A Δ +7 ms" in offer.message)
            assertTrue(before.contentEquals(staged.readBytes()))
            assertFalse(result.exists())
            assertTrue(retry.recoverSection(task.id, SectionAction.KEEP))
            assertTrue(before.contentEquals(result.readBytes()))
            assertEquals(DownloadStatus.COMPLETED, retry.tasksState.value.getValue(task.id).status)
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test
    fun containerDelayedWebmOpusNeedsEvidenceAndConsent() {
        fun track(packet: Int = 1) = VideoCut.ClipTimeline(1, 48000).apply {
            readAudioHeader("#tb 1: 1/1000\n#codec_id 1: opus\n1,1,$packet,20,3\n1,21,21,20,3", 1, 1000)
        }
        assertFalse(track(2).advance(384, 648))
        assertFalse(track().advance(960, 648))
        val audio = track()
        assertTrue(audio.advance(384, 648))
        assertFalse(audio.advance(1033, 960))
        repeat(149) { assertTrue(audio.advance(1032 + it * 960L, 960)) }
        assertFalse(audio.audioMatches(3000))
        assertTrue(audio.audioMatches(3000, true))
    }

    @Test
    fun containerPlatformToolKeepsSelectedWebm244() = localDash(false)

    @Test
    fun containerThroughDownloaderPreservesSelectedWebm244() = localDash(true)

    @Test
    fun automaticPublicationRechecksIdentityAndCancellation() = runBlocking {
        val engine = MediaStreamDownloader()
        val fresh = DownloadTask(id = dir.name, fileName = "clip.webm", url = "http://127.0.0.1/source",
            engineType = EngineType.MEDIA_STREAM, formatId = "242", selectedClipFormat = "webm",
            clipStart = "", clipEnd = "00:00:10", status = DownloadStatus.DOWNLOADING, destinationPath = dir.path)
        val cache = File(engine.pathResolver.getDownloadTempDirectory(fresh.id, dir.path), "task_" + fresh.id)
        check(cache.mkdir())
        try {
            val staged = File(cache, fresh.fileName)
            webmFromStart(staged)
            val file = staged.path.toPath()
            engine.enqueueTask(fresh.copy(retainedSection = RetainedSectionState.UNVERIFIED))
            val timing = VideoCut.SectionTiming(10010, 10000, 0, 300, null, 7, 7)
            assertTrue(engine.offerOriginalSection(fresh, file, timing))
            val saved = engine.tasksState.value.getValue(fresh.id)
            engine.verifySectionForPublication(fresh, file)
            suspend fun blocked() {
                kotlin.test.assertFailsWith<IllegalStateException> { engine.verifySectionForPublication(fresh, file) }
                assertFalse(File(dir, fresh.fileName).exists())
            }
            for (changed in listOf(saved.copy(clipEnd = "9"), saved.copy(retainedSectionIdentity = ""),
                saved.copy(status = DownloadStatus.PAUSED), saved.copy(formatId = "313"),
                saved.copy(selectedClipFormat = "mp4"), saved.copy(url = "http://127.0.0.1/changed"))) {
                engine.enqueueTask(changed)
                blocked()
            }
            engine.enqueueTask(saved)
            staged.appendBytes(byteArrayOf(0))
            blocked()
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test
    fun lateVideoStartCannotBeRecoveredByKeepingOrRetrying() = runBlocking {
        val engine = MediaStreamDownloader()
        val task = DownloadTask(id = dir.name, fileName = "late.webm", url = "http://127.0.0.1/unused",
            destinationPath = dir.path, formatId = "313", engineType = EngineType.MEDIA_STREAM, status = DownloadStatus.ERROR,
            selectedClipFormat = "webm", clipStart = "00:05:00", clipEnd = "00:06:00",
            retainedSection = RetainedSectionState.UNVERIFIED)
        val cache = File(engine.pathResolver.getDownloadTempDirectory(task.id, dir.path), "task_" + task.id)
        check(cache.mkdir())
        try {
            val staged = File(cache, task.fileName)
            val tail = File(dir, "tail.webm")
            val sound = File(dir, "sound.webm")
            ff("-v", "error", "-f", "lavfi", "-i", "color=blue:size=64x48:rate=30000/1001", "-frames:v", "1674",
                "-c:v", "libvpx-vp9", "-deadline", "realtime", "-cpu-used", "8", tail.path)
            ff("-v", "error", "-copyts", "-itsoffset", "0.0075", "-f", "lavfi", "-i", "anullsrc=r=48000:cl=stereo:d=60",
                "-frames:a", "2999", "-c:a", "libopus", sound.path)
            ff("-v", "error", "-copyts", "-itsoffset", "4.171", "-i", tail.path, "-i", sound.path,
                "-map", "0:v", "-map", "1:a", "-c", "copy", staged.path)
            val before = staged.readBytes()
            assertEquals(SectionBounds.INVALID, VideoCut.sectionBounds(staged.path, 300000, 60000))
            engine.enqueueTask(task.copy(downloadedBytes = staged.length()))
            assertFalse(engine.recoverSection(task.id, SectionAction.CHECK))
            val failed = engine.tasksState.value.getValue(task.id)
            assertEquals(DownloadStatus.ERROR, failed.status)
            assertEquals(LocalizationManager.Strings.clipMissingStart, failed.errorMessage)
            assertEquals(null, engine.sectionRecovery(failed))
            assertFalse(engine.recoverSection(task.id, SectionAction.KEEP))
            assertTrue(engine.start(failed).isFailure)
            assertTrue(before.contentEquals(staged.readBytes()))
            assertFalse(File(dir, task.fileName).exists())
            val saved = TaskCache.decode(TaskCache.encode(listOf(failed))).single().toTask(dir.path)
            val error = checkNotNull(com.michelle.raouf.fetch_jet.domain.model.DownloadErrorClassifier.classify(saved))
            assertEquals(LocalizationManager.Strings.clipMissingStart, error.summary)
            assertEquals(null, error.actionLabel)
            assertEquals(null, saved.clipTimingNotice)
        } finally {
            cache.deleteRecursively()
        }
    }

    private fun decodedOpusTiming(file: File): Pair<Long, Long> {
        val report = ff("-v", "error", "-xerror", "-copyts", "-i", file.path,
            "-map", "0:a:0", "-c:a", "pcm_s16le", "-f", "framecrc", "-")
        assertTrue("#tb 0: 1/48000" in report, report)
        val frames = report.lineSequence().filter { it.startsWith("0,") }.map {
            val f = it.split(',')
            f[2].trim().toLong() to f[3].trim().toLong()
        }.toList()
        assertTrue(frames.isNotEmpty())
        frames.zipWithNext().forEach { (a, b) -> assertEquals(a.first + a.second, b.first) }
        return kotlin.math.round(frames.first().first / 48.0).toLong() to
            kotlin.math.round((frames.last().first + frames.last().second) / 48.0).toLong()
    }

    @Test
    fun webmZeroStartThroughDownloader() = localDash(true, zeroStart = true)

    private fun localDash(throughDownloader: Boolean, zeroStart: Boolean = false) = runBlocking {
        val source = File(dir, "source.webm")
        val seconds = if (zeroStart) 12 else 6
        val format = if (zeroStart) "242" else "244"
        val width = if (zeroStart) 426 else 64
        val height = if (zeroStart) 240 else 48
        if (zeroStart) {
            ff("-v", "error", "-f", "lavfi", "-i", "testsrc2=size=426x240:rate=30000/1001:duration=12",
                "-f", "lavfi", "-i", "anullsrc=r=48000:cl=stereo", "-shortest", "-c:v", "libvpx-vp9",
                "-deadline", "realtime", "-cpu-used", "8", "-g", "90", "-b:v", "80k", "-c:a", "libopus", source.path)
        } else syntheticSection(source, "webm", seconds)
        val video = File(dir, "video.webm")
        val audio = File(dir, "audio.webm")
        ff("-v", "error", "-i", source.path, "-an", "-c", "copy", video.path)
        ff("-v", "error", "-i", source.path, "-vn", "-c", "copy", audio.path)
        val mpd = """<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT${seconds}S">
            <Period duration="PT${seconds}S">
            <AdaptationSet mimeType="video/webm"><Representation id="$format" codecs="vp9" width="$width" height="$height" bandwidth="50000"><BaseURL>video.webm</BaseURL></Representation></AdaptationSet>
            <AdaptationSet mimeType="audio/webm"><Representation id="251" codecs="opus" bandwidth="5000"><BaseURL>audio.webm</BaseURL></Representation></AdaptationSet>
            </Period></MPD>""".trimIndent().encodeToByteArray()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        val host = server(pool) { ex ->
            val path = ex.requestURI.path
            val data = when (path) {
                "/test.mpd" -> mpd
                "/video.webm" -> video.readBytes()
                "/audio.webm" -> audio.readBytes()
                else -> { ex.sendResponseHeaders(404, -1); return@server }
            }
            ex.responseHeaders.set("Content-Type", when (path) {
                "/test.mpd" -> "application/dash+xml"
                "/audio.webm" -> "audio/webm"
                else -> "video/webm"
            })
            val from = ex.requestHeaders.getFirst("Range")?.substringAfter("bytes=")?.substringBefore('-')?.toIntOrNull()
            val offset = from ?: 0
            if (from != null) ex.responseHeaders.add("Content-Range", "bytes $offset-" + data.lastIndex + "/" + data.size)
            ex.sendResponseHeaders(if (from == null) 200 else 206, (data.size - offset).toLong())
            ex.responseBody.write(data, offset, data.size - offset)
        }
        try {
            val out = File(dir, "output").apply { mkdir() }
            if (throughDownloader) {
                val engine = MediaStreamDownloader()
                val task = DownloadTask(id = dir.name, url = host.origin + "/test.mpd", fileName = "clip",
                    destinationPath = out.path, engineType = EngineType.MEDIA_STREAM, status = DownloadStatus.QUEUED,
                    clipStart = if (zeroStart) "" else "1", clipEnd = if (zeroStart) "00:00:10" else "4",
                    formatId = format, selectedClipFormat = "webm")
                val restored = TaskCache.decode(TaskCache.encode(listOf(task))).single().toTask(out.path)
                assertEquals(task.url, restored.url)
                assertEquals("webm", restored.selectedClipFormat)
                engine.enqueueTask(restored)
                engine.executeMediaDownload(task.id)
                val downloaded = engine.tasksState.value.getValue(task.id)
                assertEquals("clip.webm", downloaded.fileName)
                if (zeroStart) {
                    assertEquals(DownloadStatus.COMPLETED, downloaded.status, downloaded.errorMessage)
                    assertEquals(1f, downloaded.progress)
                    assertEquals(null, downloaded.retainedSection)
                    assertTrue(downloaded.retainedSectionIdentity.isEmpty())
                    assertEquals(null, engine.sectionRecovery(downloaded))
                    assertEquals(null, downloaded.errorMessage)
                    assertEquals(File(out, downloaded.fileName).length(), downloaded.downloadedBytes)
                    assertEquals(downloaded.downloadedBytes, downloaded.totalBytes)
                    val (actualStart, actualEnd) = decodedOpusTiming(File(out, downloaded.fileName))
                    val expectedDifference = maxOf(actualStart, actualEnd - 10_000L)
                    assertTrue(expectedDifference in 1L..24L)
                    assertEquals(expectedDifference, downloaded.clipTimingDifferenceMs)
                    val saved = TaskCache.decode(TaskCache.encode(listOf(downloaded))).single().toTask(out.path)
                    assertEquals(DownloadStatus.COMPLETED, saved.status)
                    assertEquals(downloaded.clipTimingNotice, saved.clipTimingNotice)
                    assertEquals(expectedDifference, saved.clipTimingDifferenceMs)
                    assertTrue(checkNotNull(saved.clipTimingNotice).contains("$expectedDifference ms"))
                    assertEquals(null, saved.copy(status = DownloadStatus.PAUSED).clipTimingNotice)
                    assertEquals(null, saved.copy(clipByCutting = true).clipTimingNotice)
                    assertEquals(null, saved.copy(clipTimingDifferenceMs = 0).clipTimingNotice)
                    assertEquals(null, engine.sectionRecovery(saved))
                    assertFalse(com.michelle.raouf.fetch_jet.domain.model.DownloadErrorClassifier.canResumeFromRow(saved))
                    assertEquals(null, com.michelle.raouf.fetch_jet.domain.model.DownloadErrorClassifier.classify(saved))
                } else {
                    assertEquals(DownloadStatus.PAUSED, downloaded.status)
                    assertEquals(0L, downloaded.clipTimingDifferenceMs)
                    val recovery = engine.sectionRecovery(downloaded)
                    assertEquals(SectionAction.KEEP, recovery?.action, downloaded.errorMessage)
                    assertFalse(checkNotNull(recovery).verified)
                    val retained = File(File(engine.pathResolver.getDownloadTempDirectory(task.id, out.path),
                        "task_" + task.id), downloaded.fileName)
                    val actualStart = decodedOpusTiming(retained).first
                    assertTrue(actualStart in 1L..24L)
                    assertTrue(recovery.message.contains("A Δ +$actualStart ms"), recovery.message)
                    assertFalse(File(out, "clip.webm").exists())
                    assertTrue(engine.recoverSection(task.id, SectionAction.KEEP))
                }
                assertEquals(DownloadStatus.COMPLETED, engine.tasksState.value.getValue(task.id).status)
            } else {
                val ok = downloadMediaWithPlatformTool(host.origin + "/test.mpd", out.path, "clip.webm",
                    "244", "1", "4", onProgress = { _, _, _, _, _ -> })
                assertTrue(ok, MediaToolErrors.last(out.path))
            }
            assertEquals(listOf("clip.webm"), out.list().orEmpty().toList())
            val result = File(out, "clip.webm")
            assertContainer(result, "webm")
            fun frames(file: File) = ff("-v", "error", "-i", file.path, "-map", "0:v", "-fps_mode",
                "passthrough", "-f", "framemd5", "-").lineSequence().filter { it.startsWith("0,") }
                .map { it.substringAfterLast(',') }.toList()
            val interval = if (zeroStart) 0 until 300 else 30 until 120
            assertEquals(frames(source).slice(interval), frames(result))
            if (zeroStart) {
                fun packets(file: File, track: String) = ff("-v", "error", "-i", file.path, "-map", "0:$track",
                    "-c", "copy", "-f", "framehash", "-").lineSequence().filter { it.startsWith("0,") }
                    .map { it.split(',')[5].trim() }.toList()
                assertEquals(packets(video, "v").take(300), packets(result, "v"))
                assertEquals(packets(audio, "a").take(500), packets(result, "a"))
            }
        } finally {
            host.stop(0)
            pool.shutdownNow()
        }
    }

    @Test
    fun validAacPrimingRemainsContinuous() {
        val track = VideoCut.ClipTimeline(1, 48000)
        track.readAudioHeader("#tb 1: 1/48000\n#codec_id 1: aac\n1,0,0,1024,3\n1,1024,1024,1024,3", 1, 0L)
        for (n in 1..45) assertTrue(track.advance(n * 1024L, 1024))
        assertTrue(track.advance(47104, 896))
        assertTrue(track.audioMatches(1000))
    }

    @Test
    fun aacPrimingMustNotHideAnOverlappingPacket() {
        val track = VideoCut.ClipTimeline(1, 48000)
        track.readAudioHeader("#tb 1: 1/48000\n#codec_id 1: aac\n1,0,0,1024,3\n1,1024,1024,1024,3", 1, 0L)
        if (!track.advance(1024, 1024) || !track.advance(1024, 1024)) return
        for (n in 2..45) if (!track.advance(n * 1024L, 1024)) return
        if (!track.advance(47104, 896)) return
        assertFalse(track.audioMatches(1000), "duplicate [1024,2048) passed with last sample at 48000")
    }

    @Test
    fun cancelledCheckWithMarkerRemainsRecoverable() = cancelCheck(RetainedSectionState.BOUNDED)

    @Test
    fun cancelledLegacyCheckRemainsRecoverable() = cancelCheck(null)

    private fun cancelCheck(marker: RetainedSectionState?) = runBlocking {
        val engine = MediaStreamDownloader()
        val task = DownloadTask(
            id = dir.name, url = "http://127.0.0.1/clip.mp4", fileName = "result.mp4",
            destinationPath = dir.path, engineType = EngineType.MEDIA_STREAM, status = DownloadStatus.ERROR,
            clipStart = "0", clipEnd = "2", errorMessage = LocalizationManager.Strings.clipOriginalUnavailable,
            retainedSection = marker
        )
        val cache = File(engine.pathResolver.getDownloadTempDirectory(task.id, dir.path), "task_" + task.id)
        check(cache.mkdir())
        try {
            val staged = File(cache, task.fileName)
            ff("-v", "error", "-f", "lavfi", "-i", "testsrc2=size=96x64:rate=25:duration=2",
                "-an", "-c:v", "libx264", "-bf", "0", staged.path)
            val original = staged.readBytes()
            engine.enqueueTask(task.copy(downloadedBytes = staged.length()))
            val caller = launch { engine.recoverSection(task.id, SectionAction.CHECK) }
            withTimeout(5000) {
                engine.tasksState.first { it[task.id]?.status == DownloadStatus.DOWNLOADING }
                val job = engine.activeJobs.value.getValue(task.id)
                caller.cancelAndJoin()
                job.join()
                assertTrue(job.isCancelled)
            }
            val paused = engine.tasksState.value.getValue(task.id)
            assertEquals(DownloadStatus.PAUSED, paused.status)
            assertTrue(staged.readBytes().contentEquals(original))
            assertFalse(File(dir, task.fileName).exists())
            assertEquals(SectionAction.CHECK, engine.sectionRecovery(paused)?.action, "saved clip lost recovery after caller cancellation")
            assertTrue(engine.recoverSection(task.id, SectionAction.CHECK))
            assertTrue(engine.recoverSection(task.id, SectionAction.KEEP))
            assertTrue(File(dir, task.fileName).readBytes().contentEquals(original))
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test
    fun protectedClipCacheRestoresTheLinkAndRetainedSelection() {
        val task = DownloadTask(id = dir.name, url = "http://127.0.0.1/test.mpd", fileName = "clip.webm",
            destinationPath = dir.path, engineType = EngineType.MEDIA_STREAM, status = DownloadStatus.PAUSED,
            clipStart = "12.012", clipEnd = "22.012", formatId = "313", selectedClipFormat = "webm",
            retainedSection = RetainedSectionState.BOUNDED, retainedSectionIdentity = "a".repeat(64))
        val json = TaskCache.encode(listOf(task))
        assertFalse(json.contains(task.url))
        val record = TaskCache.decode(json).single()
        assertTrue(Secrets.isProtected(record.url))
        assertEquals(task, record.toTask(dir.path))
    }

    @Test
    fun plaintextProtectorCannotPersistAUsableClipLink() {
        val task = DownloadTask(id = dir.name, url = "http://127.0.0.1/test.mpd", fileName = "clip.webm",
            destinationPath = dir.path, engineType = EngineType.MEDIA_STREAM, status = DownloadStatus.QUEUED)
        var failed = false
        val json = TaskCache.encode(listOf(task), onProtectionFailure = { failed = true }, protect = { it })
        assertTrue(failed)
        assertFalse(json.contains(task.url))
        val restored = TaskCache.decode(json).single().toTask(dir.path)
        assertEquals("", restored.url)
        assertEquals(DownloadStatus.ERROR, restored.status)
    }

    @Test
    fun unchangedClipSurvivesProcessRestart() = restart(false)

    @Test
    fun substitutedClipCannotBePublishedAfterProcessRestart() = restart(true)

    @Test
    fun changedSelectionCannotReuseVerifiedClipAfterRestart() = restart(false, changeSelection = true)

    private fun restart(replace: Boolean, changeSelection: Boolean = false) = runBlocking {
        val engine = MediaStreamDownloader()
        val task = DownloadTask(
            id = dir.name, url = "http://127.0.0.1/clip.mp4", fileName = "result.mp4",
            destinationPath = dir.path, engineType = EngineType.MEDIA_STREAM, status = DownloadStatus.ERROR,
            clipStart = "0", clipEnd = "2", errorMessage = LocalizationManager.Strings.clipOriginalUnavailable
        )
        val cache = File(engine.pathResolver.getDownloadTempDirectory(task.id, dir.path), "task_" + task.id)
        check(cache.mkdir())
        try {
            val staged = File(cache, task.fileName)
            fun generate(color: String) = ff("-v", "error", "-f", "lavfi", "-i",
                "color=$color:size=96x64:rate=25:duration=2", "-an", "-c:v", "libx264", "-bf", "0", staged.path)
            generate("red")
            val original = frame(staged)
            engine.enqueueTask(task.copy(downloadedBytes = staged.length()))
            assertTrue(engine.recoverSection(task.id, SectionAction.CHECK))
            val checked = engine.tasksState.value.getValue(task.id)
            assertTrue(checkNotNull(engine.sectionRecovery(checked)).verified)
            val saved = if (changeSelection) checked.copy(clipStart = "2", clipEnd = "4") else checked
            File(dir, "cache.json").writeText(TaskCache.encode(listOf(saved)))
            if (replace) generate("blue")
            val expected = frame(staged)
            assertEquals(replace, original != expected)
            val cp = generateSequence(javaClass.classLoader) { it.parent }.filterIsInstance<URLClassLoader>()
                .flatMap { it.urLs.asSequence() }.filter { it.protocol == "file" }
                .map { File(it.toURI()).path }.toList().joinToString(File.pathSeparator)
                .ifBlank { System.getProperty("java.class.path") }
            val args = File(dir, "args.txt")
            args.writeText("-cp\n\"" + cp.replace('\\', '/') + "\"\n")
            val output = File(dir, "child.log")
            val proc = ProcessBuilder(File(System.getProperty("java.home"), "bin/java").path,
                "-Duser.home=" + System.getProperty("user.home"), "-Djava.io.tmpdir=" + System.getProperty("java.io.tmpdir"),
                "@" + args.path, ClipRecoveryChild::class.java.name, dir.path)
                .redirectErrorStream(true).redirectOutput(output).start()
            try {
                assertTrue(proc.waitFor(30, TimeUnit.SECONDS))
                assertEquals(0, proc.exitValue(), output.readText().takeLast(450))
            } finally {
                if (proc.isAlive) proc.destroyForcibly()
            }
            val published = File(dir, task.fileName)
            val actual = if (published.exists()) frame(published) else null
            assertEquals(if (replace || changeSelection) null else original, actual,
                "parent verified=$original; replacement=$expected; " + output.readLines().lastOrNull { it.startsWith("CHECK=") })
        } finally {
            cache.deleteRecursively()
        }
    }
}

object ClipRecoveryChild {
    @JvmStatic
    fun main(args: Array<String>) = runBlocking {
        LocalizationManager.registerProviders(com.michelle.raouf.fetch_jet.core.i18n.data_provider.EnglishProvider)
        val out = File(args.single())
        val task = TaskCache.decode(File(out, "cache.json").readText()).single().toTask(out.path)
        check(task.url == "http://127.0.0.1/clip.mp4")
        val engine = MediaStreamDownloader()
        engine.enqueueTask(task)
        val checked = engine.recoverSection(task.id, SectionAction.CHECK)
        check(!File(out, task.fileName).exists())
        val kept = checked && engine.recoverSection(task.id, SectionAction.KEEP)
        println("CHECK=$checked KEEP=$kept")
    }
}
