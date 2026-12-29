package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.michelle.raouf.fetch_jet.domain.model.canResume
import com.michelle.raouf.fetch_jet.feature.queue_manager.toPersisted
import com.michelle.raouf.fetch_jet.feature.queue_manager.toTask
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.tbib.kmp_localization.LocalizationManager
import com.sun.net.httpserver.HttpServer
import com.michelle.raouf.fetch_jet.feature.video_cut.VideoCut
import com.michelle.raouf.fetch_jet.feature.video_cut.VideoCut.SectionBounds
import com.michelle.raouf.fetch_jet.feature.media_extractor.MediaStreamDownloader.SectionAction
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toPath
import java.io.File
import java.net.InetSocketAddress
import org.junit.Assume
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ClipCutTest {
    @kotlin.test.BeforeTest
    fun registerTestStrings() {
        if (runCatching { LocalizationManager.Strings }.isFailure) {
            LocalizationManager.registerProviders(com.michelle.raouf.fetch_jet.core.i18n.data_provider.EnglishProvider)
        }
    }

    private val ffmpeg: String? get() = getExistingFfmpegBinary()?.absolutePath

    @Test
    fun sectionArgsOnlyForTheSectionMode() {
        assertEquals(listOf("--download-sections", "*12-17.5"), clipSectionArgs("12", "17.5", false))
        assertEquals(listOf("--download-sections", "*0-00:01:05"), clipSectionArgs(" ", "00:01:05", false))
        assertEquals(listOf("--download-sections", "*11.5-inf"), clipSectionArgs("11.5", null, false))
        assertEquals(emptyList(), clipSectionArgs("12", "17.5", true))
        assertEquals(emptyList(), clipSectionArgs(null, "", false))
        assertEquals(11_500L, clipTimeMs("11.5"))
        assertEquals(3_723_250L, clipTimeMs("01:02:03.25"))
        assertEquals(null, clipTimeMs(""))
    }

    @Test
    fun strictClipKeepsChosenFormat() {
        val choices = videoWithAudioSelector("135", strict = true).split("/")
        assertTrue(choices.all { it.substringBefore("+") == "135" })
        assertTrue(choices.contains("135"))
    }

    private fun makeSilentSource(source: File, bFrames: Int = 0) {
        run(
            "-v", "error", "-f", "lavfi", "-i", "testsrc2=size=160x120:rate=30:duration=10",
            "-an", "-c:v", "libx264", "-g", "60", "-bf", bFrames.toString(), "-sc_threshold", "0",
            "-movflags", "+faststart", source.path
        )
        assertEquals(300, frames(source))
    }

    private fun assertFramesEqual(source: File, clip: File, start: Double) {
        fun hashes(file: File) = run(
            "-v", "error", "-xerror", "-copyts", "-i", file.path, "-fps_mode", "passthrough",
            "-enc_time_base", "demux", "-f", "framemd5", "-"
        ).lines().filter { it.isNotBlank() && !it.startsWith("#") }.map { it.split(',').map(String::trim) }
        val frames = hashes(clip)
        assertEquals(180, frames.size)
        val original = hashes(source).drop((start * FPS).toInt()).take(180)
        assertEquals(original.map { it.last() }, frames.map { it.last() })
        assertEquals(original.map { it[2].toLong() - original.first()[2].toLong() }, frames.map { it[2].toLong() })
        assertEquals(original.map { it[3] }, frames.map { it[3] })
    }

    @Test
    fun silentFractionalBounds() {
        fun track(n: Int) = VideoCut.ClipTimeline(1, 30000).apply {
            repeat(n) { assertTrue(advance(it * 1001L, if (it == n - 1) 1659 else 1001)) }
        }
        val video = track(7492)
        assertEquals(VideoCut.SectionBounds.MATCH, video.videoBounds(355000, 250000, 640))
        assertEquals(VideoCut.SectionBounds.BOUNDED, video.videoBounds(355001, 250000, 640))
        assertEquals(VideoCut.SectionBounds.INVALID, track(7493).videoBounds(355000, 250000, 640))
        assertEquals(VideoCut.SectionBounds.INVALID, track(7491).videoBounds(355000, 250000, 640))
        assertEquals(VideoCut.SectionBounds.INVALID, video.videoBounds(355000, 250000, 1001))
        val audio = VideoCut.ClipTimeline(1, 48000)
        assertTrue(!audio.advance(1, 48))
        assertTrue(audio.advance(0, 48))
        assertTrue(!audio.advance(49, 960))
        repeat(12500) { assertTrue(audio.advance(48 + 960L * it, 960)) }
        assertTrue(audio.audioMatches(250000))
        assertTrue(audio.advance(12000048, 960))
        assertTrue(!audio.audioMatches(250000, true))
    }

    @Test
    fun silentFractionalSection() = runBlocking {
        Assume.assumeTrue("ffmpeg binary required", ffmpeg != null)
        val dir = workDir()
        try {
            val source = File(dir, "source.mp4")
            run("-v", "error", "-f", "lavfi", "-i", "testsrc2=size=96x64:rate=30000/1001:duration=10",
                "-f", "lavfi", "-i", "anullsrc=r=48000:cl=stereo", "-shortest", "-c:v", "libx264",
                "-g", "60", "-bf", "0", "-sc_threshold", "0", "-c:a", "libopus", source.path)
            fun hashes(f: File) = run("-v", "error", "-xerror", "-copyts", "-i", f.path, "-map", "0:v:0",
                "-fps_mode", "passthrough", "-f", "framemd5", "-").lines().filter { it.startsWith("0,") }.map { it.substringAfterLast(',') }
            val original = hashes(source)
            assertEquals(300, original.size)
            for ((start, corrupt) in listOf(1.013 to false, 1.0 to false, 1.0 to true)) {
                val out = File(dir, "out-${System.nanoTime()}").apply { mkdirs() }
                val engine = MediaStreamDownloader()
                val task = task(out, start.toString(), (start + 5).toString(), false)
                engine.enqueueTask(task)
                val cache = File(engine.pathResolver.getDownloadTempDirectory(task.id, out.path), "task_${task.id}").apply { mkdirs() }
                val file = File(cache, task.fileName)
                ytDlpSection(source, file, start, start + 5)
                val bytes = file.readBytes()
                val first = kotlin.math.ceil(start * 30000 / 1001).toInt()
                assertEquals(original.drop(first).take(150), hashes(file))
                val offset = clipTimeMs(task.clipStart)!!
                if (start == 1.013) {
                    assertEquals(file.path.toPath(), engine.cutClipExactly(task.id, task, file.path.toPath(), offset, true))
                    assertTrue(file.readBytes().contentEquals(bytes))
                } else {
                    kotlin.test.assertFailsWith<Exception> { engine.cutClipExactly(task.id, task, file.path.toPath(), offset, true) }
                    val failed = task.copy(status = DownloadStatus.ERROR)
                    engine.enqueueTask(failed)
                    assertTrue(engine.canKeepOriginal(failed))
                    assertTrue(!engine.canKeepOriginal(failed.copy(clipStart = "2")))
                    if (corrupt) file.writeBytes(bytes.copyOf().apply { this[10] = (this[10].toInt() xor 1).toByte() })
                    assertEquals(!corrupt, engine.keepOriginalSection(task.id))
                    if (corrupt) assertTrue(out.listFiles().orEmpty().none { it.extension == "mp4" })
                    else assertTrue(File(out, task.fileName).readBytes().contentEquals(bytes))
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun silentOpusPrimingRequiresPacketEvidence() {
        fun track(start: Long = 0, codec: String = "opus", second: Long = 1008) =
            VideoCut.ClipTimeline(1, 48000).apply {
                readAudioHeader("#tb 1: 1/48000\n#codec_id 1: $codec\n1,0,0,1008,3\n1,$second,$second,960,3", 1, start)
            }
        assertTrue(!track(start = 500).advance(312, 648))
        assertTrue(!track(codec = "aac").advance(312, 648))
        assertTrue(!track(second = 1009).advance(312, 648))
        assertTrue(!track().advance(313, 647))
        val primed = track()
        assertTrue(primed.advance(312, 648))
        assertTrue(!primed.advance(1007, 960))
        assertTrue(primed.advance(1008, 960))
        assertTrue(!primed.advance(2016, 960))
        repeat(498) { assertTrue(primed.advance(1968 + it * 960L, 960)) }
        assertTrue(primed.audioMatches(10000))
        assertTrue(!primed.audioMatches(10020, true))
        assertTrue(!primed.audioMatches(9980, true))
    }

    @Test
    fun silentFrameRateMatrix() {
        for ((den, cadence) in listOf(24 to 1, 25 to 1, 30000 to 1001, 30 to 1, 60 to 1)) {
            for ((start, length) in listOf(0L to 100L, 0L to 10000L, 511L to 415L, 355000L to 250000L)) {
                val period = cadence * 1000L
                fun index(ms: Long) = (ms * den + period - 1) / period
                val count = index(start + length) - index(start)
                val offset = index(start) * period - start * den
                val timeline = VideoCut.ClipTimeline(1, den * 1000L)
                val label = "$den/$cadence $start+$length"
                repeat(count.toInt() - 1) { assertTrue(timeline.advance(it * period, period)) }
                assertEquals(SectionBounds.INVALID, timeline.videoBounds(start, length, offset), label)
                assertTrue(timeline.advance((count - 1) * period, period + offset))
                assertEquals(SectionBounds.MATCH, timeline.videoBounds(start, length, offset), label)
                assertEquals(SectionBounds.INVALID, timeline.videoBounds(start, length, period), label)
                assertTrue(!timeline.advance(count * period + offset + 1, period))
                assertTrue(timeline.advance(count * period + offset, period))
                assertEquals(SectionBounds.INVALID, timeline.videoBounds(start, length, offset), label)
            }
        }
    }

    @Test
    fun exactIsoClipWithNormalizedDecodedEndRetainsAllRequestedFrames() {
        // FFmpeg 8/9 reports normal decoded frame durations after the MP4 edit list.
        // At 24 fps, selecting 400..1000 ms has 14 complete frames, with a 205-tick
        // initial packet phase in the 1/12288 time base (not a missing frame).
        fun track(count: Int) = VideoCut.ClipTimeline(1, 12288).apply {
            repeat(count) { assertTrue(advance(it * 512L, 512L)) }
        }
        assertEquals(SectionBounds.MATCH, track(14).videoBounds(400, 600, 205))
        assertEquals(SectionBounds.INVALID, track(13).videoBounds(400, 600, 205))
        assertEquals(SectionBounds.INVALID, track(15).videoBounds(400, 600, 205))
        assertEquals(SectionBounds.INVALID, track(14).videoBounds(400, 600, 100))
        assertEquals(SectionBounds.INVALID, track(14).videoBounds(400, 600, 205, iso = false))
    }

    @Test
    fun exactIsoClipWithNormalizedNonzeroEndAndCompleteFrameCount() {
        // 30000/1001 fps at 05:00–06:00; packet phase is 992 ticks.
        // Decoding the edit list starts at zero and the last requested frame
        // extends just beyond the requested end in the original phase.
        fun track(count: Int) = VideoCut.ClipTimeline(1, 30000).apply {
            repeat(count) { assertTrue(advance(it * 1001L, 1001L)) }
        }
        assertEquals(SectionBounds.MATCH, track(1798).videoBounds(300000, 60000, 992))
        assertEquals(SectionBounds.INVALID, track(1797).videoBounds(300000, 60000, 992))
        assertEquals(SectionBounds.INVALID, track(1799).videoBounds(300000, 60000, 992))
        assertEquals(SectionBounds.INVALID, track(1798).videoBounds(300000, 60000, 900))
        assertEquals(SectionBounds.INVALID, track(1798).videoBounds(300000, 60000, 992, iso = false))
        assertFalse(track(1798).advance(1801800, 1001))
    }

    @Test
    fun silentShortVideoMatrix() = runBlocking {
        Assume.assumeTrue("ffmpeg binary required", ffmpeg != null)
        val dir = workDir()
        try {
            fun hashes(file: File) = run("-v", "error", "-xerror", "-i", file.path, "-map", "0:v:0",
                "-fps_mode", "passthrough", "-f", "framemd5", "-").lines()
                .filter { it.startsWith("0,") }.map { it.substringAfterLast(',') }
            for ((rate, fps) in listOf("24" to 24, "25" to 25, "30000/1001" to 30, "30" to 30, "60" to 60)) {
                val source = File(dir, "source.mp4")
                run("-y", "-v", "error", "-f", "lavfi", "-i", "testsrc2=size=96x64:rate=$rate:duration=2",
                    "-an", "-c:v", "libx264", "-bf", "0", "-g", "120", "-sc_threshold", "0", source.path)
                val frames = hashes(source)
                assertEquals(fps * 2, frames.size)
                val clip = File(dir, "part.mp4")
                for ((start, length) in listOf(0L to VideoCut.MIN_LENGTH_MS, 400L to 600L)) {
                    ytDlpSection(source, clip, start / 1000.0, (start + length) / 1000.0)
                    val first = (start * fps + 999).toInt() / 1000
                    val end = ((start + length) * fps + 999).toInt() / 1000
                    assertEquals(frames.subList(first, end), hashes(clip), "$rate $start+$length")
                    assertEquals(SectionBounds.MATCH, VideoCut.sectionBounds(clip.path, start, length), "$rate $start+$length")
                }
            }
            val vfr = File(dir, "vfr.mp4")
            run("-v", "error", "-f", "lavfi", "-i", "testsrc2=size=96x64:rate=25:duration=2",
                "-vf", "select=not(eq(mod(n\\,5)\\,2))", "-fps_mode", "vfr", "-an", "-c:v", "libx264", "-bf", "0", vfr.path)
            assertEquals(40, hashes(vfr).size)
            assertEquals(SectionBounds.BOUNDED, VideoCut.sectionBounds(vfr.path, 0, 2000))
            assertEquals(SectionBounds.INVALID, VideoCut.sectionBounds(vfr.path, 0, 1920))
            assertEquals(SectionBounds.INVALID, VideoCut.sectionBounds(vfr.path, 0, 2040))
            for (extension in listOf("mkv", "webm", "mov", "ts")) {
                val remux = File(dir, "variable.$extension")
                val codec = if (extension == "webm") "libvpx-vp9" else "copy"
                run("-v", "error", "-i", vfr.path, "-c:v", codec, "-fps_mode", "passthrough", remux.path)
                assertTrue(remux.length() > 0)
                val expected = if (extension == "ts") SectionBounds.INVALID else SectionBounds.BOUNDED
                assertEquals(expected, VideoCut.sectionBounds(remux.path, 0, 2000), extension)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun silentAudioPacketMatrix() = runBlocking {
        Assume.assumeTrue("ffmpeg binary required", ffmpeg != null)
        val dir = workDir()
        try {
            for ((codec, rate) in listOf("aac" to 44100, "libopus" to 48000)) {
                val source = File(dir, "$rate.mp4")
                run("-v", "error", "-f", "lavfi", "-i", "testsrc2=size=96x64:rate=25:duration=2",
                    "-f", "lavfi", "-i", "anullsrc=r=$rate:cl=stereo", "-shortest", "-c:v", "libx264",
                    "-g", "60", "-bf", "0", "-sc_threshold", "0", "-c:a", codec, source.path)
                val part = File(dir, "audio-$rate.mp4")
                ytDlpSection(source, part, 0.0, 1.0)
                assertEquals(SectionBounds.BOUNDED, VideoCut.sectionBounds(part.path, 0, 1000), codec)
                if (rate == 48000) {
                    val primed = File(dir, "primed.mp4")
                    run("-v", "error", "-i", part.path, "-t", "0.99", "-c", "copy", "-bsf:a",
                        "setts=pts=PTS+312+48*gt(N\\,0):dts=DTS+312+48*gt(N\\,0)", primed.path)
                    assertEquals(25, frames(primed))
                    assertEquals(SectionBounds.MATCH, VideoCut.sectionBounds(primed.path, 0, 1000))
                    assertEquals(SectionBounds.INVALID, VideoCut.sectionBounds(primed.path, 1000, 1000))
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun silentUhdRoundingAndPhase() {
        for ((den, cadence) in listOf(30000L to 1001L, 60000L to 1001L, 24000L to 1001L)) {
            val ticks = den / 1000
            for (start in listOf(0L, 113L, 300000L, 355000L, 1200000L)) {
                val first = (start * ticks + cadence - 1) / cadence
                val frames = ((start + 60000) * ticks + cadence - 1) / cadence - first
                val offset = first * cadence - start * ticks
                val duration = ((frames * cadence + offset + ticks - 1) / ticks) * ticks
                fun trace(delta: Long) = VideoCut.ClipTimeline(1, den).apply {
                    repeat(frames.toInt() - 1) { assertTrue(advance(it * cadence, cadence)) }
                    val last = (frames - 1) * cadence
                    assertTrue(advance(last, duration - last + delta))
                }
                assertEquals(SectionBounds.MATCH, trace(0).videoBounds(start, 60000, offset))
                assertEquals(SectionBounds.INVALID, trace(cadence).videoBounds(start, 60000, offset))
                if (start == 300000L && den == 30000L) {
                    assertEquals(1798L, frames)
                    assertEquals(992L, offset)
                    assertEquals(60027L, trace(0).durationMs)
                    assertEquals(SectionBounds.INVALID, trace(0).videoBounds(start, 60000, 0))
                }
            }
        }
    }

    @Test
    fun silentRetainedClipRecovery() = runBlocking {
        Assume.assumeTrue("ffmpeg binary required", ffmpeg != null)
        val dir = workDir()
        try {
            val source = File(dir, "silent.mp4")
            for (action in listOf(SectionAction.KEEP, SectionAction.TRIM)) {
                val video = if (action == SectionAction.KEEP) source else File(dir, "extra.mp4")
                makeSilentSource(video, if (action == SectionAction.KEEP) 0 else 3)
                val engine = MediaStreamDownloader()
                val out = File(dir, action.name).apply { mkdirs() }
                val task = task(out, "2.5", "8.5", false).copy(
                    status = DownloadStatus.ERROR, progress = 1f, errorMessage = LocalizationManager.Strings.clipOriginalUnavailable
                )
                val cache = File(engine.pathResolver.getDownloadTempDirectory(task.id, out.path), "task_${task.id}").apply { mkdirs() }
                val part = File(cache, task.fileName)
                ytDlpSection(video, part, 2.5, 8.5)
                val before = part.readBytes()
                val failed = task.copy(downloadedBytes = part.length())
                engine.enqueueTask(failed)
                assertEquals(SectionAction.CHECK, engine.sectionRecovery(failed)?.action)
                assertTrue(!engine.recoverSection(task.id, action))
                assertTrue(engine.recoverSection(task.id, SectionAction.CHECK))
                val checked = engine.tasksState.value.getValue(task.id)
                val offer = checkNotNull(engine.sectionRecovery(checked))
                assertEquals(action, offer.action)
                assertTrue(offer.message.contains("ms"))
                assertEquals(null, engine.sectionRecovery(checked.copy(clipEnd = "7.5")))
                assertTrue(before.contentEquals(part.readBytes()))
                assertTrue(!engine.recoverSection(task.id, if (action == SectionAction.KEEP) SectionAction.TRIM else SectionAction.KEEP))
                assertTrue(engine.recoverSection(task.id, action))
                val done = engine.tasksState.value.getValue(task.id)
                assertEquals(DownloadStatus.COMPLETED, done.status)
                val saved = File(out, done.fileName)
                assertEquals(saved.length(), done.totalBytes)
                assertClip(saved, video, 2.5, 8.5)
                if (action == SectionAction.KEEP) assertTrue(before.contentEquals(saved.readBytes()))
                else assertTrue(!before.contentEquals(saved.readBytes()))
                assertTrue(!engine.recoverSection(task.id, action))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun silentExtraFramesNeverTriggerTranscode() = runBlocking {
        Assume.assumeTrue("ffmpeg binary required", ffmpeg != null)
        val dir = workDir()
        try {
            val source = File(dir, "bframes.mp4")
            makeSilentSource(source, bFrames = 3)
            for (start in listOf(2.0, 2.5)) {
                val section = File(dir, "overrun.mp4")
                ytDlpSection(source, section, start, start + 6)
                assertTrue(frames(section) > 180)
                val before = section.readBytes()
                val downloader = MediaStreamDownloader()
                val task = task(dir, start.toString(), (start + 6).toString(), false)
                downloader.enqueueTask(task)
                val error = kotlin.test.assertFailsWith<Exception> {
                    downloader.cutClipExactly(task.id, task, section.path.toPath(), clipTimeMs(task.clipStart)!!, true)
                }
                assertTrue(error.message.orEmpty().contains(LocalizationManager.Strings.clipOriginalUnavailable))
                assertTrue(before.contentEquals(section.readBytes()))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun silentClipBoundariesAndFailure() = runBlocking {
        Assume.assumeTrue("ffmpeg binary required", ffmpeg != null)
        val dir = workDir()
        try {
            val source = File(dir, "silent.mp4")
            makeSilentSource(source)
            val downloader = MediaStreamDownloader()
            for ((start, end) in listOf("2" to "8", "2.5" to "8.5")) {
                val section = File(dir, "section.mp4")
                ytDlpSection(source, section, start.toDouble(), end.toDouble())
                val bytes = section.readBytes()
                val task = task(dir, start, end, cutting = false)
                downloader.enqueueTask(task)
                val result = downloader.cutClipExactly(task.id, task, section.path.toPath(), clipTimeMs(start)!!, true)
                val clip = File(result.toString())
                assertTrue(bytes.contentEquals(clip.readBytes()))
                assertFramesEqual(source, clip, start.toDouble())
                assertClip(clip, source, start.toDouble(), end.toDouble())
                clip.delete()
            }
            val bad = File(dir, "bad.mp4").apply { writeText("unreadable") }
            val task = task(dir, "1", "4", cutting = false)
            downloader.enqueueTask(task)
            kotlin.test.assertFailsWith<Exception> {
                downloader.cutClipExactly(task.id, task, bad.path.toPath(), 1000L, true)
            }
            assertEquals("unreadable", bad.readText())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun silentHlsClipRequestsOnlyOverlappingSegments() = resumeHls()

    @Test
    fun silentHlsRejectsChangedParts() = resumeHls(invalidate = true)

    @Test
    fun silentHlsRejectsChangedSelection() = resumeHls(start = "4")

    @Test
    fun silentHlsWithoutValidatorRestarts() = resumeHls(allowReuse = false)

    private fun resumeHls(invalidate: Boolean = false, start: String = "2", allowReuse: Boolean = true) = runBlocking {
        Assume.assumeTrue("ffmpeg binary required", ffmpeg != null)
        val dir = workDir()
        val source = File(dir, "video.mp4")
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val requested = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val waiting = CompletableDeferred<Unit>()
        val gate = java.util.concurrent.CountDownLatch(1)
        val changed = java.util.concurrent.atomic.AtomicBoolean()
        try {
            makeSilentSource(source)
            val playlist = File(dir, "video.m3u8")
            run("-v", "error", "-i", source.path, "-c", "copy", "-hls_time", "2", "-hls_list_size", "0", playlist.path)
            val files = dir.listFiles().orEmpty().filter { it.extension in setOf("ts", "m3u8") }.associateBy { "/" + it.name }
            assertEquals(6, files.size)
            server.createContext("/") { ex ->
                val path = ex.requestURI.path
                if (path == "/video3.ts" && waiting.complete(Unit)) {
                    gate.await(10, java.util.concurrent.TimeUnit.SECONDS)
                    ex.close()
                    return@createContext
                }
                requested.add("${ex.requestMethod} $path")
                val body = files[path]?.readBytes()
                if (body == null) ex.sendResponseHeaders(404, -1) else {
                    ex.responseHeaders.add("Content-Type", if (path.endsWith(".ts")) "video/mp2t" else "application/vnd.apple.mpegurl")
                    val version = if (changed.get() && path == "/video2.ts") 2 else 1
                    if (allowReuse) ex.responseHeaders.add("ETag", "\"v$version\"")
                    if (ex.requestMethod == "HEAD") {
                        ex.responseHeaders.add("Content-Length", body.size.toString())
                        ex.sendResponseHeaders(200, -1)
                        ex.close()
                        return@createContext
                    }
                    ex.sendResponseHeaders(200, body.size.toLong())
                    ex.responseBody.use { it.write(body) }
                }
                ex.close()
            }
            server.start()
            val url = "http://127.0.0.1:${server.address.port}/video.m3u8"
            val downloader = MediaStreamDownloader()
            val task = task(dir, "2", "8", false).copy(
                url = url, formatId = HlsDownloader.FORMAT_ID, maxConnections = 1, status = DownloadStatus.QUEUED
            )
            downloader.start(task).getOrThrow()
            withTimeout(10000) { waiting.await() }
            downloader.pause(task.id).getOrThrow()
            gate.countDown()
            val paused = downloader.tasksState.value.getValue(task.id)
            assertEquals(DownloadStatus.PAUSED, paused.status)
            assertEquals(allowReuse, paused.canResume())
            assertTrue(paused.chunks.none { it.isActive })
            assertEquals(3, paused.chunks.size)
            assertEquals(listOf("GET /video1.ts", "GET /video2.ts"), requested.filter { it.endsWith(".ts") })
            requested.clear()
            if (invalidate) {
                val base = downloader.pathResolver.getDownloadTempDirectory(task.id, task.destinationPath)
                val part = File(base, "task_${task.id}/seg000000.ts")
                part.writeBytes(part.readBytes().apply { this[0] = (this[0].toInt() xor 1).toByte() })
                changed.set(true)
            }
            val restored = paused.toPersisted { it }.toTask(dir.path).copy(clipStart = start)
            val engine = MediaStreamDownloader()
            engine.enqueueTask(restored)
            engine.resume(task.id).getOrThrow()
            withTimeout(20000) { engine.activeJobs.value[task.id]?.join() }
            val done = engine.tasksState.value.getValue(task.id)
            assertEquals(DownloadStatus.COMPLETED, done.status, done.errorMessage)
            val expected = when {
                !allowReuse -> listOf("GET /video1.ts", "GET /video2.ts", "GET /video3.ts")
                invalidate -> listOf("HEAD /video1.ts", "GET /video1.ts", "HEAD /video2.ts", "GET /video2.ts", "GET /video3.ts")
                start == "4" -> listOf("GET /video2.ts", "GET /video3.ts")
                else -> listOf("HEAD /video1.ts", "HEAD /video2.ts", "GET /video3.ts")
            }
            assertEquals(expected, requested.filter { it.endsWith(".ts") })
            assertClip(File(dir, done.fileName), source, start.toDouble(), 8.0)
        } finally {
            gate.countDown()
            server.stop(0)
            dir.deleteRecursively()
        }
    }

    @Test
    fun silentSectionThroughDownloader() = runBlocking {
        Assume.assumeTrue("ffmpeg and yt-dlp binaries required", ffmpeg != null && getExistingYtDlpBinary() != null)
        val dir = workDir()
        val source = File(dir, "video.mp4")
        val server = serve(source)
        try {
            makeSilentSource(source)
            val url = "http://127.0.0.1:${server.address.port}/video.mp4"
            for ((start, end) in listOf("2" to "8", "2.5" to "8.5", "14" to "18")) {
                val out = File(dir, "out-$start").apply { mkdirs() }
                val downloader = MediaStreamDownloader()
                val task = task(out, start, end, false).copy(url = url, fileName = "clip.mp4", status = DownloadStatus.QUEUED)
                downloader.enqueueTask(task)
                downloader.executeMediaDownload(task.id)
                val done = downloader.tasksState.value.getValue(task.id)
                assertEquals(false, done.canResume())
                if (start == "14") {
                    assertEquals(DownloadStatus.ERROR, done.status)
                    assertTrue(out.listFiles().orEmpty().isEmpty())
                } else {
                    assertEquals(DownloadStatus.COMPLETED, done.status, done.errorMessage)
                    assertClip(File(out, done.fileName), source, start.toDouble(), end.toDouble())
                    assertFramesEqual(source, File(out, done.fileName), start.toDouble())
                    assertEquals(File(out, done.fileName).length(), done.totalBytes)
                    assertEquals(done.totalBytes, done.downloadedBytes)
                    assertEquals(0L, done.approximateTotalBytes)
                    assertEquals(1f, done.progress)
                }
            }
        } finally {
            server.stop(0)
            (server.executor as java.util.concurrent.ExecutorService).shutdownNow()
            dir.deleteRecursively()
        }
    }

    @Test
    fun sectionDownloadRejectsExtraFramesWithoutConversion() = runBlocking {
        Assume.assumeTrue("ffmpeg binary required", ffmpeg != null)
        val dir = workDir()
        try {
            val source = makeSource(dir)
            for ((start, end) in listOf("12" to "17.5", "11.5" to "15")) {
                val section = File(dir, "section.mp4")
                ytDlpSection(source, section, start.toDouble(), end.toDouble())
                val downloader = MediaStreamDownloader()
                val task = task(dir, start, end, cutting = false)
                downloader.enqueueTask(task)
                val before = section.readBytes()
                assertTrue(frames(section) > Math.round((end.toDouble() - start.toDouble()) * FPS))
                val error = kotlin.test.assertFailsWith<Exception> {
                    downloader.cutClipExactly(task.id, task, section.path.toPath(), clipTimeMs(start)!!, true)
                }
                assertTrue(error.message.orEmpty().contains(LocalizationManager.Strings.clipOriginalUnavailable))
                assertTrue(before.contentEquals(section.readBytes()))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun fullDownloadIsCutAtTheExactFrame() = runBlocking {
        Assume.assumeTrue("ffmpeg binary required", ffmpeg != null)
        val dir = workDir()
        try {
            val source = makeSource(dir)
            for ((start, end) in listOf("12" to "17.5", "11.5" to "15")) {
                val full = File(dir, "full.mp4")
                source.copyTo(full, overwrite = true)
                val downloader = MediaStreamDownloader()
                val task = task(dir, start, end, cutting = true)
                downloader.enqueueTask(task)
                val result = downloader.cutClipExactly(task.id, task, full.path.toPath(), 0L, false)
                assertEquals(full.path.toPath(), result)
                assertClip(full, source, start.toDouble(), end.toDouble())
                assertTrue(dir.listFiles()!!.none { it.name.contains(".fjclip") })
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun startAtZeroCutsTheEndExactly() = runBlocking {
        Assume.assumeTrue("ffmpeg binary required", ffmpeg != null)
        val dir = workDir()
        try {
            val source = makeSource(dir)
            val full = File(dir, "full.mp4")
            source.copyTo(full, overwrite = true)
            val downloader = MediaStreamDownloader()
            val task = task(dir, "", "10", cutting = true)
            downloader.enqueueTask(task)
            val result = downloader.cutClipExactly(task.id, task, full.path.toPath(), 0L, false)
            assertEquals(300, frames(File(result.toString())))
            assertTrue(psnr(File(result.toString()), source, 0) > 35.0)
            val open = task(dir, "20", "", cutting = true)
            downloader.enqueueTask(open)
            val whole = File(dir, "whole.mp4")
            source.copyTo(whole, overwrite = true)
            val tail = downloader.cutClipExactly(open.id, open, whole.path.toPath(), 0L, false)
            assertClip(File(tail.toString()), source, 20.0, 30.0)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun realDownloadPathGivesTheExactClip() {
        Assume.assumeTrue("FJ_CLIP_E2E=1 required for full E2E yt-dlp clip test", System.getenv("FJ_CLIP_E2E") == "1")
        val realTools = getToolsDir()
        val realYtDlp = File(realTools, "yt-dlp-dir")
        val realFfmpeg = File(realTools, if (isWindows()) "ffmpeg.exe" else "ffmpeg")
        if (!realYtDlp.isDirectory || !realFfmpeg.isFile) return
        val dir = workDir()
        val oldHome = System.getProperty("user.home")
        val home = File(dir, "home")
        val tools = File(home, ".fetch_jet/tools").apply { mkdirs() }
        realYtDlp.copyRecursively(File(tools, "yt-dlp-dir"))
        File(tools, "yt-dlp-dir").walk().forEach { it.setExecutable(true) }
        realFfmpeg.copyTo(File(tools, realFfmpeg.name)).setExecutable(true)
        System.setProperty("user.home", home.path)
        val server = serve(File(dir, "video.mp4"))
        try {
            val source = makeSource(dir, "video.mp4")
            val url = "http://127.0.0.1:${server.address.port}/video.mp4"
            for (cutting in listOf(false, true)) {
                for ((start, end) in listOf("12" to "17.5", "11.5" to "15")) {
                    val out = File(dir, "out-$cutting-$start").apply { mkdirs() }
                    val downloader = MediaStreamDownloader()
                    val task = task(out, start, end, cutting).copy(url = url, fileName = "clip.mp4", status = DownloadStatus.QUEUED)
                    downloader.enqueueTask(task)
                    runBlocking { downloader.executeMediaDownload(task.id) }
                    val done = downloader.tasksState.value[task.id]!!
                    if (!cutting) {
                        assertEquals(DownloadStatus.ERROR, done.status)
                        assertTrue(done.errorMessage.orEmpty().contains(LocalizationManager.Strings.clipOriginalUnavailable))
                        assertTrue(out.listFiles().orEmpty().isEmpty())
                        continue
                    }
                    assertEquals(DownloadStatus.COMPLETED, done.status, "cutting=$cutting $start-$end: ${done.errorMessage}")
                    val clip = File(out, done.fileName)
                    assertEquals("clip.mp4", clip.name)
                    assertClip(clip, source, start.toDouble(), end.toDouble())
                }
            }
        } finally {
            server.stop(0)
            System.setProperty("user.home", oldHome)
            dir.deleteRecursively()
        }
    }

    @Test
    fun timingFinalFrameClampedAndZeroStart() {
        for (lengthMs in listOf(10_000L, 60_000L, 250_000L)) {
            val den = 30000L
            val cadence = 1001L
            val ticksPerMs = den / 1000L
            val target = lengthMs * ticksPerMs
            val count = ((target + cadence - 1) / cadence).toInt()
            val normal = VideoCut.ClipTimeline(1, den).apply {
                repeat(count) { assertTrue(advance(it * cadence, cadence)) }
            }
            assertEquals(SectionBounds.MATCH, normal.videoBounds(0L, lengthMs, 0L, iso = true), "normal 0..$lengthMs")
            val lastStart = (count - 1) * cadence
            val clampedDur = target - lastStart
            if (clampedDur in 1L..cadence) {
                val clamped = VideoCut.ClipTimeline(1, den).apply {
                    repeat(count - 1) { assertTrue(advance(it * cadence, cadence)) }
                    assertTrue(advance(lastStart, clampedDur))
                }
                assertEquals(SectionBounds.MATCH, clamped.videoBounds(0L, lengthMs, 0L, iso = true), "clamped 0..$lengthMs")
            }
            val missingInterior = VideoCut.ClipTimeline(1, den)
            assertTrue(missingInterior.advance(0L, cadence))
            assertFalse(missingInterior.advance(cadence * 2, cadence))
        }
    }

    @Test
    fun mkvWebmOpusAndAacPrimingAndQuantizedCfr() {
        val webmOpus = VideoCut.ClipTimeline(1, 48000).apply {
            readAudioHeader("#tb 1: 1/1000\n#codec_id 1: opus\n1,0,0,21,3\n1,21,21,20,3", 1, 0L)
        }
        assertTrue(webmOpus.advance(312, 648))
        assertTrue(webmOpus.advance(960, 960))
        assertFalse(webmOpus.advance(2016, 960))
        repeat(498) { assertTrue(webmOpus.advance(1920 + it * 960L, 960)) }
        assertTrue(webmOpus.audioMatches(10_000L))

        val aacPrimed = VideoCut.ClipTimeline(1, 48000).apply {
            readAudioHeader("#tb 1: 1/48000\n#codec_id 1: aac\n1,0,0,1024,3\n1,1024,1024,1024,3", 1, 0L)
        }
        assertFalse(aacPrimed.advance(312, 648))
        assertTrue(aacPrimed.advance(1024, 1024))
        assertTrue(aacPrimed.advance(2048, 1024))

        val webm60 = VideoCut.ClipTimeline(1, 1000)
        var t = 0L
        for (i in 0 until 600) {
            val d = if (i % 3 == 0) 16L else 17L
            assertTrue(webm60.advance(t, d))
            t += d
        }
        assertEquals(SectionBounds.MATCH, webm60.videoBounds(0L, 10_000L, 0L, iso = false))
        assertEquals(SectionBounds.BOUNDED, webm60.videoBounds(5_000L, 10_000L, 0L, iso = false))

        val webmMissing = VideoCut.ClipTimeline(1, 1000)
        var tm = 0L
        for (i in 0 until 599) {
            val d = if (i == 100) 33L else if (i % 3 == 0) 16L else 17L
            assertTrue(webmMissing.advance(tm, d))
            tm += d
        }
        assertEquals(SectionBounds.INVALID, webmMissing.videoBounds(0L, 10_000L, 0L, iso = false))
    }

    @Test
    fun millisecondRoundedFrameDurationMayOverhangNextPtsByOneTick() {
        // FFmpeg 9.1 reports a rounded 17 ms duration for all 60 fps frames,
        // while the Matroska PTS alternates 16/17 ms. The exact cadence and count
        // still have to match; larger overlaps/gaps and duplicate PTS are invalid.
        fun track() = VideoCut.ClipTimeline(1, 1000).apply { allowMsQuantization = true }
        val valid = track()
        repeat(600) { assertTrue(valid.advance(it * 1000L / 60, 17L), "frame $it") }
        assertEquals(SectionBounds.MATCH, valid.videoBounds(0, 10_000, 0, iso = false))
        val truncated = track()
        repeat(599) { assertTrue(truncated.advance(it * 1000L / 60, 17L)) }
        assertEquals(SectionBounds.INVALID, truncated.videoBounds(0, 10_000, 0, iso = false))
        for (pts in listOf(0L, 15L, 19L)) {
            val invalid = track()
            assertTrue(invalid.advance(0, 17))
            assertFalse(invalid.advance(pts, 17))
        }
        val exact = VideoCut.ClipTimeline(1, 1000)
        assertTrue(exact.advance(0, 17))
        assertFalse(exact.advance(16, 17))
    }

    @Test
    fun opusMillisecondHeaderProvesTwentyOneMsNaturalStartWithoutMissingPacket() {
        fun track(start: Long = 14, second: Long = 34, third: Long = 54,
                  requestedStart: Long = 0, codec: String = "opus") =
            VideoCut.ClipTimeline(1, 48000).apply {
                readAudioHeader("#tb 1: 1/1000\n#codec_id 1: $codec\n1,0,$start,20,3\n1,0,$second,20,3\n1,0,$third,20,3", 1, requestedStart)
            }
        val exact = track()
        assertTrue(exact.advance(1008, 648))
        repeat(499) { assertTrue(exact.advance(1656 + it * 960L, 960)) }
        assertTrue(exact.audioMatches(10_000, true))
        assertFalse(exact.audioMatches(10_000))
        assertEquals(21L, exact.naturalAudioDifferenceMs(10_000))
        assertFalse(track(15, 35, 55).advance(1008, 648))
        assertFalse(track(second = 35, third = 55).advance(1008, 648))
        assertFalse(track(third = 55).advance(1008, 648))
        assertFalse(track(codec = "aac").advance(1008, 648))
        assertFalse(track().advance(1009, 648))
        assertFalse(track().advance(1008, 960))
        val nonzero = track(requestedStart = 1_000)
        assertTrue(nonzero.advance(1008, 648))
        repeat(149) { assertTrue(nonzero.advance(1656 + it * 960L, 960)) }
        assertTrue(nonzero.audioMatches(3_000, true))
        assertEquals(0L, nonzero.naturalAudioDifferenceMs(3_000))
    }

    @Test
    fun realSyntheticWebmAndMkvZeroStart() = runBlocking {
        Assume.assumeTrue("ffmpeg binary required", ffmpeg != null)
        val dir = workDir()
        try {
            val mkv = File(dir, "silent.mkv")
            run(
                "-y", "-v", "error",
                "-f", "lavfi", "-i", "testsrc2=size=96x64:rate=30:duration=2",
                "-f", "lavfi", "-i", "anullsrc=r=48000:cl=stereo",
                "-shortest", "-c:v", "libx264", "-g", "60", "-bf", "0", "-sc_threshold", "0",
                "-c:a", "libopus", mkv.path
            )
            assertTrue(mkv.length() > 0L)
            val mkvBounds = VideoCut.sectionBounds(mkv.path, 0L, 2000L)
            assertTrue(mkvBounds == SectionBounds.MATCH || mkvBounds == SectionBounds.BOUNDED, "mkv bounds=$mkvBounds")
            assertEquals(SectionBounds.INVALID, VideoCut.sectionBounds(mkv.path, 0L, 3000L))

            val webm = File(dir, "silent.webm")
            run(
                "-y", "-v", "error",
                "-f", "lavfi", "-i", "testsrc2=size=96x64:rate=30:duration=2",
                "-f", "lavfi", "-i", "anullsrc=r=48000:cl=stereo",
                "-shortest", "-c:v", "libvpx-vp9", "-g", "60", "-deadline", "realtime", "-cpu-used", "8",
                "-c:a", "libopus", webm.path
            )
            assertTrue(webm.length() > 0L)
            val webmBounds = VideoCut.sectionBounds(webm.path, 0L, 2000L)
            assertTrue(webmBounds == SectionBounds.MATCH || webmBounds == SectionBounds.BOUNDED, "webm bounds=$webmBounds")
            assertEquals(SectionBounds.INVALID, VideoCut.sectionBounds(webm.path, 0L, 3000L))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun recoveryPersistsAcrossRestartLocaleSwitchAndProtectsRetainedBytes() = runBlocking {
        Assume.assumeTrue("ffmpeg binary required", ffmpeg != null)
        val dir = workDir()
        try {
            val source = File(dir, "silent.mp4")
            makeSilentSource(source, bFrames = 0)
            val out = File(dir, "out").apply { mkdirs() }
            val task = task(out, "2.5", "8.5", false).copy(
                status = DownloadStatus.ERROR,
                progress = 1f,
                errorMessage = "English message before locale change",
                retainedSection = com.michelle.raouf.fetch_jet.domain.model.RetainedSectionState.BOUNDED
            )
            val engine1 = MediaStreamDownloader()
            val cache = File(engine1.pathResolver.getDownloadTempDirectory(task.id, out.path), "task_${task.id}").apply { mkdirs() }
            val staged = File(cache, task.fileName)
            ytDlpSection(source, staged, 2.5, 8.5)
            val originalBytes = staged.readBytes()

            val persistedJson = com.michelle.raouf.fetch_jet.feature.queue_manager.TaskCache.encode(
                listOf(task.copy(downloadedBytes = staged.length()))
            )
            val restored = com.michelle.raouf.fetch_jet.feature.queue_manager.TaskCache.decode(persistedJson)
                .single().toTask(out.path)
            assertEquals(task.url, restored.url)
            assertEquals(com.michelle.raouf.fetch_jet.domain.model.RetainedSectionState.BOUNDED, restored.retainedSection)

            LocalizationManager.registerProviders(com.michelle.raouf.fetch_jet.core.i18n.data_provider.ArabicProvider)
            try {
                val engine2 = MediaStreamDownloader()
                engine2.enqueueTask(restored)
                assertEquals(SectionAction.CHECK, engine2.sectionRecovery(restored)?.action)
                assertTrue(engine2.start(restored).isFailure)
                assertTrue(staged.exists() && originalBytes.contentEquals(staged.readBytes()))

                assertTrue(engine2.recoverSection(restored.id, SectionAction.CHECK))
                val afterCheck = engine2.tasksState.value.getValue(restored.id)
                assertEquals(DownloadStatus.PAUSED, afterCheck.status)
                assertNull(afterCheck.errorMessage)
                assertEquals(com.michelle.raouf.fetch_jet.domain.model.RetainedSectionState.VERIFIED, afterCheck.retainedSection)
                assertFalse(File(out, restored.fileName).exists())
                val ready = assertNotNull(engine2.sectionRecovery(afterCheck))
                assertEquals(SectionAction.KEEP, ready.action)
                assertTrue(ready.verified)

                assertTrue(engine2.recoverSection(restored.id, SectionAction.KEEP))
                val done = engine2.tasksState.value.getValue(restored.id)
                assertEquals(DownloadStatus.COMPLETED, done.status)
                assertNull(done.retainedSection)
                val published = File(out, done.fileName)
                assertTrue(published.exists() && originalBytes.contentEquals(published.readBytes()))
            } finally {
                LocalizationManager.registerProviders(com.michelle.raouf.fetch_jet.core.i18n.data_provider.EnglishProvider)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun recoverySaveFailurePreservesStagedFileAndOffer(): Unit = runBlocking {
        Assume.assumeTrue("ffmpeg binary required", ffmpeg != null)
        val dir = workDir()
        try {
            val source = File(dir, "silent.mp4")
            makeSilentSource(source, bFrames = 0)
            val blocker = File(dir, "not-a-dir").apply { writeText("occupied") }
            val engine = MediaStreamDownloader()
            val task = task(blocker, "2.5", "8.5", false).copy(
                status = DownloadStatus.ERROR,
                progress = 1f,
                retainedSection = com.michelle.raouf.fetch_jet.domain.model.RetainedSectionState.BOUNDED
            )
            val cache = File(engine.pathResolver.getDownloadTempDirectory(task.id, blocker.path), "task_${task.id}").apply { mkdirs() }
            val staged = File(cache, task.fileName)
            ytDlpSection(source, staged, 2.5, 8.5)
            val originalBytes = staged.readBytes()
            val failedTask = task.copy(downloadedBytes = staged.length())
            engine.enqueueTask(failedTask)
            assertTrue(engine.recoverSection(task.id, SectionAction.CHECK))
            assertFalse(engine.recoverSection(task.id, SectionAction.KEEP))
            assertTrue(staged.exists() && originalBytes.contentEquals(staged.readBytes()))
            val afterFail = engine.tasksState.value.getValue(task.id)
            assertEquals(DownloadStatus.ERROR, afterFail.status)
            assertNotNull(engine.sectionRecovery(afterFail))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun hlsStableIdentityStripsVolatileCredentialsButKeepsContentParams() {
        val a = HlsDownloader.stableIdentityUrl("https://cdn.example.com/hls/v.m3u8?itag=137&signature=aaa&expires=100&token=x1")
        val b = HlsDownloader.stableIdentityUrl("https://cdn.example.com/hls/v.m3u8?expires=200&itag=137&token=y2&signature=bbb")
        val differentRendition = HlsDownloader.stableIdentityUrl("https://cdn.example.com/hls/v.m3u8?itag=136&signature=bbb&expires=200")
        assertEquals(a, b)
        assertTrue(a != differentRendition)
    }

    @Test
    fun hlsDualStreamClipResumeAndCredentialRefresh() = runBlocking {
        Assume.assumeTrue("ffmpeg binary required", ffmpeg != null)
        val dir = workDir()
        val source = File(dir, "av.mp4")
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val requested = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val signedSegments = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val waiting = CompletableDeferred<Unit>()
        val gate = java.util.concurrent.CountDownLatch(1)
        try {
            run(
                "-y", "-v", "error",
                "-f", "lavfi", "-i", "testsrc2=size=96x64:rate=30:duration=8",
                "-f", "lavfi", "-i", "anullsrc=r=48000:cl=stereo",
                "-shortest", "-c:v", "libx264", "-g", "60", "-bf", "0", "-sc_threshold", "0",
                "-c:a", "aac", source.path
            )
            val vDir = File(dir, "v").apply { mkdirs() }
            val aDir = File(dir, "a").apply { mkdirs() }
            run("-v", "error", "-i", source.path, "-an", "-c:v", "copy", "-hls_time", "2", "-hls_list_size", "0", File(vDir, "video.m3u8").path)
            run("-v", "error", "-i", source.path, "-vn", "-c:a", "copy", "-hls_time", "2", "-hls_list_size", "0", File(aDir, "audio.m3u8").path)
            val vFiles = vDir.listFiles().orEmpty().associateBy { "/v/" + it.name }
            val aFiles = aDir.listFiles().orEmpty().associateBy { "/a/" + it.name }
            val allFiles = vFiles + aFiles
            server.createContext("/") { ex ->
                val path = ex.requestURI.path
                val signature = ex.requestURI.rawQuery.orEmpty().split('&').firstOrNull { it.startsWith("signature=") }.orEmpty()
                if (path.endsWith(".ts")) signedSegments.add(signature)
                if (path == "/a/audio2.ts" && waiting.complete(Unit)) {
                    gate.await(10, java.util.concurrent.TimeUnit.SECONDS)
                    ex.close()
                    return@createContext
                }
                requested.add("${ex.requestMethod} $path")
                val body = allFiles[path]?.let { file ->
                    if (path.endsWith(".m3u8")) {
                        file.readLines().joinToString("\n", postfix = "\n") { line ->
                            if (line.isNotBlank() && !line.startsWith("#")) "$line?$signature" else line
                        }.encodeToByteArray()
                    } else file.readBytes()
                }
                if (body == null) ex.sendResponseHeaders(404, -1) else {
                    ex.responseHeaders.add("Content-Type", if (path.endsWith(".ts")) "video/mp2t" else "application/vnd.apple.mpegurl")
                    ex.responseHeaders.add("ETag", "\"dual-v1\"")
                    if (ex.requestMethod == "HEAD") {
                        ex.responseHeaders.add("Content-Length", body.size.toString())
                        ex.sendResponseHeaders(200, -1)
                        ex.close()
                        return@createContext
                    }
                    ex.sendResponseHeaders(200, body.size.toLong())
                    ex.responseBody.use { it.write(body) }
                }
                ex.close()
            }
            server.start()
            val base = "http://127.0.0.1:${server.address.port}"
            val out = File(dir, "out").apply { mkdirs() }
            val downloader = MediaStreamDownloader()
            val task = task(out, "2", "6", false).copy(
                url = "$base/v/video.m3u8?itag=137&signature=sig1",
                pairedAudioUrl = "$base/a/audio.m3u8?itag=140&signature=sig1",
                formatId = HlsDownloader.FORMAT_ID,
                maxConnections = 1,
                status = DownloadStatus.QUEUED,
                requestHeaders = mapOf("Authorization" to "Bearer tok1")
            )
            downloader.start(task).getOrThrow()
            withTimeout(15_000) { waiting.await() }
            downloader.pause(task.id).getOrThrow()
            gate.countDown()
            assertTrue(signedSegments.isNotEmpty() && signedSegments.all { it == "signature=sig1" })
            requested.clear()
            signedSegments.clear()

            val refreshed = downloader.tasksState.value.getValue(task.id).copy(
                url = "$base/v/video.m3u8?itag=137&signature=sig2",
                pairedAudioUrl = "$base/a/audio.m3u8?itag=140&signature=sig2",
                requestHeaders = mapOf("Authorization" to "Bearer tok2")
            )
            val engine2 = MediaStreamDownloader()
            engine2.enqueueTask(refreshed)
            engine2.resume(refreshed.id).getOrThrow()
            withTimeout(20_000) { engine2.activeJobs.value[refreshed.id]?.join() }
            val done = engine2.tasksState.value.getValue(refreshed.id)
            assertEquals(DownloadStatus.COMPLETED, done.status, done.errorMessage)
            assertTrue(requested.none { it == "GET /v/video1.ts" }, "verified video segment should not be re-fetched: $requested")
            assertTrue(signedSegments.isNotEmpty() && signedSegments.all { it == "signature=sig2" })
            val actualFile = File(out, done.fileName)
            assertTrue(actualFile.length() > 1024L)
            fun frameHashes(file: File) = run("-v", "error", "-i", file.path, "-map", "0:v:0",
                "-fps_mode", "passthrough", "-f", "framemd5", "-").lineSequence()
                .filter { it.startsWith("0,") }.map { it.substringAfterLast(',').trim() }.toList()
            val expected = frameHashes(source).drop(60).take(120)
            assertEquals(120, expected.size)
            assertEquals(expected, frameHashes(actualFile))
        } finally {
            gate.countDown()
            server.stop(0)
            dir.deleteRecursively()
        }
    }

    private fun assertClip(clip: File, source: File, start: Double, end: Double) {
        val first = (start * FPS).toInt()
        val at = psnr(clip, source, first)
        val before = psnr(clip, source, first - 1)
        val after = psnr(clip, source, first + 1)
        assertTrue(at > 35.0 && at > before && at > after, "${clip.name} $start: psnr at $at, before $before, after $after")
        val expected = Math.round((end - start) * FPS).toInt()
        assertEquals(expected, frames(clip), "${clip.name} $start-$end frames")
    }

    private fun task(dir: File, start: String, end: String, cutting: Boolean) = DownloadTask(
        id = "clip-${System.nanoTime()}", url = "http://127.0.0.1/v.mp4", fileName = "v.mp4",
        destinationPath = dir.path, engineType = EngineType.MEDIA_STREAM, status = DownloadStatus.DOWNLOADING,
        clipStart = start, clipEnd = end, clipByCutting = cutting
    )

    private fun ytDlpSection(source: File, out: File, start: Double, end: Double) {
        run("-y", "-v", "error", "-ss", start.toString(), "-t", (end - start).toString(), "-i", source.path, "-c", "copy", "-f", "mp4", out.path)
        assertTrue(out.length() > 0L)
    }

    private fun run(vararg args: String): String {
        val p = ProcessBuilder(listOf(ffmpeg!!) + args).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor()
        return out
    }

    private fun frames(file: File): Int =
        Regex("""frame=\s*(\d+)""").findAll(run("-hide_banner", "-i", file.path, "-map", "0:v:0", "-f", "null", "-"))
            .last().groupValues[1].toInt()

    private fun psnr(clip: File, source: File, sourceFrame: Int): Double {
        val out = run(
            "-hide_banner", "-i", clip.path, "-i", source.path, "-filter_complex",
            "[0:v]select=eq(n\\,0),setpts=PTS-STARTPTS[a];[1:v]select=eq(n\\,$sourceFrame),setpts=PTS-STARTPTS[b];[a][b]psnr",
            "-frames:v", "1", "-f", "null", "-"
        )
        val value = Regex("""average:([0-9.]+|inf)""").find(out)?.groupValues?.get(1) ?: return 0.0
        return if (value == "inf") 999.0 else value.toDouble()
    }

    private fun makeSource(dir: File, name: String = "src.mp4"): File {
        val file = File(dir, name)
        run(
            "-hide_banner", "-y", "-f", "lavfi", "-i", "testsrc2=size=320x240:rate=$FPS:duration=30",
            "-f", "lavfi", "-i", "sine=frequency=440:duration=30", "-shortest",
            "-c:v", "libx264", "-g", "150", "-keyint_min", "150", "-sc_threshold", "0", "-pix_fmt", "yuv420p",
            "-c:a", "aac", "-movflags", "+faststart", file.path
        )
        assertEquals(900, frames(file))
        return file
    }

    private fun serve(file: File): HttpServer {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val bytes = file.readBytes()
            val range = ex.requestHeaders.getFirst("Range")?.removePrefix("bytes=")?.split('-')
            val from = range?.getOrNull(0)?.toLongOrNull() ?: 0L
            val to = range?.getOrNull(1)?.toLongOrNull()?.coerceAtMost(bytes.size - 1L) ?: (bytes.size - 1L)
            ex.responseHeaders.add("Content-Type", "video/mp4")
            ex.responseHeaders.add("Accept-Ranges", "bytes")
            val body = bytes.copyOfRange(from.toInt(), to.toInt() + 1)
            if (range != null) ex.responseHeaders.add("Content-Range", "bytes $from-$to/${bytes.size}")
            if (ex.requestMethod == "HEAD") {
                ex.responseHeaders.add("Content-Length", body.size.toString())
                ex.sendResponseHeaders(if (range != null) 206 else 200, -1)
            } else {
                ex.sendResponseHeaders(if (range != null) 206 else 200, body.size.toLong())
                runCatching { ex.responseBody.use { it.write(body) } }
            }
            ex.close()
        }
        server.executor = java.util.concurrent.Executors.newCachedThreadPool()
        server.start()
        return server
    }

    private fun isWindows() = System.getProperty("os.name").lowercase().contains("win")

    private fun workDir(): File = File(System.getProperty("java.io.tmpdir"), "fetchjet-clipcut-test-${System.nanoTime()}").apply { mkdirs() }

    private companion object {
        const val FPS = 30
    }
}
