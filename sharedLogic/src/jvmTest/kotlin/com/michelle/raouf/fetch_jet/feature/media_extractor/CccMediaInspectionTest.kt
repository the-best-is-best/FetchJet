package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.michelle.raouf.fetch_jet.domain.model.MediaQualityEntry
import com.michelle.raouf.fetch_jet.domain.model.isAudioOnly
import com.michelle.raouf.fetch_jet.feature.queue_manager.DetectLinkTypeUseCase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class CccMediaInspectionTest {
    private val page = "https://media.ccc.de/v/sample"
    private val video = """{"mime_type":"video/mp4","height":1080,"language":"deu","recording_url":"https://cdn.media.ccc.de/1080.mp4"}"""
    private val webm = video.replace("video/mp4", "video/webm").replace(".mp4", ".webm")
    private val sd = video.replace("1080", "576")
    private val audio = """{"mime_type":"audio/opus","height":0,"language":"deu","recording_url":"https://cdn.media.ccc.de/de.opus"}"""
    private val mp3 = audio.replace("audio/opus", "audio/mpeg").replace(".opus", ".mp3")
    private fun json(rows: String) = """{"slug":"sample","title":"Recorded event","duration":120,"recordings":[$rows]}"""
    private val fallbackQuality = MediaQualityEntry(0, "Fallback", "https://example.org/file.mp4", "mp4")

    @Test fun primaryKeepsEveryContainerAndAudioWithoutFallback() = runBlocking<Unit> {
        var requests = 0
        val result = requireNotNull(inspectCccOrFallback(page, emptyMap(), {
            requests++
            assertEquals("https://api.media.ccc.de/public/events/sample", it)
            CccMetadata.Body(json("$video,$webm,$sd,$audio,$mp3,$video"))
        }) { fail("Unexpected fallback") })
        assertEquals(1, requests)
        assertEquals(5, result.size)
        assertEquals(5, result.map { it.formatId }.toSet().size)
        assertEquals(listOf("mp4", "webm", "mp4", "opus", "mp3"), result.map { it.format })
        assertEquals(2, result.count { it.isAudioOnly })
        assertEquals(1, result.count { it.isSelected })
        assertTrue(result.all { it.originalUrl == page && it.videoTitle == "Recorded event" && it.durationSeconds == 120L })
        assertTrue(result.all { "deu" in it.qualityLabel })
    }

    @Test fun fallbackOnlyOnceOnTechnicalFailureOrIncompleteQualities() = runBlocking<Unit> {
        val cases = listOf(
            CccMetadata.Retry,
            CccMetadata.Body("{}"),
            CccMetadata.Body(json("")),
            CccMetadata.Body(json(video + "," + webm.replace(".webm", ".invalid"))),
            CccMetadata.Body(json(video + "," + sd.replace("\"height\":576", "\"height\":0")))
        )
        for (metadata in cases) {
            var calls = 0
            val result = inspectCccOrFallback(page, emptyMap(), { metadata }) {
                calls++
                listOf(fallbackQuality)
            }
            assertEquals(1, calls)
            assertEquals(listOf(fallbackQuality), result)
        }
        var calls = 0
        assertEquals(emptyList(), inspectCccOrFallback(page, emptyMap(), { CccMetadata.Retry }) {
            calls++
            emptyList()
        })
        assertEquals(1, calls)
    }

    @Test fun deniedOrMismatchedResponsesNeverUseFallback() = runBlocking<Unit> {
        val refusals = listOf(301, 302, 401, 403, 404, 407, 429, 451, 511).map(::cccHttpFailure) +
            listOf(CccMetadata.Body(json(video).replace("\"sample\"", "\"other\"")),
                CccMetadata.Body("""{"error":"access denied"}"""))
        for (metadata in refusals) assertFailsWith<CccAccessRefused> {
            inspectCccOrFallback(page, emptyMap(), { metadata }) { fail("Denied fallback") }
        }
        assertEquals(CccMetadata.Retry, cccHttpFailure(500))
        assertEquals(CccMetadata.Retry, cccHttpFailure(408))
        assertFailsWith<IllegalStateException> {
            inspectCccOrFallback(page, emptyMap(), { throw IllegalStateException("Unclassified transport failure") }) {
                fail("Unknown transport error fallback")
            }
        }
    }

    @Test fun cancellationNeverFallsBack() = runBlocking<Unit> {
        assertFailsWith<CancellationException> {
            inspectCccOrFallback(page, emptyMap(), { throw CancellationException() }) { fail("Unexpected fallback") }
        }
        assertFailsWith<CancellationException> {
            inspectCccOrFallback(page, emptyMap(), { CccMetadata.Retry }) { throw CancellationException() }
        }
    }

    @Test fun unsupportedOrCapturedLinksKeepExistingRoute() = runBlocking<Unit> {
        for ((url, headers) in listOf(
            "https://www.youtube.com/watch?v=example" to emptyMap(),
            "https://media.ccc.de.invalid/v/sample" to emptyMap(),
            "https://media.ccc.de/c/conference" to emptyMap(),
            "$page?token=secret" to emptyMap(),
            page to mapOf("Cookie" to "session=test")
        )) assertNull(inspectCccOrFallback(url, headers, { fail("Unexpected request") }) { fail("Unexpected fallback") })
        assertEquals(EngineType.MEDIA_STREAM, DetectLinkTypeUseCase()(page))
        assertEquals(EngineType.HTTP_DIRECT, DetectLinkTypeUseCase()("https://cdn.media.ccc.de/a.mp4"))
    }

    @Test fun directDownloadRetainsTheExactChosenRecordingAndRejectsTampering() {
        val entries = cccQualities(page, json("$video,$webm,$audio"))
        for (quality in entries) {
            val task = DownloadTask("test", quality.directUrl, "event." + quality.format, "unused", EngineType.MEDIA_STREAM,
                formatId = quality.formatId, originalUrl = page)
            val stream = requireNotNull(cccDirectRecording(task)).streams.single()
            assertEquals(quality.directUrl, stream.url)
            assertEquals(quality.format, stream.ext)
            assertEquals(!quality.isAudioOnly, stream.hasVideo)
            assertTrue(stream.hasAudio)
            assertNull(cccDirectRecording(task.copy(url = "https://cdn.media.ccc.de/wrong.mp4")))
            assertNull(cccDirectRecording(task.copy(originalUrl = "https://other.example/a")))
            assertNull(cccDirectRecording(task.copy(requestHeaders = mapOf("Cookie" to "private"))))
        }
    }
}
