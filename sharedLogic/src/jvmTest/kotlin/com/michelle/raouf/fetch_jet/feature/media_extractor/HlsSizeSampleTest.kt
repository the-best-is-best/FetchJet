package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.sun.net.httpserver.HttpServer
import com.michelle.raouf.fetch_jet.presentation.dashboard.measureStreamSizeWithRetry
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HlsSizeSampleTest {

    @Test
    fun retriesAnUnknownSizeOnlyOnceAndKeepsASuccessfulMeasurement() = runBlocking {
        var requests = 0
        val recovered = measureStreamSizeWithRetry { if (++requests == 1) -1L else 480_000L }
        assertEquals(480_000L, recovered)
        assertEquals(2, requests)
        requests = 0
        assertEquals(-1L, measureStreamSizeWithRetry {
            requests++
            -1L
        })
        assertEquals(2, requests)
        assertEquals(720_000L, measureStreamSizeWithRetry {
            requests++
            720_000L
        })
        assertEquals(3, requests)
    }

    @Test
    fun samplesAreSpreadOverTheWholeVideo() {
        assertEquals(listOf(0, 1, 2), HlsDownloader.sampleIndexes(3, 8))
        assertEquals(listOf(6, 18, 31, 43, 56, 68, 81, 93), HlsDownloader.sampleIndexes(100, 8))
        assertEquals(3_000L, HlsDownloader.scaledBytes(listOf(100L to 1.0, 200L to 1.0), 20.0))
    }

    @Test
    fun theSizeComesFromThePartsWithoutDownloadingThem() = runBlocking {
        val random = java.util.Random(7)
        val sizes = LongArray(300) { 20_000L + random.nextInt(30_000) }
        val sent = AtomicLong()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val name = exchange.requestURI.path.removePrefix("/")
            if (name == "v.m3u8") {
                val text = buildString {
                    append("#EXTM3U\n#EXT-X-TARGETDURATION:4\n")
                    sizes.indices.forEach { append("#EXTINF:4.0,\n$it.ts\n") }
                    append("#EXT-X-ENDLIST\n")
                }.toByteArray()
                exchange.sendResponseHeaders(200, text.size.toLong())
                exchange.responseBody.write(text)
            } else {
                val size = sizes[name.removeSuffix(".ts").toInt()]
                exchange.responseHeaders.add("Content-Range", "bytes 0-0/$size")
                exchange.sendResponseHeaders(206, 1)
                exchange.responseBody.write(0)
                sent.incrementAndGet()
            }
            exchange.close()
        }
        server.start()
        val client = HttpClient(OkHttp)
        try {
            val bytes = HlsDownloader.sampledBytes(client, "http://127.0.0.1:${server.address.port}/v.m3u8", emptyMap())
            val real = sizes.sum()
            assertTrue(abs(bytes - real) < real / 10, "sampled $bytes, real $real")
            assertEquals(32L, sent.get())
        } finally {
            client.close()
            server.stop(0)
        }
    }

    /** FETCHJET_HLS_SIZE_URL = a media playlist: compares the sample with every part's size (HEAD only). */
    @Test
    fun sampleAgainstEveryPartOfARealStream() = runBlocking {
        val url = System.getenv("FETCHJET_HLS_SIZE_URL") ?: return@runBlocking
        val client = HttpClient(OkHttp)
        try {
            val sampled = HlsDownloader.sampledBytes(client, url, emptyMap())
            val base = url.substringBeforeLast('/') + "/"
            var real = 0L
            val parts = java.net.URI(url).toURL().readText().lines().map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
            for (part in parts) {
                val link = java.net.URI(base).resolve(part).toURL()
                val connection = link.openConnection() as java.net.HttpURLConnection
                connection.requestMethod = "HEAD"
                real += connection.contentLengthLong
                connection.disconnect()
            }
            println("HLS size: parts=${parts.size} sampled=$sampled real=$real off=${(sampled - real) * 100.0 / real}%")
        } finally {
            client.close()
        }
    }
}
