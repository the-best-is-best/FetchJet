package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.michelle.raouf.fetch_jet.utils.formatBytes
import com.michelle.raouf.fetch_jet.utils.formatTaskDetailsBytes
import com.michelle.raouf.fetch_jet.utils.formatTaskRowSize
import com.michelle.raouf.fetch_jet.utils.isEstimatedTaskTotal
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MediaProgressAndConcurrencyTest {
    private fun task(
        status: DownloadStatus,
        downloaded: Long,
        total: Long,
        approx: Long = 0L,
        clipStart: String? = null,
        clipEnd: String? = null,
        clipByCutting: Boolean = false
    ) = DownloadTask(
        id = "t1",
        url = "https://example.invalid/v.mp4",
        fileName = "v.mp4",
        destinationPath = "/d",
        engineType = EngineType.MEDIA_STREAM,
        status = status,
        downloadedBytes = downloaded,
        totalBytes = total,
        approximateTotalBytes = approx,
        clipStart = clipStart,
        clipEnd = clipEnd,
        clipByCutting = clipByCutting
    )

    @Test
    fun rowAndDetailsSizesNeverDuplicateCompletedTotal() {
        val completed = task(DownloadStatus.COMPLETED, downloaded = 10_485_760L, total = 10_485_760L)
        assertEquals(formatBytes(10_485_760L), formatTaskRowSize(completed))
        assertEquals(formatBytes(10_485_760L), formatTaskDetailsBytes(completed, "Unknown"))

        val unknownCompleted = task(DownloadStatus.COMPLETED, downloaded = 0L, total = 0L)
        assertEquals("", formatTaskRowSize(unknownCompleted))

        val active = task(DownloadStatus.DOWNLOADING, downloaded = 2_097_152L, total = 10_485_760L)
        assertTrue(formatTaskRowSize(active).contains(" / "))
        assertTrue(formatTaskDetailsBytes(active, "Unknown").contains(" / "))

        val clip = task(DownloadStatus.DOWNLOADING, downloaded = 1_048_576L, total = 5_242_880L, clipStart = "00:05", clipEnd = "00:25")
        assertTrue(isEstimatedTaskTotal(clip))
        assertTrue(formatTaskRowSize(clip).contains("~"))
        assertTrue(formatTaskDetailsBytes(clip, "Unknown").contains("~"))

        val unknownActive = task(DownloadStatus.DOWNLOADING, downloaded = 1_048_576L, total = 0L)
        assertTrue(formatTaskRowSize(unknownActive).contains(" / —"))
        assertTrue(formatTaskDetailsBytes(unknownActive, "Unknown").contains(" / Unknown"))
    }

    @Test
    fun postProcessTrackerClearsAfterBlockFinishes() = runBlocking {
        val events = mutableListOf<Pair<String, Float>>()
        val tracker = PostProcessTracker(destinationDir = "")
        tracker.onLine("[Merger] Merging formats into \"out.mp4\"")
        trackPostProcessing(tracker, { label, frac -> events.add(label to frac) }) {
            delay(650)
        }
        assertTrue(events.any { it.second != POST_PROCESS_CLEAR })
        assertEquals(POST_PROCESS_CLEAR, events.last().second)
    }

    @Test
    fun directMediaResolverParseIsStatelessAndMediaToolErrorsAreAtomic() {
        assertNull(DirectMediaResolver.parse("not json"))
        val valid = DirectMediaResolver.parse(
            """{"title":"Demo","duration":10,"protocol":"https","url":"https://example.invalid/v.mp4","ext":"mp4","vcodec":"avc1","acodec":"mp4a","height":720}"""
        )
        assertFalse(valid == null)
        MediaToolErrors.clear("/tmp/a")
        MediaToolErrors.record("/tmp/a", "ERROR: boom")
        assertEquals("ERROR: boom", MediaToolErrors.last("/tmp/a"))
        MediaToolErrors.clear("/tmp/a")
        assertNull(MediaToolErrors.last("/tmp/a"))
    }
}
