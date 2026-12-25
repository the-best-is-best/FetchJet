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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TorrentMetadataCacheTest {
    private class FakeBackend(private val bytes: Int = 0, private val beforeFetch: suspend () -> Unit = {}) : TorrentBackend {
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
        override fun pause(taskId: String) = Unit
        override fun resume(taskId: String) = Unit
        override fun remove(taskId: String, deleteFiles: Boolean) = Unit
        override fun setFileSelection(taskId: String, selected: Set<Int>, priorities: Map<Int, Int>) = Unit
        override fun setLimits(taskId: String, downloadBytesPerSec: Long, uploadBytesPerSec: Long) = Unit
        override fun progress(taskId: String): TorrentProgress? = null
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
}