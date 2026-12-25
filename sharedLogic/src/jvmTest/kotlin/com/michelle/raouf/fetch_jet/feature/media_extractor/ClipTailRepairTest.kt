package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.feature.http_downloader.localDigest
import com.michelle.raouf.fetch_jet.feature.video_cut.VideoCut
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toPath
import org.junit.Assume
import java.io.File
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ClipTailRepairTest {
    private val header = """#format: frame checksums
#hash: SHA256
#tb 0: 1/30000
#media_type 0: video
#codec_id 0: h264
#tb 1: 1/44100
#media_type 1: audio
#codec_id 1: aac
"""
    private fun row(track: Int, dts: Long, pts: Long, hash: Char = 'a') =
        "$track,$dts,$pts,1001,123,${hash.toString().repeat(64)}\n"
    private val v1 = row(0, -1001, 992)
    private val v2 = row(0, 0, 1993)
    private val v3 = row(0, 1001, 2994)
    private val tail = row(0, 2002, 3995)
    private val audio = row(1, 0, 0, 'b')
    private fun read(rows: String) = checkNotNull(ClipPacketReport.parse(header + rows))

    @Test
    fun onlySingleOutOfRangeSuffixCanBeRemoved() {
        val before = read(v1 + v2 + v3 + tail + audio)
        val after = read(v1 + v2 + v3 + audio)
        assertEquals(3600L, before.terminalCutoff(120))
        assertTrue(before.matchesTrimmed(after, 120))
        assertNull(before.terminalCutoff(140))
        assertNull(read(v1 + tail + v2 + v3 + audio).terminalCutoff(120))
        assertNull(read(v1 + v2 + v3 + tail + row(0, 3003, 4996) + audio).terminalCutoff(120))
        assertFalse(before.matchesTrimmed(read(v1 + v2 + v3 + row(1, 0, 0, 'c')), 120))
        assertFalse(before.matchesTrimmed(read(v1 + v2 + row(0, 1001, 2994, 'c') + audio), 120))
        assertFalse(before.matchesTrimmed(read(v1 + v2 + row(0, 1001, 2995) + audio), 120))
        assertNull(ClipPacketReport.parse(header + v1 + v3 + audio))
    }

    @Test
    fun realCopyOnlyRepairPreservesSourceAndRejectsMissingFrames() = runBlocking {
        val ffmpeg = getExistingFfmpegBinary()
        Assume.assumeTrue("ffmpeg binary required", ffmpeg != null)
        val dir = java.nio.file.Files.createTempDirectory("fetchjet-tail-test").toFile()
        try {
            fun run(vararg args: String) {
                val process = ProcessBuilder(listOf(ffmpeg!!.absolutePath, "-v", "error") + args)
                    .redirectErrorStream(true).start()
                val logs = process.inputStream.bufferedReader().readText()
                assertEquals(0, process.waitFor(), logs)
            }
            val source = File(dir, "source.mp4")
            run("-f", "lavfi", "-i", "testsrc2=size=96x64:rate=30000/1001:duration=4",
                "-an", "-c:v", "libx264", "-g", "1", "-bf", "0", source.path)
            val clip = File(dir, "clip.mp4")
            run("-ss", "1.0", "-noaccurate_seek", "-i", source.path, "-t", "1.035", "-map", "0:v", "-c", "copy", clip.path)
            val input = clip.path.toPath()
            val original = localDigest(input)
            val output = File(File(dir, "repair").apply { mkdir() }, clip.name).path.toPath()
            assertEquals(VideoCut.SectionBounds.INVALID, VideoCut.sectionBounds(input.toString(), 1000, 1000))
            val proof = assertNotNull(repairClipTail(input, output, 1000, 1000))
            assertEquals(original, proof.sourceDigest)
            assertEquals(original, localDigest(input))
            assertEquals(30L, proof.timing.frames)
            assertEquals(VideoCut.SectionBounds.MATCH, VideoCut.sectionBounds(output.toString(), 1000, 1000))
            val missing = File(dir, "missing.mp4")
            run("-ss", "1.0", "-noaccurate_seek", "-i", source.path, "-t", "0.7", "-map", "0:v", "-c", "copy", missing.path)
            val rejected = File(File(dir, "reject").apply { mkdir() }, missing.name)
            assertNull(repairClipTail(missing.path.toPath(), rejected.path.toPath(), 1000, 1000))
            assertFalse(rejected.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

}
