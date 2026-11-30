package com.michelle.raouf.fetch_jet.feature.http_downloader

import com.michelle.raouf.fetch_jet.core.network.ExternalDownloadRequest
import com.michelle.raouf.fetch_jet.core.network.LinkSources
import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OriginalLinkTest {
    private lateinit var server: HttpServer
    private lateinit var dir: File
    private val body = Random(11).nextBytes(64 * 1024)
    private val asked = CopyOnWriteArrayList<Pair<String, String>>()
    private var newLink = "/signed-new"

    @BeforeTest
    fun start() {
        dir = File(System.getProperty("java.io.tmpdir"), "fj-source-test-${System.nanoTime()}").apply { mkdirs() }
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val path = ex.requestURI.path
            asked += path to (ex.requestHeaders.getFirst("Cookie") ?: "")
            try {
                when (path) {
                    "/page" -> {
                        ex.responseHeaders.add("Location", newLink)
                        ex.sendResponseHeaders(302, -1)
                    }
                    "/signed-new" -> {
                        ex.responseHeaders.add("Content-Type", "application/zip")
                        ex.sendResponseHeaders(200, body.size.toLong())
                        ex.responseBody.use { it.write(body) }
                    }
                    "/login" -> {
                        ex.responseHeaders.add("Content-Type", "text/html")
                        val page = "<html>sign in</html>".toByteArray()
                        ex.sendResponseHeaders(200, page.size.toLong())
                        ex.responseBody.use { it.write(page) }
                    }
                    else -> ex.sendResponseHeaders(403, -1)
                }
            } catch (_: Throwable) {
            } finally {
                ex.close()
            }
        }
        server.start()
    }

    @AfterTest
    fun stop() {
        server.stop(0)
        dir.deleteRecursively()
    }

    private fun link(path: String) = "http://127.0.0.1:${server.address.port}$path"

    private fun download(task: DownloadTask): DownloadTask = runBlocking {
        val engine = HttpChunkDownloader()
        engine.start(task).getOrThrow()
        withTimeout(30_000) {
            while (true) {
                val now = engine.tasksState.value.getValue(task.id)
                if (now.status == DownloadStatus.COMPLETED || now.status == DownloadStatus.ERROR) return@withTimeout now
                delay(50)
            }
            @Suppress("UNREACHABLE_CODE")
            error("unreachable")
        }
    }

    private fun task(source: String?, total: Long = 0L) = DownloadTask(
        id = "source-${System.nanoTime()}",
        url = link("/signed-old"),
        fileName = "file.zip",
        destinationPath = dir.absolutePath,
        engineType = EngineType.HTTP_DIRECT,
        totalBytes = total,
        requestHeaders = mapOf("Cookie" to "final=1"),
        sourceUrl = source,
        sourceCookie = if (source == null) null else "page=2"
    )

    @Test
    fun anExpiredLinkIsAskedAgainFromTheOneItCameFrom() {
        val done = download(task(link("/page")))
        assertEquals(DownloadStatus.COMPLETED, done.status, done.errorMessage)
        assertContentEquals(body, File(dir, "file.zip").readBytes())
        val original = asked.filter { it.first == "/page" }
        assertTrue(original.isNotEmpty())
        assertEquals(listOf("/page" to "page=2"), original, "the first link is asked once, with its own cookie")
        assertTrue(asked.filter { it.first == "/signed-old" }.all { it.second == "final=1" }, asked.toString())
    }

    @Test
    fun withoutTheOriginalTheDownloadFailsAsBefore() {
        val done = download(task(null))
        assertEquals(DownloadStatus.ERROR, done.status)
        assertTrue("403" in done.errorMessage.orEmpty(), done.errorMessage)
    }

    @Test
    fun aSignInPageFromTheOriginalIsNotTakenForTheFile() {
        newLink = "/login"
        val done = download(task(link("/page")))
        assertEquals(DownloadStatus.ERROR, done.status)
        assertTrue("403" in done.errorMessage.orEmpty(), done.errorMessage)
    }

    @Test
    fun aFileOfAnotherSizeIsNotMixedIn() {
        val done = download(task(link("/page"), total = body.size + 5L))
        assertEquals(DownloadStatus.ERROR, done.status)
        assertTrue("403" in done.errorMessage.orEmpty(), done.errorMessage)
    }

    @Test
    fun theLinkItCameFromIsRememberedForItsDownloadOnly() {
        LinkSources.remember(
            ExternalDownloadRequest(
                url = "https://cdn.test/f.zip?t=1", referer = "https://site.test/p", userAgent = "UA",
                sourceUrl = "https://site.test/get/7", sourceCookie = "s=1"
            )
        )
        assertEquals("https://site.test/get/7", LinkSources.of("https://cdn.test/f.zip?t=1")?.url)
        assertEquals("s=1", LinkSources.of("https://cdn.test/f.zip?t=1")?.cookie)
        assertNull(LinkSources.of("https://cdn.test/other.zip"))
        LinkSources.remember(ExternalDownloadRequest(url = "https://cdn.test/f.zip?t=1"))
        assertNull(LinkSources.of("https://cdn.test/f.zip?t=1"))
        LinkSources.remember(ExternalDownloadRequest(url = "https://a.test/x", sourceUrl = "ftp://a.test/x"))
        assertNull(LinkSources.of("https://a.test/x"))
    }
}
