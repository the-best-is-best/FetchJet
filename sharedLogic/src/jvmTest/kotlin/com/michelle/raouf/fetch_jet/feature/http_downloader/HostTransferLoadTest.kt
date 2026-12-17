package com.michelle.raouf.fetch_jet.feature.http_downloader

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HostTransferLoadTest {
    @Test
    fun twoDownloadsShareOneOrigin() = runBlocking {
        val executor = Executors.newFixedThreadPool(16)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 64)
        server.executor = executor
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val errors = AtomicInteger()
        val part = ByteArray(64 * 1024) { it.toByte() }
        server.createContext("/") { exchange ->
            val count = active.incrementAndGet()
            peak.updateAndGet { maxOf(it, count) }
            try {
                if (count > 4) {
                    errors.incrementAndGet()
                    exchange.sendResponseHeaders(503, -1)
                } else {
                    Thread.sleep(40)
                    exchange.sendResponseHeaders(200, part.size.toLong())
                    exchange.responseBody.write(part)
                }
            } finally {
                active.decrementAndGet()
                exchange.close()
            }
        }
        server.start()
        val url = "http://127.0.0.1:${server.address.port}/part"
        val hosts = HostTransfers { 0 }

        fun read(): ByteArray {
            val client = URI(url).toURL().openConnection() as HttpURLConnection
            client.connectTimeout = 2000
            client.readTimeout = 2000
            try {
                if (client.responseCode == 503) throw ServerBusyException("503", 100L)
                return client.inputStream.use { it.readBytes() }
            } finally {
                client.disconnect()
            }
        }

        suspend fun run(shared: Boolean) = coroutineScope {
            peak.set(0)
            errors.set(0)
            val started = System.nanoTime()
            val results = List(16) { worker ->
                async(Dispatchers.IO) {
                    val owner = worker % 2
                    var done = 0
                    while (done < 6) {
                        try {
                            val data = if (shared) hosts.transfer(url, owner, 8, true) { read() } else read()
                            assertTrue(data.contentEquals(part))
                            done++
                        } catch (_: ServerBusyException) {
                            delay(100)
                        }
                    }
                    done
                }
            }.awaitAll()
            val ms = (System.nanoTime() - started) / 1_000_000
            println("shared=$shared elapsedMs=$ms peak=${peak.get()} errors=${errors.get()} parts=${results.sum()}")
            assertEquals(96, results.sum())
            if (shared) {
                assertTrue(peak.get() <= 4)
                assertEquals(0, errors.get())
            }
        }
        try {
            withTimeout(20_000) {
                run(false)
                run(true)
            }
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }
}
