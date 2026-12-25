package com.michelle.raouf.fetch_jet.core.network

import com.michelle.raouf.fetch_jet.feature.media_extractor.ytDlpHeaderArgs
import com.michelle.raouf.fetch_jet.feature.queue_manager.TaskCache
import com.michelle.raouf.fetch_jet.feature.queue_manager.toPersisted
import com.michelle.raouf.fetch_jet.feature.queue_manager.toTask
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.sun.net.httpserver.HttpServer
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CapturedHeadersTest {
    private val sent = mapOf(
        "Authorization" to "Basic abc", "X-Token" to "t1", "Accept-Language" to "ar", "Origin" to "https://a.test",
        "Cookie" to "c=1", "Host" to "evil.test", "Range" to "bytes=0-1", "X-Client-Data" to "chrome",
        "X-FetchJet-Header-Scope" to "evil.test:443|Authorization", "X-Bad" to "a\r\nHost: evil", "Bad Name" to "x"
    )

    @Test
    fun onlyTheListedHeadersAreKeptAndScopedToTheLinksServer() {
        val kept = CapturedHeaders.scoped("https://A.test/file.zip", sent)
        assertEquals(setOf("Authorization", "X-Token", "Accept-Language", "Origin", CapturedHeaders.SCOPE), kept.keys)
        assertEquals("https://a.test:443|Authorization,X-Token,Accept-Language,Origin", kept[CapturedHeaders.SCOPE])
        assertTrue(CapturedHeaders.scoped("ftp://a.test/f", sent).isEmpty())
        assertTrue(CapturedHeaders.scoped("magnet:?xt=urn:btih:1", sent).isEmpty())
        assertEquals(mapOf("authorization" to "x"), CapturedHeaders.fromJson(mapOf("authorization" to "x", "x-n" to 5)))
    }

    @Test
    fun theRequestOfALinkCarriesThem() {
        val request = ExternalDownloadRequest("https://a.test/f", cookie = "c=1", extraHeaders = sent)
        val headers = request.toRequestHeaders()
        assertEquals("c=1", headers["Cookie"])
        assertEquals("Basic abc", headers["Authorization"])
        assertNull(headers["Host"])
    }

    @Test
    fun ytDlpGetsNoneOfThem() {
        val headers = ExternalDownloadRequest("https://a.test/f", referer = "https://a.test/", extraHeaders = sent).toRequestHeaders()
        assertEquals(listOf("--add-headers", "Referer:https://a.test/"), ytDlpHeaderArgs(headers, "https://a.test/f"))
    }

    @Test
    fun theyAreSavedSealedAndComeBack() {
        val headers = ExternalDownloadRequest("https://a.test/f", extraHeaders = mapOf("Authorization" to "Basic abc", "X-Token" to "t1")).toRequestHeaders()
        val task = DownloadTask(
            id = "1", url = "https://a.test/f", fileName = "f", destinationPath = "/tmp",
            engineType = EngineType.HTTP_DIRECT, requestHeaders = headers
        )
        val saved = task.toPersisted()
        assertTrue(saved.hdrExtra.startsWith("fjenc1:"), saved.hdrExtra.take(10))
        val text = TaskCache.encode(listOf(task))
        assertFalse("Basic abc" in text)
        assertFalse("\"t1\"" in text)
        assertEquals(headers, TaskCache.decode(text).single().toTask("/tmp").requestHeaders)
    }

    @Test
    fun aRedirectToAnotherServerLosesThem() = runBlocking {
        val seen = CopyOnWriteArrayList<Pair<String, Map<String, String?>>>()
        fun server(name: String, redirect: () -> String?) = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                val h = exchange.requestHeaders
                seen += (name + exchange.requestURI.path) to listOf("Authorization", "X-Token", "Accept", CapturedHeaders.SCOPE)
                    .associateWith { h.getFirst(it) }
                val to = redirect().takeIf { exchange.requestURI.path == "/go" }
                if (to != null) {
                    exchange.responseHeaders.add("Location", to)
                    exchange.sendResponseHeaders(302, -1)
                } else {
                    exchange.sendResponseHeaders(200, 2)
                    exchange.responseBody.write("ok".toByteArray())
                }
                exchange.close()
            }
            start()
        }
        val other = server("other") { null }
        val first = server("first") { "http://127.0.0.1:${other.address.port}/end" }
        val same = server("same") { "/end" }
        val stream = createStreamHttpClient()
        val plain = HttpClient { useNetworkSettings() }
        try {
            for (client in listOf(plain, stream)) {
                for (start in listOf(first, same)) {
                    seen.clear()
                    val url = "http://127.0.0.1:${start.address.port}/go"
                    val headers = CapturedHeaders.scoped(url, mapOf("Authorization" to "Basic abc", "X-Token" to "t1"))
                    assertEquals("ok", client.get(url) { headers.forEach { (k, v) -> header(k, v) } }.bodyAsText())
                    assertEquals(2, seen.size, seen.toString())
                    assertEquals("Basic abc", seen[0].second["Authorization"])
                    assertEquals("t1", seen[0].second["X-Token"])
                    assertTrue(seen.all { it.second[CapturedHeaders.SCOPE] == null }, seen.toString())
                    if (start === first) {
                        assertNull(seen[1].second["Authorization"], seen.toString())
                        assertNull(seen[1].second["X-Token"], seen.toString())
                    } else {
                        assertEquals("t1", seen[1].second["X-Token"], seen.toString())
                    }
                }
                seen.clear()
                val elsewhere = CapturedHeaders.scoped("https://a.test/f", mapOf("X-Token" to "t1"))
                client.get("http://127.0.0.1:${other.address.port}/end") { elsewhere.forEach { (k, v) -> header(k, v) } }
                assertNull(seen.single().second["X-Token"], seen.toString())
                // No TLS connection is made: simulate headers captured on HTTPS and
                // send a request to our controlled HTTP receiver on the same port.
                seen.clear()
                val httpsScope = CapturedHeaders.scoped("https://127.0.0.1:${other.address.port}/end",
                    mapOf("Authorization" to "Basic synthetic", "X-Token" to "synthetic"))
                client.get("http://127.0.0.1:${other.address.port}/end") {
                    httpsScope.forEach { (k, v) -> header(k, v) }
                }.bodyAsText()
                assertNull(seen.single().second["Authorization"], "HTTPS-scoped authorization leaked to HTTP")
                assertNull(seen.single().second["X-Token"], "HTTPS-scoped token leaked to HTTP")
                seen.clear()
                val legacy = mapOf("Authorization" to "Basic synthetic",
                    CapturedHeaders.SCOPE to "127.0.0.1:${other.address.port}|Authorization")
                client.get("http://127.0.0.1:${other.address.port}/end") {
                    legacy.forEach { (k, v) -> header(k, v) }
                }.bodyAsText()
                assertNull(seen.single().second["Authorization"], "Legacy authority-only scope must fail closed")
            }
        } finally {
            plain.close(); stream.close()
            listOf(first, other, same).forEach { it.stop(0) }
        }
    }
}
