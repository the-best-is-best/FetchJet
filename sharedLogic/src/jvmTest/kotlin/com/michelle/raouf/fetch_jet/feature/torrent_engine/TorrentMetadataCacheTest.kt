package com.michelle.raouf.fetch_jet.feature.torrent_engine

import com.michelle.raouf.fetch_jet.domain.model.TorrentFileEntry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean
import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TorrentMetadataCacheTest {
    private class FakeBackend(
        private val bytes: Int = 0,
        private val beforeFetch: suspend () -> Unit = {},
        private val progressProvider: () -> TorrentProgress? = { null },
        private val onPause: () -> Unit = {},
        private val onRemove: (Boolean) -> Unit = {},
    ) : TorrentBackend {
        override val isSupported = true
        val calls = ConcurrentHashMap<String, Int>()
        override fun engineStatus() = "test"
        override suspend fun installEngine() = Result.success(Unit)
        override suspend fun fetchMetadata(magnetUri: String?, torrentBytes: ByteArray?): TorrentMetadata {
            beforeFetch()
            val key = requireNotNull(magnetUri)
            calls.merge(key, 1, Int::plus)
            return TorrentMetadata("fixture", listOf(TorrentFileEntry(0, "fixture.bin", 1L)), 1L, key, if (bytes > 0) ByteArray(bytes) else "d4:infod4:name7:fixtureee".encodeToByteArray())
        }
        override suspend fun add(taskId: String, torrentBytes: ByteArray, savePath: String, selected: Set<Int>, priorities: Map<Int, Int>, disableUpload: Boolean, downloadLimitBytesPerSec: Long, uploadLimitBytesPerSec: Long) = Unit
        override fun pause(taskId: String) = onPause()
        override fun resume(taskId: String) = Unit
        override fun remove(taskId: String, deleteFiles: Boolean) = onRemove(deleteFiles)
        override fun setFileSelection(taskId: String, selected: Set<Int>, priorities: Map<Int, Int>) = Unit
        override fun setLimits(taskId: String, downloadBytesPerSec: Long, uploadBytesPerSec: Long) = Unit
        override fun progress(taskId: String): TorrentProgress? = progressProvider()
        override fun shutdown() = Unit
    }

    private fun magnet(i: Int) = "magnet:?xt=urn:btih:" + i.toString(16).padStart(40, '0')

    @Test fun recentlyUsedMetadataSurvivesAndOldEntriesAreEvicted() = runBlocking<Unit> {
        val backend = FakeBackend()
        val downloader = TorrentDownloader(backend = backend)
        suspend fun resolve(i: Int) = assertTrue(downloader.fetchAndParseTorrent(magnet(i)).isSuccess)
        resolve(0)
        for (i in 1..96) {
            resolve(i)
            resolve(0)
        }
        assertEquals(1, backend.calls[magnet(0)])
        resolve(1)
        assertEquals(2, backend.calls[magnet(1)], "old metadata must not remain in an unbounded map")
    }

    @Test fun byteBudgetEvictsLargeMetadataEvenBelowEntryLimit() = runBlocking<Unit> {
        val backend = FakeBackend(12 * 1024 * 1024)
        val downloader = TorrentDownloader(backend = backend)
        for (i in 0..2) assertTrue(downloader.fetchAndParseTorrent(magnet(i)).isSuccess)
        assertTrue(downloader.fetchAndParseTorrent(magnet(2)).isSuccess)
        assertEquals(1, backend.calls[magnet(2)])
        assertTrue(downloader.fetchAndParseTorrent(magnet(0)).isSuccess)
        assertEquals(2, backend.calls[magnet(0)])
    }

    @Test fun overlappingMetadataRequestsKeepCacheConsistent() = runBlocking<Unit> {
        val backend = FakeBackend()
        val downloader = TorrentDownloader(backend = backend)
        repeat(6) { batch ->
            (0 until 16).map { i ->
                async(Dispatchers.Default) {
                    assertTrue(downloader.fetchAndParseTorrent(magnet(batch * 16 + i)).isSuccess)
                }
            }.awaitAll()
        }
        assertTrue(downloader.fetchAndParseTorrent(magnet(95)).isSuccess)
        assertEquals(1, backend.calls[magnet(95)])
        assertTrue(downloader.fetchAndParseTorrent(magnet(0)).isSuccess)
        assertEquals(2, backend.calls[magnet(0)])
    }

    @Test fun pauseWaitsForCancelledRunnerBeforeReportingSuccess() = runBlocking<Unit> {
        val entered = CompletableDeferred<Unit>()
        val exited = CompletableDeferred<Unit>()
        val backend = FakeBackend(beforeFetch = {
            withContext(NonCancellable) {
                entered.complete(Unit)
                delay(350)
                exited.complete(Unit)
            }
        })
        val downloader = TorrentDownloader(backend = backend)
        val folder = Files.createTempDirectory("fetchjet-torrent-pause-")
        val task = DownloadTask(
            id = "torrent-pause-regression-" + System.nanoTime(),
            url = magnet(109), fileName = "fixture",
            destinationPath = folder.toString(), engineType = EngineType.BITTORRENT
        )
        try {
            assertTrue(downloader.start(task).isSuccess)
            withTimeout(5_000) { entered.await() }
            assertTrue(downloader.pause(task.id).isSuccess)
            assertTrue(exited.isCompleted, "pause returned while the previous runner still owned the task")
        } finally {
            withTimeout(5_000) { exited.await() }
            downloader.cancel(task.id)
            Files.deleteIfExists(folder)
        }
    }

    @Test fun timedOutStopDoesNotStartAnotherRunnerOrRemoveFiles() = runBlocking<Unit> {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val entries = AtomicInteger()
        val backend = FakeBackend(beforeFetch = {
            withContext(NonCancellable) {
                entries.incrementAndGet()
                entered.complete(Unit)
                release.await()
            }
        })
        val downloader = TorrentDownloader(backend = backend)
        val folder = Files.createTempDirectory("fetchjet-torrent-stop-")
        val task = DownloadTask(
            id = "torrent-stop-regression-" + System.nanoTime(),
            url = magnet(110), fileName = "fixture",
            destinationPath = folder.toString(), engineType = EngineType.BITTORRENT
        )
        try {
            assertTrue(downloader.start(task).isSuccess)
            withTimeout(5_000) { entered.await() }
            assertTrue(withTimeout(5_000) { downloader.cancel(task.id, deleteFiles = true) }.isFailure)
            assertTrue(downloader.getAllTasksFlow().value.containsKey(task.id))
            assertTrue(withTimeout(5_000) { downloader.start(task) }.isFailure)
            assertEquals(1, entries.get())
        } finally {
            release.complete(Unit)
            assertTrue(downloader.cancel(task.id).isSuccess)
            Files.deleteIfExists(folder)
        }
    }

    @Test fun completedTorrentStopsUploadingEvenWhenUploadWasAllowed() = runBlocking<Unit> {
        val paused = AtomicBoolean(false)
        val backend = FakeBackend(
            progressProvider = {
                TorrentProgress(
                    downloadedBytes = 1L, wantedBytes = 1L, downloadRate = 0L,
                    uploadRate = if (paused.get()) 0L else 900L, peers = if (paused.get()) 0 else 1, seeds = if (paused.get()) 0 else 1,
                    isFinished = true, isSeeding = !paused.get(), isPaused = paused.get(),
                    hasMetadata = true, fileProgress = listOf(1L), stateText = "fixture", error = null
                )
            },
            onPause = { paused.set(true) }
        )
        val downloader = TorrentDownloader(backend = backend)
        val folder = Files.createTempDirectory("fetchjet-torrent-completion-")
        val task = DownloadTask(
            id = "torrent-complete-regression-" + System.nanoTime(),
            url = magnet(111), fileName = "fixture",
            destinationPath = folder.toString(), engineType = EngineType.BITTORRENT,
            disableUpload = false
        )
        try {
            assertTrue(downloader.start(task).isSuccess)
            withTimeout(5_000) {
                while (downloader.getAllTasksFlow().value[task.id]?.status != DownloadStatus.COMPLETED) delay(10)
            }
            val completed = downloader.getAllTasksFlow().value.getValue(task.id)
            assertTrue(paused.get(), "backend must be paused before marking Completed")
            assertEquals(0L, completed.uploadSpeedBytesPerSec)
            assertEquals("Completed", completed.currentStepText)
        } finally {
            downloader.cancel(task.id)
            Files.deleteIfExists(folder)
        }
    }

    @Test fun completionWithoutConfirmedStopPreservesFilesAndFailsClosed() = runBlocking<Unit> {
        val removed = AtomicBoolean(false)
        val backend = FakeBackend(
            progressProvider = {
                TorrentProgress(
                    downloadedBytes = 1L, wantedBytes = 1L, downloadRate = 0L,
                    uploadRate = 900L, peers = 1, seeds = 1, isFinished = true,
                    isSeeding = true, isPaused = false, hasMetadata = true,
                    fileProgress = listOf(1L), stateText = "fixture", error = null
                )
            },
            onRemove = { deleteFiles ->
                assertTrue(!deleteFiles, "stopping sharing must keep the downloaded file")
                removed.set(true)
            }
        )
        val downloader = TorrentDownloader(backend = backend)
        val folder = Files.createTempDirectory("fetchjet-torrent-stop-timeout-")
        val task = DownloadTask(
            id = "torrent-stop-timeout-" + System.nanoTime(), url = magnet(112),
            fileName = "fixture", destinationPath = folder.toString(),
            engineType = EngineType.BITTORRENT, disableUpload = false
        )
        try {
            assertTrue(downloader.start(task).isSuccess)
            withTimeout(9_000) {
                while (downloader.getAllTasksFlow().value[task.id]?.status != DownloadStatus.ERROR) {
                    assertTrue(downloader.getAllTasksFlow().value[task.id]?.status != DownloadStatus.COMPLETED)
                    delay(20)
                }
            }
            assertTrue(removed.get())
            assertTrue(downloader.getAllTasksFlow().value.getValue(task.id).errorMessage.orEmpty().contains("could not be confirmed"))
        } finally {
            downloader.cancel(task.id)
            Files.deleteIfExists(folder)
        }
    }

    @Test fun completionWaitsForPeerDisconnectAndIgnoresLegacyRatio() = runBlocking<Unit> {
        val legacy = com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings
        val previousRatio = legacy.torrentStopRatio.value
        legacy.setTorrentStopRatio(5f)
        val finished = AtomicBoolean(false)
        val paused = AtomicBoolean(false)
        val disconnected = AtomicBoolean(false)
        val backend = FakeBackend(
            progressProvider = {
                TorrentProgress(
                    downloadedBytes = if (finished.get()) 1L else 0L, wantedBytes = 1L,
                    downloadRate = if (finished.get()) 0L else 100L,
                    uploadRate = if (disconnected.get()) 0L else 900L,
                    peers = if (disconnected.get()) 0 else 1, seeds = 0,
                    isFinished = finished.get(), isSeeding = finished.get() && !paused.get(),
                    isPaused = paused.get(), hasMetadata = true,
                    fileProgress = listOf(if (finished.get()) 1L else 0L),
                    stateText = "fixture", error = null
                )
            },
            onPause = { paused.set(true) }
        )
        val downloader = TorrentDownloader(backend = backend)
        val folder = Files.createTempDirectory("fetchjet-torrent-peer-disconnect-")
        val task = DownloadTask(
            id = "torrent-peer-disconnect-" + System.nanoTime(), url = magnet(113),
            fileName = "fixture", destinationPath = folder.toString(),
            engineType = EngineType.BITTORRENT, disableUpload = false
        )
        try {
            assertTrue(downloader.start(task).isSuccess)
            withTimeout(5_000) {
                while (downloader.getAllTasksFlow().value[task.id]?.status != DownloadStatus.DOWNLOADING) delay(10)
            }
            assertTrue(!paused.get(), "unfinished torrent must not be stopped")
            assertEquals(900L, downloader.getAllTasksFlow().value.getValue(task.id).uploadSpeedBytesPerSec)
            finished.set(true)
            withTimeout(5_000) { while (!paused.get()) delay(10) }
            delay(200)
            assertTrue(downloader.getAllTasksFlow().value.getValue(task.id).status != DownloadStatus.COMPLETED,
                "pause request alone is not proof that peers are disconnected")
            disconnected.set(true)
            withTimeout(5_000) {
                while (downloader.getAllTasksFlow().value[task.id]?.status != DownloadStatus.COMPLETED) delay(10)
            }
            assertEquals(0L, downloader.getAllTasksFlow().value.getValue(task.id).uploadSpeedBytesPerSec)
        } finally {
            legacy.setTorrentStopRatio(previousRatio)
            downloader.cancel(task.id)
            Files.deleteIfExists(folder)
        }
    }
}