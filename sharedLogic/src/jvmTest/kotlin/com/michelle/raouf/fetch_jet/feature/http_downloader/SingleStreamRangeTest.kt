package com.michelle.raouf.fetch_jet.feature.http_downloader

import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.io.path.createTempDirectory
import kotlin.test.*

class SingleStreamRangeTest {
    private enum class Fault { NONE, START, END, TOTAL, SHORT, LONG, FULL, NO_PROGRESS }

    @Test fun cappedResponsesContinueWithoutConsumingRetries() = exercise(Fault.NONE)
    @Test fun invalidStartDoesNotAdvance() = exercise(Fault.START)
    @Test fun invalidEndDoesNotAdvance() = exercise(Fault.END)
    @Test fun invalidTotalDoesNotAdvance() = exercise(Fault.TOTAL)
    @Test fun shortBodyDoesNotAdvance() = exercise(Fault.SHORT)
    @Test fun oversizedBodyDoesNotAdvance() = exercise(Fault.LONG)
    @Test fun emptyBodyDoesNotAdvance() = exercise(Fault.NO_PROGRESS)
    @Test fun wholeResponseRestartsInsteadOfAppending() = exercise(Fault.FULL)

    private fun exercise(fault: Fault) = runBlocking {
        val root = createTempDirectory("fj-capped-").toFile()
        val body = kotlin.random.Random(19).nextBytes(128 * 1024)
        val starts = CopyOnWriteArrayList<Int>()
        val calls = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            try {
                ex.responseHeaders.add("ETag", "\"stable\"")
                ex.responseHeaders.add("Content-Type", "application/octet-stream")
                ex.responseHeaders.add("Accept-Ranges", "bytes")
                val call = calls.getAndIncrement()
                if (call == 0) {
                    ex.sendResponseHeaders(200, body.size.toLong())
                    ex.responseBody.write(body)
                } else {
                    val start = ex.requestHeaders.getFirst("Range")?.removePrefix("bytes=")
                        ?.substringBefore('-')?.toInt() ?: 0
                    starts.add(start)
                    val end = minOf(start + 8191, body.lastIndex)
                    if (call == 2 && fault == Fault.FULL) {
                        ex.sendResponseHeaders(200, body.size.toLong())
                        ex.responseBody.write(body)
                    } else {
                        val bad = if (call == 2) fault else Fault.NONE
                        val first = if (bad == Fault.START) start + 1 else start
                        val last = if (bad == Fault.END) body.size else end
                        val total = if (bad == Fault.TOTAL) body.size + 1 else body.size
                        ex.responseHeaders.add("Content-Range", "bytes $first-$last/$total")
                        val count = when (bad) {
                            Fault.SHORT -> (end - start + 1) / 2
                            Fault.LONG -> end - start + 2
                            Fault.NO_PROGRESS -> 0
                            else -> end - start + 1
                        }
                        ex.sendResponseHeaders(206, if (bad in listOf(Fault.SHORT, Fault.LONG, Fault.NO_PROGRESS)) 0L else count.toLong())
                        if (count > 0) ex.responseBody.write(body, start, count)
                    }
                }
            } finally { ex.close() }
        }
        server.start()
        val engine = HttpChunkDownloader()
        val id = "capped-${System.nanoTime()}"
        try {
            val task = DownloadTask(id, "http://127.0.0.1:${server.address.port}/data",
                "capped.bin", root.path, EngineType.HTTP_DIRECT)
            engine.start(task).getOrThrow()
            val done = withTimeout(45_000) {
                engine.tasksState.first { it[id]?.status in listOf(DownloadStatus.ERROR, DownloadStatus.COMPLETED) }.getValue(id)
            }
            assertEquals(DownloadStatus.COMPLETED, done.status, done.errorMessage)
            val expected = (0 until body.size step 8192).toMutableList()
            if (fault == Fault.FULL) {
                assertEquals(listOf(0, 8192), starts.toList())
            } else {
                if (fault != Fault.NONE) expected.add(2, 8192)
                assertEquals(expected, starts.toList())
            }
            assertContentEquals(body, File(root, done.fileName).readBytes())
            assertEquals(body.size.toLong(), done.downloadedBytes)
        } finally {
            engine.cancel(id)
            server.stop(0)
            root.deleteRecursively()
        }
    }
}
