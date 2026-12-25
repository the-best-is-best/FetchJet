package com.michelle.raouf.fetch_jet.feature.http_downloader

import com.michelle.raouf.fetch_jet.core.filesystem.AllFilesAccess
import com.michelle.raouf.fetch_jet.core.filesystem.DownloadBudget
import com.michelle.raouf.fetch_jet.core.filesystem.StorageVolume
import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toOkioPath
import java.io.File
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlin.io.path.createTempDirectory
import kotlin.test.*

class HttpPublicationTest {
    private fun fixture(test: suspend (File) -> Unit) = runBlocking {
        val root = createTempDirectory("fj-local-").toFile()
        try { test(root) } finally { root.deleteRecursively() }
    }

    @Test fun storageBudgetCountsBothVolumesAndOtherJobs() {
        val cache = StorageVolume("cache", 100)
        val destination = StorageVolume("out", 99)
        val budget = DownloadBudget()
        assertFails { budget.reserve("a", cache, destination, 100, 50, false) }
        assertFails { budget.reserve("a", cache, cache, 100, 50, true) }
        budget.reserve("a", cache, cache, 100, 50, false)
        assertFails { budget.reserve("b", cache, cache, 51, 0, false) }
        budget.reserve("b", cache, cache, 50, 0, false)
        budget.release("b")
        budget.release("a")
        budget.reserve("c", cache, destination, 99, 98, true)
        budget.release("c")
        assertFails { budget.reserve("d", null, StorageVolume("fat", Long.MAX_VALUE, 0xffffffffL), 1L shl 32, 0, false) }
    }

    @Test fun stagedResumeRejectsChangedRangesAndHoles() = fixture { root ->
        val path = File(root, "blob").toOkioPath()
        val file = HttpRangeFile(path)
        val chunks = file.open(12, 3)
        for (chunk in chunks.reversed()) {
            val piece = ChunkLayout.Piece(chunk.chunkIndex, chunk.startByte, chunk.endByte, 4L)
            val writer = PartWriter(path, positionAt = chunk.startByte)
            repeat(4) { writer.array[it] = (chunk.startByte + it).toByte() }
            writer.added(4)
            writer.close()
            file.checkpoint(piece)
        }
        file.requireComplete(12)
        assertContentEquals(ByteArray(12) { it.toByte() }, File(root, "blob").readBytes())
        val (manifest, ranges) = exportRanges("$path.ranges")
        assertEquals("0 0 3\n1 4 7\n2 8 11", manifest.decodeToString())
        val received = java.io.ByteArrayOutputStream()
        for (range in ranges) range.send(3) { received.write(it) }
        assertContentEquals(ByteArray(12) { it.toByte() }, received.toByteArray())
        val changed = PartWriter(path, positionAt = 4)
        changed.array[0] = 42
        changed.added(1)
        changed.close()
        val restored = HttpRangeFile(path)
        assertEquals(listOf(4L, 0L, 4L), restored.open(12, 1).map { it.downloadedBytes })
        assertFails { restored.requireComplete(12) }
    }

    @Test fun mediaPieceReuseRequiresMatchingValidator() = fixture { root ->
        val body = kotlin.random.Random(41).nextBytes(2 * IO_BLOCK)
        var version = 1
        val gets = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val range = ex.requestHeaders.getFirst("Range").removePrefix("bytes=")
            val start = range.substringBefore('-').toInt()
            val end = range.substringAfter('-').toInt()
            val size = end - start + 1
            if (size != 1) gets.incrementAndGet()
            ex.responseHeaders.add("Content-Range", "bytes $start-$end/${body.size}")
            ex.responseHeaders.add("ETag", "\"$version\"")
            ex.sendResponseHeaders(206, size.toLong())
            ex.responseBody.use { it.write(body, start, size) }
        }
        server.start()
        val client = io.ktor.client.HttpClient()
        try {
            val output = File(root, "out")
            val fetcher = com.michelle.raouf.fetch_jet.core.network.PieceDownloader(client)
            suspend fun download() {
                fetcher.download({ "http://127.0.0.1:${server.address.port}/" }, emptyMap(),
                    File(root, "data").path, output.path, connections = 2) {}
                assertContentEquals(body, output.readBytes())
            }
            download()
            val first = gets.get()
            assertTrue(first >= 2)
            download()
            assertEquals(first, gets.get())
            version++
            body[0] = 45
            download()
            assertTrue(gets.get() > first)
            output.writeBytes(ByteArray(body.size))
            download()
        } finally {
            client.close()
            server.stop(0)
        }
    }

    @Test fun pauseCheckpointsFlushedOffsetsAndResumesWithOneWriter() = fixture { root ->
        val body = kotlin.random.Random(43).nextBytes(4 * IO_BLOCK)
        val gate = java.util.concurrent.CountDownLatch(1)
        val requests = java.util.concurrent.ConcurrentLinkedQueue<Int>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val pool = java.util.concurrent.Executors.newCachedThreadPool()
        server.executor = pool
        server.createContext("/") { ex ->
            try {
                val range = ex.requestHeaders.getFirst("Range")?.removePrefix("bytes=")
                val start = range?.substringBefore('-')?.toInt() ?: 0
                val end = range?.substringAfter('-')?.toIntOrNull() ?: body.lastIndex
                ex.responseHeaders.add("ETag", "\"stable\"")
                ex.responseHeaders.add("Accept-Ranges", "bytes")
                if (range != null) ex.responseHeaders.add("Content-Range", "bytes $start-$end/${body.size}")
                val size = end - start + 1
                ex.sendResponseHeaders(if (range != null) 206 else 200, size.toLong())
                if (range != null && size > 65536 && end < body.lastIndex) {
                    requests.add(start)
                    ex.responseBody.write(body, start, 65536)
                    ex.responseBody.flush()
                    gate.await(15, java.util.concurrent.TimeUnit.SECONDS)
                    ex.responseBody.write(body, start + 65536, size - 65536)
                } else ex.responseBody.write(body, start, size)
            } finally { ex.close() }
        }
        server.start()
        val engine = HttpChunkDownloader()
        val id = "checkpoint-${System.nanoTime()}"
        val task = DownloadTask(id, "http://127.0.0.1:${server.address.port}/data", "data.bin",
            root.path, EngineType.HTTP_DIRECT, maxConnections = 2)
        try {
            engine.start(task).getOrThrow()
            withTimeout(10000) {
                engine.tasksState.first { it[id]?.chunks?.firstOrNull()?.downloadedBytes == 65536L }
                engine.pause(id).getOrThrow()
            }
            val scratch = File(engine.pathResolver.getTempDirectory(), "task_$id")
            val data = File(scratch, "data.bin")
            val map = File(scratch, "data.bin.ranges")
            val before = map.readText()
            assertEquals(65536L, readRanges(data.toOkioPath(), body.size.toLong()).first().count)
            val info = File(scratch, "data.bin.identity")
            val saved = info.readText()
            info.writeText("broken")
            gate.countDown()
            engine.resume(id).getOrThrow()
            withTimeout(10000) { engine.tasksState.first { it[id]?.status == DownloadStatus.ERROR } }
            assertEquals(before, map.readText())
            info.writeText(saved)
            engine.resume(id).getOrThrow()
            engine.resume(id).getOrThrow()
            withTimeout(10000) { engine.tasksState.first { it[id]?.status == DownloadStatus.COMPLETED } }
            assertEquals(listOf(0, 65536), requests.toList())
            assertContentEquals(body, File(root, "data.bin").readBytes())
        } finally {
            gate.countDown()
            engine.cancel(id)
            server.stop(0)
            pool.shutdownNow()
        }
    }

    @Test fun rapidOverlappingStartPauseResumeCancelLeaveNoWriterAndFreshFileIsExact() = fixture { root ->
        val oldBytes = ByteArray(4 * IO_BLOCK) { 17 }
        val newBytes = ByteArray(4 * IO_BLOCK) { (it % 251).toByte() }
        val gate = java.util.concurrent.CountDownLatch(1)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val pool = java.util.concurrent.Executors.newCachedThreadPool()
        val oldBodyStarted = java.util.concurrent.CountDownLatch(1)
        server.executor = pool
        server.createContext("/") { ex ->
            try {
                val old = ex.requestURI.path == "/old"
                val bytes = if (old) oldBytes else newBytes
                val range = ex.requestHeaders.getFirst("Range")?.removePrefix("bytes=")
                val start = range?.substringBefore('-')?.toInt() ?: 0
                val end = range?.substringAfter('-')?.toIntOrNull() ?: bytes.lastIndex
                val count = end - start + 1
                ex.responseHeaders.add("ETag", if (old) "\"old\"" else "\"new\"")
                ex.responseHeaders.add("Accept-Ranges", "bytes")
                if (range != null) ex.responseHeaders.add("Content-Range", "bytes $start-$end/${bytes.size}")
                ex.sendResponseHeaders(if (range != null) 206 else 200, count.toLong())
                if (old && count > 65536) {
                    ex.responseBody.write(bytes, start, 65536)
                    ex.responseBody.flush()
                    oldBodyStarted.countDown()
                    gate.await(15, java.util.concurrent.TimeUnit.SECONDS)
                    ex.responseBody.write(bytes, start + 65536, count - 65536)
                } else ex.responseBody.write(bytes, start, count)
            } catch (_: java.io.IOException) {
            } finally { ex.close() }
        }
        server.start()
        val engine = HttpChunkDownloader()
        val id = "overlap-${System.nanoTime()}"
        val base = "http://127.0.0.1:${server.address.port}"
        val old = DownloadTask(id, "$base/old", "old.bin", root.path, EngineType.HTTP_DIRECT, maxConnections = 2)
        val scratch = File(engine.pathResolver.getTempDirectory(), "task_$id")
        try {
            engine.start(old).getOrThrow()
            assertTrue(oldBodyStarted.await(10, java.util.concurrent.TimeUnit.SECONDS))
            withTimeout(15000) {
                kotlinx.coroutines.coroutineScope {
                    val go = kotlinx.coroutines.CompletableDeferred<Unit>()
                    val ops = listOf<suspend () -> Unit>(
                        { engine.pause(id).getOrThrow() },
                        { engine.start(old).getOrThrow() },
                        { engine.resume(id) },
                        { engine.cancel(id).getOrThrow() }
                    )
                    val calls = ops.map { op -> async(kotlinx.coroutines.Dispatchers.Default) { go.await(); op() } }
                    go.complete(Unit)
                    calls.forEach { it.await() }
                }
                engine.cancel(id).getOrThrow()
            }
            assertFalse(engine.tasksState.value.containsKey(id))
            assertFalse(scratch.exists())
            gate.countDown()
            kotlinx.coroutines.delay(150)
            assertFalse(scratch.exists())
            assertFalse(File(root, "old.bin").exists())
            engine.start(old.copy(url = "$base/fresh", fileName = "fresh.bin")).getOrThrow()
            withTimeout(20000) {
                engine.tasksState.first { it[id]?.status == DownloadStatus.COMPLETED }
            }
            assertContentEquals(newBytes, File(root, "fresh.bin").readBytes())
            assertFalse(File(root, "old.bin").exists())
        } finally {
            gate.countDown()
            engine.cancel(id)
            server.stop(0)
            pool.shutdownNow()
        }
    }

    @Test fun cancellationFlushesLatestLegacySplitMapBeforeCompletion() = fixture { root ->
        val size = 8L * IO_BLOCK
        val cache = File(root, "legacy.bin")
        val output = File(root, "complete.bin")
        val engine = HttpChunkDownloader()
        val id = "legacy-flush-${System.nanoTime()}"
        val task = DownloadTask(id, "http://127.0.0.1/fixture", output.name, root.path,
            EngineType.HTTP_DIRECT, maxConnections = 2)
        val firstStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val splitStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        var splitMap = ""
        engine.enqueueTask(task)
        kotlinx.coroutines.coroutineScope {
            val runner = launch {
                engine.downloadParallelChunks(id, task.url, cache.path, output.path, size,
                    fetchPiece = { piece, path, _, layout ->
                        when (piece.index) {
                            0 -> {
                                File(path.toString()).writeBytes(ByteArray(65536) { 11 })
                                piece.downloaded = 65536L
                                firstStarted.complete(Unit)
                                kotlinx.coroutines.awaitCancellation()
                            }
                            1 -> {
                                firstStarted.await()
                                File(path.toString()).writeBytes(ByteArray(piece.length.toInt()) { 22 })
                                piece.downloaded = piece.length
                            }
                            else -> {
                                splitMap = layout.manifest()
                                splitStarted.complete(Unit)
                                kotlinx.coroutines.awaitCancellation()
                            }
                        }
                    })
            }
            try {
                withTimeout(10000) { splitStarted.await() }
                runner.cancelAndJoin()
                val map = File("${cache.path}.chunks")
                assertEquals(splitMap, map.readText())
                assertEquals(3, assertNotNull(ChunkLayout.fromManifest(map.readText(), size) {
                    File("${cache.path}.part$it").length()
                }).size)
                assertContentEquals(ByteArray(65536) { 11 }, File("${cache.path}.part0").readBytes())
                assertFalse(output.exists())
            } finally { runner.cancelAndJoin() }
        }
    }

    @Test fun restoredPausedNameAndScratchCannotBeStolenOrRenamed() = fixture { root ->
        val engine = HttpChunkDownloader()
        val base = "restored-name-${System.nanoTime()}"
        val wanted = "same.bin"
        val url = "http://127.0.0.1/fixture"
        val paused = DownloadTask("$base-paused", url, wanted, root.path, EngineType.HTTP_DIRECT)
            .copy(status = DownloadStatus.PAUSED)
        val other = paused.copy(id = "$base-other", status = DownloadStatus.QUEUED)
        val conflict = paused.copy(id = "$base-conflict")
        fun savedPart(task: DownloadTask, value: Byte): File {
            val folder = File(engine.pathResolver.getDownloadTempDirectory(task.id, task.destinationPath), "task_${task.id}")
            assertTrue(folder.mkdirs() || folder.isDirectory)
            return File(folder, "$wanted.part0").apply { writeBytes(ByteArray(8192) { value }) }
        }
        val old = savedPart(paused, 17)
        try {
            engine.enqueueTask(paused)
            engine.enqueueTask(other)
            assertEquals("same (1).bin", engine.claimFileName(other.id, wanted))
            assertEquals(wanted, engine.claimFileName(paused.id, wanted))
            assertEquals(wanted, engine.tasksState.value.getValue(paused.id).fileName)
            assertContentEquals(ByteArray(8192) { 17 }, old.readBytes())
            val competing = savedPart(conflict, 42)
            engine.enqueueTask(conflict)
            assertFailsWith<IllegalStateException> { engine.claimFileName(conflict.id, wanted) }
            assertContentEquals(ByteArray(8192) { 17 }, old.readBytes())
            assertContentEquals(ByteArray(8192) { 42 }, competing.readBytes())
            assertEquals(wanted, engine.tasksState.value.getValue(conflict.id).fileName)
            assertFalse(File(root, wanted).exists())
        } finally {
            for (id in listOf(conflict.id, other.id, paused.id)) engine.cancel(id)
        }
    }

    @Test fun liveRangeCheckpointIsDurableBeforeResponseFinishes() = fixture { root ->
        val body = kotlin.random.Random(72).nextBytes(8 * IO_BLOCK)
        val gate = java.util.concurrent.CountDownLatch(1)
        val sent = java.util.concurrent.CountDownLatch(1)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = java.util.concurrent.Executors.newCachedThreadPool()
        server.executor = executor
        server.createContext("/") { ex ->
            try {
                val range = ex.requestHeaders.getFirst("Range")?.removePrefix("bytes=")
                val start = range?.substringBefore('-')?.toInt() ?: 0
                val end = range?.substringAfter('-')?.toIntOrNull() ?: body.lastIndex
                val count = end - start + 1
                ex.responseHeaders.add("ETag", "\"live-v1\"")
                ex.responseHeaders.add("Accept-Ranges", "bytes")
                if (range != null) ex.responseHeaders.add("Content-Range", "bytes $start-$end/${body.size}")
                ex.sendResponseHeaders(if (range != null) 206 else 200, count.toLong())
                if (range != null && count > 3 * IO_BLOCK) {
                    ex.responseBody.write(body, start, 3 * IO_BLOCK)
                    ex.responseBody.flush()
                    sent.countDown()
                    gate.await(15, java.util.concurrent.TimeUnit.SECONDS)
                    ex.responseBody.write(body, start + 3 * IO_BLOCK, count - 3 * IO_BLOCK)
                } else ex.responseBody.write(body, start, count)
            } catch (_: java.io.IOException) {
            } finally { ex.close() }
        }
        server.start()
        val engine = HttpChunkDownloader()
        val id = "live-checkpoint-${System.nanoTime()}"
        val name = "live.bin"
        val task = DownloadTask(id, "http://127.0.0.1:${server.address.port}/data", name, root.path,
            EngineType.HTTP_DIRECT, maxConnections = 1)
        try {
            engine.start(task).getOrThrow()
            assertTrue(sent.await(10, java.util.concurrent.TimeUnit.SECONDS))
            val scratch = File(engine.pathResolver.getTempDirectory(), "task_$id")
            val data = File(scratch, name)
            val map = File(scratch, "$name.ranges")
            withTimeout(6000) {
                while (!map.isFile || runCatching { readRanges(data.toOkioPath(), body.size.toLong()).first().count }.getOrDefault(0L) < 2L * IO_BLOCK)
                    kotlinx.coroutines.delay(50)
            }
            assertEquals(DownloadStatus.DOWNLOADING, engine.tasksState.value.getValue(id).status)
            val saved = readRanges(data.toOkioPath(), body.size.toLong()).first()
            assertTrue(saved.count >= 2L * IO_BLOCK && saved.count < saved.end - saved.start + 1)
            assertEquals(saved.hash, rangeHash(data.toOkioPath(), saved.start, saved.count))
            assertTrue(data.readBytes().copyOf(saved.count.toInt()).contentEquals(body.copyOf(saved.count.toInt())))
            assertFalse(File(root, name).exists())
            gate.countDown()
            withTimeout(15000) { engine.tasksState.first { it[id]?.status == DownloadStatus.COMPLETED } }
            assertContentEquals(body, File(root, name).readBytes())
        } finally {
            gate.countDown()
            engine.cancel(id)
            server.stop(0)
            executor.shutdownNow()
        }
    }

    @Test fun oversizedRangeRollsBackLiveCheckpointBeforeRetry() = fixture { root ->
        val body = kotlin.random.Random(83).nextBytes(8 * IO_BLOCK)
        val badOnce = java.util.concurrent.atomic.AtomicBoolean(true)
        val starts = java.util.concurrent.ConcurrentLinkedQueue<Int>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            try {
                val range = ex.requestHeaders.getFirst("Range")?.removePrefix("bytes=")
                val start = range?.substringBefore('-')?.toInt() ?: 0
                val requestedEnd = range?.substringAfter('-')?.toIntOrNull() ?: body.lastIndex
                val bad = range != null && requestedEnd - start > 4 * IO_BLOCK &&
                    badOnce.compareAndSet(true, false)
                val end = if (bad) start + 4 * IO_BLOCK - 1 else requestedEnd
                val count = end - start + 1
                ex.responseHeaders.add("ETag", "\"stable-v1\"")
                ex.responseHeaders.add("Accept-Ranges", "bytes")
                if (range != null) ex.responseHeaders.add("Content-Range", "bytes $start-$end/${body.size}")
                if (range != null && requestedEnd > start) starts.add(start)
                ex.sendResponseHeaders(if (range != null) 206 else 200, (count + if (bad) 1 else 0).toLong())
                if (bad) ex.responseBody.write(ByteArray(count + 1) { 99 })
                else ex.responseBody.write(body, start, count)
            } catch (_: java.io.IOException) {
            } finally { ex.close() }
        }
        server.start()
        val engine = HttpChunkDownloader()
        val id = "rollback-checkpoint-${System.nanoTime()}"
        val name = "rollback.bin"
        val task = DownloadTask(id, "http://127.0.0.1:${server.address.port}/data", name, root.path,
            EngineType.HTTP_DIRECT, maxConnections = 1)
        try {
            engine.start(task).getOrThrow()
            withTimeout(20000) { engine.tasksState.first { it[id]?.status == DownloadStatus.COMPLETED } }
            assertFalse(badOnce.get())
            assertEquals(listOf(0, 0), starts.toList().take(2))
            assertContentEquals(body, File(root, name).readBytes())
        } finally {
            engine.cancel(id)
            server.stop(0)
        }
    }

    @Test fun actualEngineRetriesPlacementWithoutNetwork() = fixture { root ->
        val body = kotlin.random.Random(77).nextBytes(32 * IO_BLOCK + 5)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val calls = AtomicInteger()
        server.createContext("/") { ex ->
            calls.incrementAndGet()
            try {
                val range = ex.requestHeaders.getFirst("Range")?.removePrefix("bytes=")
                ex.responseHeaders.add("ETag", "\"stable\"")
                if (ex.requestURI.path == "/range") ex.responseHeaders.add("Accept-Ranges", "bytes")
                val start = range?.substringBefore('-')?.toInt() ?: 0
                val end = range?.substringAfter('-')?.toIntOrNull() ?: body.lastIndex
                if (range != null) ex.responseHeaders.add("Content-Range", "bytes $start-$end/${body.size}")
                ex.sendResponseHeaders(if (range != null) 206 else 200, (end - start + 1).toLong())
                ex.responseBody.use { it.write(body, start, end - start + 1) }
            } finally { ex.close() }
        }
        server.start()
        try {
            for (mode in listOf("single", "range")) {
                val blocked = File(root, "blocked-$mode").apply { writeText("old") }
                val engine = HttpChunkDownloader()
                val id = "fixture-$mode-${System.nanoTime()}"
                val url = "http://127.0.0.1:${server.address.port}/$mode"
                val task = DownloadTask(id, url, "$mode.bin", blocked.path, EngineType.HTTP_DIRECT, maxConnections = 3)
                suspend fun finished() = withTimeout(20000) {
                    engine.tasksState.first { it[id]?.status in listOf(DownloadStatus.ERROR, DownloadStatus.COMPLETED) }.getValue(id)
                }
                try {
                    engine.start(task).getOrThrow()
                    val failure = finished()
                    assertEquals(DownloadStatus.ERROR, failure.status)
                    val scratch = File(engine.pathResolver.getTempDirectory(), "task_$id")
                    assertTrue(File(scratch, "$mode.bin.assembled").isFile, failure.errorMessage)
                    assertEquals("old", blocked.readText())
                    if (mode == "range") {
                        assertTrue(File(scratch, "$mode.bin.ranges").isFile)
                        assertFalse(File(scratch, "$mode.bin.part0").exists())
                        assertTrue(scratch.listFiles()!!.sumOf { it.length() } <= body.size * 1.05)
                    }
                    val before = calls.get()
                    engine.setDestination(id, root.path)
                    engine.resume(id).getOrThrow()
                    val done = finished()
                    assertEquals(DownloadStatus.COMPLETED, done.status, done.errorMessage)
                    assertEquals(before, calls.get())
                    assertContentEquals(body, File(root, done.fileName).readBytes())
                } finally { engine.cancel(id) }
            }
        } finally { server.stop(0) }
    }

    @Test fun copyFallbackVerifiesBytesAndPreservesOldTargetOnCancellation() = fixture { dir ->
        val requiredDestination = System.getenv("FETCHJET_TEST_CROSS_VOLUME_DEST")?.takeIf { it.isNotBlank() }
        val output = createTempDirectory(File(requiredDestination ?: ".").toPath(), "fj-publication-").toFile()
        try {
            val bytes = kotlin.random.Random(165).nextBytes(2 * IO_BLOCK + 11)
            val from = File(dir, "data").apply { writeBytes(bytes) }
            val target = File(output, "target").apply { writeText("original") }
            if (java.nio.file.Files.getFileStore(from.toPath()) == java.nio.file.Files.getFileStore(target.toPath())) {
                assertNull(requiredDestination, "Configured cross-volume destination is on the same file store")
                println("Cross-volume path not exercised: configure FETCHJET_TEST_CROSS_VOLUME_DEST")
                return@fixture
            }
            println("Cross-volume fixture ${dir.toPath().root} -> ${output.absoluteFile.toPath().root}")
            assertFailsWith<CancellationException> {
                copyIntoPlace(from.toOkioPath(), target.toOkioPath()) { done, _ ->
                    if (done > 0L) throw CancellationException("paused")
                }
            }
            assertFails { copyIntoPlace(from.toOkioPath(), target.toOkioPath(), "incorrect") }
            assertEquals("original", target.readText())
            assertContentEquals(bytes, from.readBytes())
            assertEquals(listOf("target"), output.list()!!.toList())
            copyIntoPlace(from.toOkioPath(), target.toOkioPath())
            assertContentEquals(bytes, target.readBytes())
            assertContentEquals(bytes, from.readBytes())
        } finally { output.deleteRecursively() }
    }

    @Test fun interruptedCopyChecksOwnershipAndRecoversPublishedTarget() = fixture { root ->
        val source = File(root, "data").apply { writeText("verified") }.toOkioPath()
        val digest = localDigest(source)
        val dest = File(root, "destination").apply { mkdir() }
        val target = File(dest, "target").apply { writeText("old") }
        val other = File(dest, ".fetchjet-23.fjcopy").apply { writeText("ver") }
        val staged = File(dest, ".fetchjet--47.fjcopy").apply { writeText("ver") }
        val journal = DestinationCopy(source, target.toOkioPath(), digest)
        journal.record(staged.toOkioPath())
        assertFalse(DestinationCopy(source, other.toOkioPath(), digest).recover(8))
        assertTrue(staged.exists())
        staged.writeText("bad")
        assertFails { copyIntoPlace(source, target.toOkioPath(), digest) }
        assertEquals("bad", staged.readText())
        assertEquals("old", target.readText())
        staged.writeText("ver")
        assertFalse(DestinationCopy(source, target.toOkioPath(), digest).recover(8))
        assertFalse(staged.exists())
        assertEquals("ver", other.readText())
        target.writeText("verified")
        assertEquals(target.toOkioPath(), copyIntoPlace(source, target.toOkioPath(), digest))
        assertTrue(File(root, "data").exists())
        assertEquals("verified", target.readText())
    }

    @Test fun replacementAndProbeLeaveOtherFilesAlone() = fixture { dir ->
        val probe = File(dir, ".fetchjet-write-test").apply { writeText("mine") }
        assertTrue(AllFilesAccess.canWriteInto(dir.path))
        assertEquals("mine", probe.readText())
        val old = File(dir, "target").apply { writeText("old") }
        val other = File(dir, "target.fjcopy").apply { writeText("other") }
        val part = File(dir, "incoming")
        assertFails { copyIntoPlace(part.toOkioPath(), old.toOkioPath()) }
        assertEquals("old", old.readText())
        part.writeText("new")
        copyIntoPlace(part.toOkioPath(), old.toOkioPath())
        assertEquals("new", old.readText())
        assertEquals("other", other.readText())
    }

    @Test fun retryOnlyPublishesVerifiedBytes() = fixture { dir ->
        for (single in listOf(true, false)) {
            val cache = File(dir, "scratch").apply { mkdir() }
            val base = File(cache, "data")
            val file = if (single) File(cache, "data.part") else base
            file.writeText("hello")
            val blocked = File(dir, "blocked").apply { writeText("old") }
            val engine = HttpChunkDownloader()
            val task = DownloadTask("t", "https://fixture.invalid/data", "data", blocked.path, EngineType.HTTP_DIRECT)
            engine.enqueueTask(task)
            assertFails {
                engine.publishVerified("t", base.path, single, File(blocked, "data").toOkioPath(), 5, IntegrityResult(null, null))
            }
            assertEquals("hello", file.readText())
            assertEquals("old", blocked.readText())
            val retry = task.copy(destinationPath = dir.path)
            engine.enqueueTask(retry)
            file.writeText("wrong")
            assertFails { engine.retryPublication(retry, base.path) }
            file.writeText("hello")
            assertTrue(engine.retryPublication(retry, base.path))
            assertEquals("hello", File(dir, "data").readText())
            assertEquals(DownloadStatus.COMPLETED, engine.tasksState.value.getValue("t").status)
            assertFalse(cache.exists())
        }
    }

    @Test fun cancelledRepairRestoresEveryOriginalPartAndReassemblesExactly() = fixture { dir ->
        val first = File(dir, "repair.part0").apply { writeText("abcdefgh") }
        val second = File(dir, "repair.part1").apply { writeText("ijklmnop") }
        val pieces = listOf(ChunkLayout.Piece(0, 0, 7, 8), ChunkLayout.Piece(1, 8, 15, 8))
        val repaired = kotlinx.coroutines.CompletableDeferred<Unit>()
        val parts: (Int) -> okio.Path = { File(dir, "repair.part$it").toOkioPath() }
        kotlinx.coroutines.coroutineScope {
            val job = launch {
                refetchDamagedRanges(listOf(2L..3L, 10L..11L), pieces, parts) { piece ->
                    File(dir, "repair.part${piece.index}").writeText("bad")
                    piece.downloaded = 3L
                    repaired.complete(Unit)
                    kotlinx.coroutines.awaitCancellation()
                }
            }
            try {
                withTimeout(10000) { repaired.await() }
                assertTrue(File(dir, "repair.part0.bak").exists())
                assertTrue(File(dir, "repair.part1.bak").exists())
                job.cancelAndJoin()
            } finally { job.cancelAndJoin() }
        }
        assertEquals("abcdefgh", first.readText())
        assertEquals("ijklmnop", second.readText())
        assertTrue(pieces.all { it.isCompleted })
        assertFalse(File(dir, "repair.part0.bak").exists())
        assertFalse(File(dir, "repair.part1.bak").exists())
        val output = File(dir, "assembled.bin")
        assemblePieces(pieces, parts, output.toOkioPath())
        assertEquals("abcdefghijklmnop", output.readText())
        second.writeText("ij")
        assertFails { assemblePieces(pieces, parts, output.toOkioPath()) }
        assertEquals("abcdefgh", first.readText())
        assertEquals("ij", second.readText())
        assertTrue(output.length() < 16L)
        assertFalse(File(dir, "assembled.bin.assembled").exists())
    }

    @Test fun rejectsTruncationAndRestoresInterruptedRepair() = fixture { dir ->
        val part = File(dir, "a.part0").apply { writeText("short") }
        val pieces = listOf(ChunkLayout.Piece(0, 0, 5, 6))
        assertFails { assemblePieces(pieces, { part.toOkioPath() }, File(dir, "out").toOkioPath()) }
        part.writeText("abcdef")
        assertFailsWith<CancellationException> {
            refetchDamagedRanges(listOf(2L..3L), pieces, { part.toOkioPath() }) { throw CancellationException("pause") }
        }
        assertEquals("abcdef", part.readText())
        assertTrue(part.renameTo(File(dir, "a.part0.bak")))
        part.writeText("ab")
        restoreRepairBackups(File(dir, "a").path)
        assertEquals("abcdef", part.readText())
    }
}
