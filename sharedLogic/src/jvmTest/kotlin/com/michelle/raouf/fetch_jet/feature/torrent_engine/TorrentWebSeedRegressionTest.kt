package com.michelle.raouf.fetch_jet.feature.torrent_engine

import com.sun.net.httpserver.HttpServer
import io.ktor.client.HttpClient
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toPath
import java.net.InetSocketAddress
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TorrentWebSeedRegressionTest {
    private val body = ByteArray(1024) { (it % 251).toByte() }

    private fun runCase(ktor: Boolean, status: Int, range: String?, valid: Boolean, expectedStart: Int) = runBlocking<Unit> {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val partial = if (status == 206) body.copyOfRange(expectedStart, body.size) else body
        server.createContext("/") { exchange ->
            range?.let { exchange.responseHeaders.add("Content-Range", it) }
            exchange.sendResponseHeaders(status, partial.size.toLong())
            exchange.responseBody.use { it.write(partial) }
        }
        server.start()
        val target = Files.createTempFile("fetchjet-webseed-regression-", ".bin")
        val initial = body.copyOfRange(0, 128)
        Files.write(target, initial)
        val progress = mutableListOf<Long>()
        val url = "http://127.0.0.1:${server.address.port}/"
        val client = if (ktor) HttpClient() else null
        try {
            val result = if (client != null) {
                streamUrlWithClient(client, url, target.toString().toPath(), "test", { 0L }, 128L) { got, _ -> progress += got }
            } else {
                streamUrlToFile(url, target.toString().toPath(), "test", { 0L }, 128L) { got, _ -> progress += got }
            }
            if (valid) {
                assertTrue(result.isSuccess, result.exceptionOrNull()?.message)
                assertContentEquals(body, Files.readAllBytes(target))
                assertEquals(body.size.toLong(), progress.lastOrNull(), "progress must represent actual file offset")
            } else {
                assertTrue(result.isFailure, "wrong Content-Range must not append")
                assertContentEquals(initial, Files.readAllBytes(target))
            }
        } finally {
            client?.close()
            server.stop(0)
            Files.deleteIfExists(target)
        }
    }

    @Test fun jvmRejectsWrongRange() = runCase(false, 206, "bytes 256-1023/1024", false, 256)
    @Test fun ktorRejectsWrongRange() = runCase(true, 206, "bytes 256-1023/1024", false, 256)
    @Test fun jvmRestartReportsActualOffset() = runCase(false, 200, null, true, 0)
    @Test fun ktorRestartReportsActualOffset() = runCase(true, 200, null, true, 0)
    @Test fun jvmResumeReportsActualOffset() = runCase(false, 206, "bytes 128-1023/1024", true, 128)
    @Test fun ktorResumeReportsActualOffset() = runCase(true, 206, "bytes 128-1023/1024", true, 128)
}