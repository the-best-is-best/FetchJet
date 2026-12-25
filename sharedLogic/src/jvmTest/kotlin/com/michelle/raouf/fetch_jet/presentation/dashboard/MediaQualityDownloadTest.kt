package com.michelle.raouf.fetch_jet.presentation.dashboard

import com.michelle.raouf.fetch_jet.core.i18n.start.start
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.michelle.raouf.fetch_jet.domain.model.MediaQualityEntry
import com.michelle.raouf.fetch_jet.feature.queue_manager.QueueManagerRepository
import com.tbib.kmp_localization.LocalizationManager
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.*

class MediaQualityDownloadTest {
    @Test
    fun sameVideoDifferentQualityKeepsBothFiles() = runBlocking {
        val home = createTempDirectory("fj-quality-").toFile()
        val oldHome = System.getProperty("user.home")
        System.setProperty("user.home", home.absolutePath)
        val dest = File(home, "Downloads").apply { mkdirs() }
        LocalizationManager.start()
        val repo = QueueManagerRepository()
        val vm = DashboardViewModel(repo)
        val url = "https://example.invalid/watch?v=earth"
        val later = System.currentTimeMillis() + 3600000L
        val high = MediaQualityEntry(0, "4K (MP4)", url, "mp4", size = 5000000, formatId = "401", videoTitle = "Earth", durationSeconds = 120)
        val low = MediaQualityEntry(1, "720p (MP4)", url, "mp4", size = 1000000, formatId = "136", videoTitle = "Earth", durationSeconds = 120)
        try {
            val existing = repo.enqueueTask(url, customDestinationPath = dest.absolutePath, customFileName = "Earth.mp4", mediaQualities = listOf(high), forcedEngineType = EngineType.MEDIA_STREAM, scheduledAtMs = later, sortByType = false).getOrThrow()
            val oldFile = File(dest, existing.fileName).apply { writeText("existing high quality") }
            withTimeout(5000) { while (repo.visibleTasksFlow.value.none { it.id == existing.id }) delay(20) }
            vm._uiState.value = vm.uiState.value.copy(inputUrl = url, detectedEngine = EngineType.MEDIA_STREAM, destinationPath = dest.absolutePath, suggestedFileName = "Earth.mp4", inspectedMediaTitle = "Earth", inspectedMediaQualities = listOf(low), scheduleStartMs = later)
            vm.addDownload()
            assertNull(vm.uiState.value.duplicateTaskAlert, "different formatId is not a duplicate")
            assertNull(vm.uiState.value.fileConflictAlert, "different quality has its own default name")
            withTimeout(5000) { while (repo.allTasksFlow.value.none { it.formatId == "136" }) delay(20) }
            val added = repo.allTasksFlow.value.single { it.formatId == "136" }
            assertEquals("Earth (720p).mp4", added.fileName)
            assertEquals("existing high quality", oldFile.readText())
            assertTrue(repo.allTasksFlow.value.any { it.id == existing.id })
            vm._uiState.value = vm.uiState.value.copy(inputUrl = url, detectedEngine = EngineType.MEDIA_STREAM, destinationPath = dest.absolutePath, suggestedFileName = "Earth (720p).mp4", inspectedMediaTitle = "Earth", inspectedMediaQualities = listOf(low), scheduleStartMs = later)
            vm.addDownload()
            assertEquals(added.id, vm.uiState.value.duplicateTaskAlert?.id, "same format should still be detected")
        } finally {
            runCatching { vm.deviceSync.stop() }
            vm.scope.cancel()
            repo.scope.cancel()
            (repo.httpEngine as? com.michelle.raouf.fetch_jet.feature.http_downloader.HttpChunkDownloader)?.scope?.cancel()
            System.setProperty("user.home", oldHome)
            home.deleteRecursively()
        }
    }

    @Test
    fun sharedHlsSelectorDoesNotMakeDifferentStreamsDuplicates() {
        val old = com.michelle.raouf.fetch_jet.domain.model.DownloadTask(
            id = "old", url = "https://example.invalid/4k.m3u8", fileName = "Earth.mp4",
            destinationPath = "downloads", engineType = EngineType.MEDIA_STREAM, formatId = "fjhls"
        )
        val low = MediaQualityEntry(1, "720p (MP4)", "https://example.invalid/720.m3u8", "mp4", formatId = "fjhls")
        assertFalse(sameMediaVariant(old, low, null, null))
        assertTrue(sameMediaVariant(old, low.copy(directUrl = old.url), null, null))
        assertFalse(sameMediaVariant(old, low.copy(directUrl = old.url), "00:05:00", "00:06:00"))
    }
}