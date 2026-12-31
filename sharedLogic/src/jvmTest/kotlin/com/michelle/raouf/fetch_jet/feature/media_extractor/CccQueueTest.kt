package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.core.i18n.start.start
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.michelle.raouf.fetch_jet.feature.queue_manager.QueueManagerRepository
import com.michelle.raouf.fetch_jet.presentation.dashboard.DashboardUiState
import com.michelle.raouf.fetch_jet.presentation.dashboard.sameMediaVariant
import com.tbib.kmp_localization.LocalizationManager
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.*

class CccQueueTest {
    @Test
    fun cccRecordingVariantsKeepExactUrlsInQueueWithoutMediaTool() = runBlocking<Unit> {
        val home = createTempDirectory("fj-ccc-queue-").toFile()
        val oldHome = System.getProperty("user.home")
        System.setProperty("user.home", home.absolutePath)
        val dest = File(home, "Downloads").apply { mkdirs() }
        LocalizationManager.start()
        val repo = QueueManagerRepository()
        try {
            val url = "https://media.ccc.de/v/sample"
            assertTrue(DashboardUiState(inputUrl = url, isYtDlpInstalled = false).mediaInspectionAvailable)
            assertFalse(DashboardUiState(inputUrl = "https://example.org", isYtDlpInstalled = false).mediaInspectionAvailable)
            val variants = cccQualities(url, """
                {"slug":"sample","title":"Recorded event","duration":120,"recordings":[
                    {"mime_type":"video/mp4","height":1080,"recording_url":"https://cdn.media.ccc.de/1080.mp4"},
                    {"mime_type":"video/webm","height":1080,"recording_url":"https://cdn.media.ccc.de/1080.webm"},
                    {"mime_type":"audio/mpeg","language":"deu","recording_url":"https://cdn.media.ccc.de/a.mp3"},
                    {"mime_type":"audio/opus","language":"deu","recording_url":"https://cdn.media.ccc.de/a.opus"}
                ]}"""
            )
            val tasks = variants.map { q ->
                repo.enqueueTask(url, customDestinationPath = dest.absolutePath,
                    customFileName = "recorded-event." + q.format,
                    mediaQualities = variants.map { it.copy(isSelected = q.formatId == it.formatId) },
                    forcedEngineType = EngineType.MEDIA_STREAM,
                    scheduledAtMs = System.currentTimeMillis() + 3600000L, sortByType = false).getOrThrow()
            }
            assertEquals(4, tasks.size)
            for ((i, task) in tasks.withIndex()) {
                val quality = variants[i]
                assertEquals(quality.directUrl, task.url)
                assertEquals(quality.formatId, task.formatId)
                assertEquals(url, task.originalUrl)
                assertTrue(task.fileName.endsWith("." + quality.format))
                assertTrue(sameMediaVariant(task, quality, null, null))
                assertFalse(sameMediaVariant(task, variants[(i + 1) % variants.size], null, null))
                assertNotNull(cccDirectRecording(task))
            }
        } finally {
            repo.scope.cancel()
            (repo.httpEngine as? com.michelle.raouf.fetch_jet.feature.http_downloader.HttpChunkDownloader)?.scope?.cancel()
            System.setProperty("user.home", oldHome)
            home.deleteRecursively()
        }
    }
}
