package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.michelle.raouf.fetch_jet.domain.model.RetainedSectionState
import com.michelle.raouf.fetch_jet.feature.media_extractor.MediaStreamDownloader.SectionAction
import com.michelle.raouf.fetch_jet.feature.video_cut.VideoCut
import com.michelle.raouf.fetch_jet.feature.video_cut.VideoCut.SectionBounds
import com.sun.net.httpserver.HttpServer
import com.tbib.kmp_localization.LocalizationManager
import java.io.File
import okio.Path.Companion.toPath
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings
import com.michelle.raouf.fetch_jet.core.settings.VideoPreference
import com.michelle.raouf.fetch_jet.feature.queue_manager.TaskCache
import com.michelle.raouf.fetch_jet.feature.queue_manager.toTask
import kotlinx.coroutines.runBlocking

class ClipSeekTest {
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

    private fun preference(mode: VideoPreference) {
        val home = System.setProperty("user.home", dir.absolutePath)
        try {
            BehaviorSettings.setVideoPreference(mode)
        } finally {
            System.setProperty("user.home", home)
        }
    }

    @Test fun aacEditListMustAgreeWithDecodedFirstPacket() {
        fun difference(offset: Int, first: Int, next: Int = 1024 - offset): Long {
            val track = VideoCut.ClipTimeline(1, 48000)
            track.readAudioHeader("#tb 1: 1/48000\n#codec_id 1: aac\n1,0,-$offset,1024,6\n1,0,$next,1024,6\n1,0," +
                (next + 1024) + ",1024,6", 1, 12012)
            assertTrue(track.advance(0, first.toLong()))
            repeat(468) { assertTrue(track.advance(first + it * 1024L, 1024)) }
            return track.naturalAudioDifferenceMs(10000)
        }
        assertEquals(4L, difference(64, 960))
        assertEquals(5L, difference(1024, 1024))
        assertEquals(0L, difference(64, 961))
        assertEquals(0L, difference(64, 960, 959))
        assertEquals(0L, difference(1025, 1024))
    }

    @Test fun originalWithBothAudioFamilies() = runBlocking {
        val previous = BehaviorSettings.videoPreference.value
        val video = File(dir, "v.mp4")
        val webm = File(dir, "v.webm")
        val audio = File(dir, "a.m4a")
        val opus = File(dir, "a.webm")
        val test = "testsrc2=size=96x64:rate=30:duration=12"
        ff("-v", "error", "-f", "lavfi", "-i", test, "-c:v", "libx264", "-g", "60", "-bf", "0",
            "-sc_threshold", "0", "-movflags", "+faststart", video.path)
        ff("-v", "error", "-f", "lavfi", "-i", test, "-c:v", "libvpx-vp9", "-deadline", "realtime",
            "-cpu-used", "8", "-g", "60", "-cues_to_front", "1", webm.path)
        val silence = "anullsrc=r=48000:cl=stereo:d=12"
        ff("-v", "error", "-f", "lavfi", "-i", silence, "-c:a", "aac", "-movflags", "+faststart", audio.path)
        ff("-v", "error", "-f", "lavfi", "-i", silence, "-c:a", "libopus", "-cues_to_front", "1", opus.path)
        val mpd = """<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT12S">
            <Period duration="PT12S">
            <AdaptationSet mimeType="video/mp4"><Representation id="137" codecs="avc1.64001f" width="96" height="64" bandwidth="120000"><BaseURL>v.mp4</BaseURL></Representation></AdaptationSet>
            <AdaptationSet mimeType="video/webm"><Representation id="313" codecs="vp9" width="96" height="64" bandwidth="120000"><BaseURL>v.webm</BaseURL></Representation></AdaptationSet>
            <AdaptationSet mimeType="audio/mp4"><Representation id="140" codecs="mp4a.40.2" bandwidth="96000"><BaseURL>a.m4a</BaseURL></Representation></AdaptationSet>
            <AdaptationSet mimeType="audio/webm"><Representation id="251" codecs="opus" bandwidth="128000"><BaseURL>a.webm</BaseURL></Representation></AdaptationSet>
            </Period></MPD>""".trimIndent().encodeToByteArray()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        val media = listOf(video, webm, audio, opus).associateBy { it.name }
        val host = server(pool) { ex ->
            val name = ex.requestURI.path.drop(1)
            val data = if (name == "test.mpd") mpd else media.getValue(name).readBytes()
            val from = ex.requestHeaders.getFirst("Range")?.substringAfter("bytes=")?.substringBefore('-')?.toIntOrNull()
            val pos = from ?: 0
            ex.responseHeaders.set("Content-Type", if (name == "test.mpd") "application/dash+xml" else "application/octet-stream")
            ex.responseHeaders.set("Accept-Ranges", "bytes")
            ex.responseHeaders.set("Content-Length", (data.size - pos).toString())
            if (from != null) ex.responseHeaders.set("Content-Range", "bytes $pos-" + data.lastIndex + "/" + data.size)
            ex.sendResponseHeaders(if (from == null) 200 else 206, if (ex.requestMethod == "HEAD") -1 else (data.size - pos).toLong())
            if (ex.requestMethod != "HEAD") ex.responseBody.write(data, pos, data.size - pos)
        }
        try {
            preference(VideoPreference.ORIGINAL)
            for ((name, id, clip) in listOf(Triple("part.mp4", "137", true), Triple("full.mp4", "137", false), Triple("full.webm", "313", false))) {
                val out = File(dir, "out-$name").apply { mkdir() }
                val engine = MediaStreamDownloader()
                val task = DownloadTask(id = dir.name + id + clip, url = host.origin + "/test.mpd", fileName = name,
                    destinationPath = out.path, engineType = EngineType.MEDIA_STREAM, status = DownloadStatus.QUEUED,
                    clipStart = if (clip) "2" else null, clipEnd = if (clip) "8" else null,
                    formatId = id, selectedClipFormat = name.substringAfterLast('.'))
                engine.enqueueTask(task)
                engine.executeMediaDownload(task.id)
                val result = engine.tasksState.value.getValue(task.id)
                assertEquals(DownloadStatus.COMPLETED, result.status, result.errorMessage)
                val file = File(out, name)
                val actual = probeClipContainer(file.absolutePath.toPath())
                val isMp4 = name.endsWith(".mp4")
                assertEquals(file.extension, actual.format)
                assertEquals(if (isMp4) listOf("h264", "aac") else listOf("vp9", "opus"), actual.codecs)
                val reference = hashes(if (isMp4) video else webm, "v", true)
                assertEquals(if (clip) reference.subList(60, 240) else reference, hashes(file, "v", true))
                if (!clip) assertEquals(hashes(if (isMp4) audio else opus, "a", true), hashes(file, "a", true))
            }
        } finally {
            host.stop(0)
            pool.shutdownNow()
            preference(previous)
        }
    }

    @Test fun webmBoundary() = matrix(true)
    @Test fun mp4Boundary() = matrix(false)
    @Test fun av1WithOpusPreservesSelection() = matrix(false, av1 = true)

    private fun hashes(file: File, track: String, copy: Boolean) =
        packetsOf(file, track, copy).map { it.second }

    private fun packetsOf(file: File, track: String, copy: Boolean): List<Pair<Long, String>> {
        val mode = if (copy) arrayOf("-c", "copy") else arrayOf("-fps_mode", "passthrough")
        return ff("-v", "error", "-xerror", "-i", file.path, "-map", "0:$track", *mode, "-f", "framehash", "-")
            .lineSequence().filter { it.startsWith("0,") }.map {
                val fields = it.split(',')
                fields[2].trim().toLong() to fields[5].trim()
            }.toList()
    }

    private fun matrix(webm: Boolean, av1: Boolean = false) = runBlocking {
        val ext = if (webm) "webm" else "mp4"
        val format = if (webm) "313" else if (av1) "399" else "137"
        val video = File(dir, "video.$ext")
        val opus = webm || av1
        val audio = File(dir, if (opus) "audio.webm" else "audio.m4a")
        val codec = if (webm) "vp9" else if (av1) "av01.0.08M.08" else "avc1.64001f"
        val audioFormat = if (opus) "webm" else "mp4"
        val ac = if (opus) "opus" else "mp4a.40.2"
        val order = if (webm) arrayOf("-cues_to_front", "1") else arrayOf("-movflags", "+faststart")
        val videoOptions = if (webm) arrayOf("-c:v", "libvpx-vp9", "-deadline", "realtime", "-cpu-used", "8")
            else if (av1) arrayOf("-c:v", "libaom-av1", "-usage", "realtime", "-cpu-used", "8", "-lag-in-frames", "0")
            else arrayOf("-c:v", "libx264", "-preset", "veryfast", "-sc_threshold", "0", "-bf", "0")
        val audioOptions = if (opus) arrayOf("-c:a", "libopus", "-vbr", "off") else arrayOf("-c:a", "aac")
        ff("-v", "error", "-f", "lavfi", "-i", "testsrc2=size=160x90:rate=30000/1001:duration=48",
            *videoOptions, "-g", "180", "-keyint_min", "180", "-b:v", "350k", *order, video.path)
        ff("-v", "error", "-f", "lavfi", "-i", "anullsrc=r=48000:cl=stereo:d=48",
            *audioOptions, "-b:a", "128k", *(if (opus) arrayOf("-cues_to_front", "1") else order), audio.path)
        val gap = File(dir, "gap.$ext")
        ff("-v", "error", "-f", "lavfi", "-i", "testsrc2=size=160x90:rate=30000/1001:duration=30",
            "-vf", "select='not(between(t,11.99,16.15))'", "-fps_mode", "passthrough",
            *videoOptions, "-g", "180", "-keyint_min", "180", "-b:v", "350k", *order, gap.path)
        val shifted = File(dir, "shifted.$ext")
        ff("-v", "error", "-ss", "6.006", "-i", video.path, "-c", "copy", *order, shifted.path)
        val reference = hashes(video, "v", false)
        val packets = hashes(video, "v", true)
        val samples = hashes(audio, "a", true)
        val mpd = """<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT48S">
            <Period duration="PT48S">
            <AdaptationSet mimeType="video/$ext"><Representation id="$format" codecs="$codec" width="160" height="90" bandwidth="350000"><BaseURL>video.$ext</BaseURL></Representation></AdaptationSet>
            <AdaptationSet mimeType="audio/$audioFormat"><Representation id="251" codecs="$ac" bandwidth="128000"><BaseURL>${audio.name}</BaseURL></Representation></AdaptationSet>
            </Period></MPD>""".trimIndent().encodeToByteArray()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        val log = ConcurrentLinkedQueue<String>()
        val sent = java.util.concurrent.atomic.AtomicLong()
        val sound = java.util.concurrent.atomic.AtomicLong()
        val scenario = java.util.concurrent.atomic.AtomicReference("")
        val manifests = java.util.concurrent.atomic.AtomicInteger()
        val previous = BehaviorSettings.videoPreference.value
        val host = server(pool) { ex ->
            val name = ex.requestURI.path.drop(1)
            val data = when (name) {
                "test.mpd" -> { manifests.incrementAndGet(); mpd }
                video.name -> when {
                    scenario.get() == "gap" -> gap.readBytes()
                    scenario.get() == "changed" && manifests.get() > 1 -> shifted.readBytes()
                    else -> video.readBytes()
                }
                audio.name -> audio.readBytes()
                else -> { ex.sendResponseHeaders(404, -1); return@server }
            }
            ex.responseHeaders.set("Content-Type", when (name) {
                "test.mpd" -> "application/dash+xml"
                video.name -> "video/$ext"
                else -> "audio/$audioFormat"
            })
            ex.responseHeaders.set("Accept-Ranges", "bytes")
            val range = ex.requestHeaders.getFirst("Range")?.removePrefix("bytes=")
            val start = range?.substringBefore('-')?.toIntOrNull() ?: 0
            val last = minOf(range?.substringAfter('-')?.toIntOrNull() ?: data.lastIndex, data.lastIndex)
            if (range != null) ex.responseHeaders.add("Content-Range", "bytes $start-$last/" + data.size)
            ex.sendResponseHeaders(if (range == null) 200 else 206, (last - start + 1).toLong())
            log.add("$name@$start")
            try {
                for (pos in start..last step 4096) {
                    val count = minOf(4096, last - pos + 1)
                    ex.responseBody.write(data, pos, count)
                    if (name == video.name) sent.addAndGet(count.toLong())
                    if (name == audio.name) sound.addAndGet(count.toLong())
                    if (name != "test.mpd") Thread.sleep(2)
                }
            } catch (_: java.io.IOException) { }
        }
        try {
            val cases = if (av1) listOf("av1" to 14000)
                else listOf("inter" to 14000, "zero" to 0, "sync" to 12012, "gap" to 12012, "changed" to 0)
            for ((mode, start) in cases) {
                val compatible = if (mode == "zero") webm else !opus
                preference(if (compatible) VideoPreference.COMPATIBLE else VideoPreference.EFFICIENT)
                assertEquals(compatible, playsWiderThan("avc1.64001f", "av01.0.08M.08"))
                assertEquals(!compatible, playsWiderThan("vp9", "avc1.64001f"))
                val full = videoWithAudioSelector(format)
                assertTrue(full.startsWith(if (compatible) "$format+bestaudio[ext=m4a]/" else "$format+bestaudio/"))
                assertTrue(full.endsWith("/" + anyUpToChosen(format)))
                scenario.set(mode)
                manifests.set(0)
                val out = File(dir, "out$mode").apply { mkdir() }
                val engine = MediaStreamDownloader()
                val task = DownloadTask(id = dir.name + mode, url = host.origin + "/test.mpd", fileName = "clip",
                    destinationPath = out.path, engineType = EngineType.MEDIA_STREAM, status = DownloadStatus.QUEUED,
                    clipStart = if (start == 0) "" else (start / 1000.0).toString(), clipEnd = (10 + start / 1000.0).toString(),
                    formatId = format, selectedClipFormat = ext)
                log.clear()
                sent.set(0)
                sound.set(0)
                engine.enqueueTask(task)
                engine.executeMediaDownload(task.id)
                val result = engine.tasksState.value.getValue(task.id)
                println("SEEK $ext $mode $start compatible=$compatible ${result.status} ${result.retainedSection} ${result.errorMessage} video=$sent/${video.length()} audio=$sound/${audio.length()} $log")
                val clip = File(out, "clip.$ext")
                // A discontinuity can be detected from the first partial range. Do not require
                // a second seek when the downloader already knows the requested frame is absent.
                val sourceLength = if (mode == "gap") gap.length() else video.length()
                assertTrue(sent.get() in 1 until sourceLength, "partial source read: $sent/$sourceLength")
                if (start > 0 && mode != "gap") assertTrue(log.any { it.startsWith(video.name) && !it.endsWith("@0") })
                if (mode == "gap" || (webm && start == 14000)) {
                    assertEquals(LocalizationManager.Strings.clipStartUnavailable, result.errorMessage)
                    assertEquals(null, result.retainedSection)
                    assertEquals(1, manifests.get())
                    assertEquals(0L, sound.get())
                    assertFalse(clip.exists())
                    assertEquals(DownloadStatus.ERROR, result.status)
                    assertFalse(com.michelle.raouf.fetch_jet.domain.model.DownloadErrorClassifier.canResumeFromRow(result))
                    continue
                }
                val firstSound = log.indexOfFirst { it.startsWith(audio.name) }
                assertTrue(firstSound > 0 && log.take(firstSound).count { it == video.name + "@0" } >= 2)
                if (mode == "changed") {
                    assertEquals(DownloadStatus.ERROR, result.status)
                    assertEquals(RetainedSectionState.MISSING_START, result.retainedSection)
                    assertEquals(null, engine.sectionRecovery(result))
                    assertFalse(clip.exists())
                    continue
                }
                if (!opus || mode == "zero") {
                    assertEquals(DownloadStatus.COMPLETED, result.status)
                    if (!webm && start != 14000) assertTrue(result.clipTimingDifferenceMs in 1L..21L)
                }
                if (webm && mode == "sync") {
                    assertEquals(DownloadStatus.PAUSED, result.status)
                    for (frame in listOf(359, 360)) {
                        val pending = result.copy(retainedSection = RetainedSectionState.UNVERIFIED,
                            retainedSectionIdentity = result.retainedSectionIdentity + ":" + reference[frame])
                        val restored = TaskCache.decode(TaskCache.encode(listOf(pending))).single().toTask(out.path)
                        assertEquals(pending.url, restored.url)
                        val restarted = MediaStreamDownloader()
                        restarted.enqueueTask(restored)
                        assertEquals(frame == 360, restarted.recoverSection(task.id, SectionAction.CHECK))
                        val checked = restarted.tasksState.value.getValue(task.id)
                        assertEquals(if (frame == 360) SectionAction.KEEP else null, restarted.sectionRecovery(checked)?.action)
                        assertFalse(clip.exists())
                    }
                }
                if (result.status == DownloadStatus.PAUSED) {
                    assertEquals(SectionAction.KEEP, engine.sectionRecovery(result)?.action)
                    assertTrue(engine.recoverSection(task.id, SectionAction.KEEP))
                }
                assertEquals(DownloadStatus.COMPLETED, engine.tasksState.value.getValue(task.id).status, result.errorMessage)
                val info = probeClipContainer(clip.absolutePath.toPath())
                assertEquals(ext, info.format)
                val codecs = if (webm) listOf("vp9", "opus") else if (av1) listOf("av1", "opus") else listOf("h264", "aac")
                assertEquals(codecs, info.codecs)
                val first = (start * 30 + 1000) / 1001
                val end = ((start + 10000) * 30 + 1000) / 1001
                val decoded = hashes(clip, "v", false)
                val compressed = hashes(clip, "v", true)
                println("FRAMES $ext $start ${decoded.size} ${decoded.first()} ${decoded.last()} packets=${compressed.size}")
                assertEquals(end - first, decoded.size)
                assertTrue(reference.subList(first, end) == decoded)
                assertTrue(compressed.takeLast(end - first) == packets.subList(first, end))
                var timing: VideoCut.SectionTiming? = null
                val bounds = VideoCut.sectionBounds(clip.path, start.toLong(), 10000L) { timing = it }
                val measured = checkNotNull(timing)
                println("TIMING $ext $start $bounds $measured")
                assertTrue(bounds == SectionBounds.MATCH || bounds == SectionBounds.BOUNDED)
                assertTrue(measured.firstMs in 0L..33L)
                assertTrue(measured.audioStartMs in 0L..21L)
                assertTrue(checkNotNull(measured.audioMs) in 9979L..10022L)
                assertTrue(measured.videoMs in 9966L..10034L)
                val audioPackets = packetsOf(clip, "a", true)
                val present = audioPackets.count { it.first >= 0L }
                println("AUDIO $codec $start packets=${audioPackets.size} present=$present first=${audioPackets.first().first}")
                if (av1) {
                    assertEquals(500, present)
                    assertTrue(audioPackets.first().first in -48960L..0L)
                    assertTrue(audioPackets.zipWithNext().all { (a, b) -> b.first - a.first == 960L })
                } else {
                    assertTrue(audioPackets.size in (if (opus) 499..502 else 468..471))
                }
                assertTrue(java.util.Collections.indexOfSubList(samples, audioPackets.map { it.second }) >= 0)
            }
        } finally {
            host.stop(0)
            pool.shutdownNow()
            preference(previous)
        }
    }
}
