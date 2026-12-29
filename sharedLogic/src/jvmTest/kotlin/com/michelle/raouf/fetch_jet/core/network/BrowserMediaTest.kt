package com.michelle.raouf.fetch_jet.core.network

import com.michelle.raouf.fetch_jet.core.i18n.start.start
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.michelle.raouf.fetch_jet.feature.queue_manager.QueueManagerRepository
import com.michelle.raouf.fetch_jet.presentation.dashboard.DashboardViewModel
import com.tbib.kmp_localization.LocalizationManager
import io.ktor.client.request.get
import io.ktor.client.request.header
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.*
import kotlin.io.path.createTempDirectory
import kotlin.test.*

class BrowserMediaTest {
    private val page = "https://site.invalid/view"
    private fun scan(vararg urls: String) = buildJsonObject {
        put("page", page)
        putJsonArray("items") {
            urls.forEach {
                addJsonObject {
                    put("url", it)
                    put("frame", "0")
                    put("framePage", page)
                    put("player", 1)
                    put("cookie", "never")
                    put("Authorization", "never")
                }
            }
        }
    }.toString()

    @Test fun rejectUnsafeOrAmbiguous() {
        val bad = scan("blob:https://site.invalid/unknown", "javascript:void(0)", "file:///v.mp4",
            "https://u:p@site.invalid/video.mp4", "http://site.invalid/v.mp4", "https://site.invalid/a.m4s",
            "https://site.invalid/segment-1.mp4", "https://site.invalid/a.ts", "https://site.invalid/no-type")
        val messages = "ar de en es fa fr hi id it ja ko pt ru tr zh".split(" ").map {
            val picker = BrowserMediaPicker(page, bad, it)
            assertTrue(picker.rows.isEmpty() && picker.incomplete)
            assertFalse(picker.submit(0, page, bad))
            picker.warning
        }
        assertEquals(15, messages.distinct().size)
        for (raw in listOf("bad", " ".repeat(262145), scan(*Array(97) { "https://site.invalid/a.mp4" }))) {
            assertTrue(BrowserMediaPicker(page, raw, "en").rows.isEmpty())
        }
    }

    @Test fun explicitOneShotWithoutAmbientCredentials() {
        val first = "https://cdn.invalid/a.mp4?key=one"
        val second = "https://cdn.invalid/a.mp4?key=two"
        val raw = scan(first, first + "#t=2", second)
        val picker = BrowserMediaPicker(page, JsonPrimitive(raw).toString(), "ar")
        val prior = ExternalDownloadBridge.onExternalRequest
        val sent = mutableListOf<ExternalDownloadRequest>()
        try {
            ExternalDownloadBridge.onExternalRequest = { sent.add(it) }
            assertEquals(2, picker.rows.size)
            assertTrue(picker.rows.none { "key" in it.source })
            assertFalse(picker.submit(-1, page, raw))
            assertFalse(picker.submit(1, page + "2", raw))
            assertFalse(picker.submit(1, page, scan(second, first)))
            assertTrue(sent.isEmpty())
            assertTrue(picker.submit(1, page, raw))
            assertFalse(picker.submit(0, page, raw))
            assertEquals(ExternalDownloadRequest(url = second, review = true, browserPage = page), sent.single())
            assertTrue(sent.single().toRequestHeaders().isEmpty())
        } finally {
            ExternalDownloadBridge.onExternalRequest = prior
        }
    }

    @Test fun noImplicitPageOrDeferredDispatch() {
        val raw = scan("blob:https://site.invalid/id")
        val picker = BrowserMediaPicker(page, raw, "en")
        val prior = ExternalDownloadBridge.onExternalRequest
        val sent = mutableListOf<ExternalDownloadRequest>()
        try {
            ExternalDownloadBridge.onExternalRequest = null
            assertFalse(picker.submitPage(page))
            ExternalDownloadBridge.onExternalRequest = { sent.add(it) }
            assertTrue(sent.isEmpty())
            assertFalse(picker.submit(0, page, raw))
            assertFalse(picker.submitPage(page + "#other"))
            assertTrue(sent.isEmpty())
            assertTrue(picker.submitPage(page))
            assertEquals(ExternalDownloadRequest(url = page, review = true, browserPage = page), sent.single())
        } finally {
            ExternalDownloadBridge.onExternalRequest = prior
        }
    }

    @Test fun credentialsStayWithTheAuthenticatedRequest() = kotlinx.coroutines.runBlocking {
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/video.webm") { exchange ->
            val accepted = exchange.requestHeaders.getFirst("Authorization") == "Bearer local-fixture"
            exchange.sendResponseHeaders(if (accepted) 200 else 401, -1)
            exchange.close()
        }
        server.start()
        val url = "http://127.0.0.1:" + server.address.port + "/video.webm"
        val client = createStreamHttpClient()
        try {
            val authorized = ExternalDownloadRequest(url, extraHeaders = mapOf("Authorization" to "Bearer local-fixture"))
            assertEquals(200, client.get(url) {
                authorized.toRequestHeaders().forEach { (key, value) -> header(key, value) }
            }.status.value)
            assertEquals(401, client.get(url).status.value)
        } finally {
            client.close()
            server.stop(0)
        }
    }

    @Test fun dashboardReceivesOnlySelectedMedia() {
        val captured = System.getenv("FJ_BR1_SCAN")?.let { java.io.File(it).readText() }
        val raw = captured ?: scan("https://site.invalid/via.webm", "https://site.invalid/live.m3u8", "https://site.invalid/stream.mpd")
        val current = Json.parseToJsonElement(raw).jsonObject.getValue("page").jsonPrimitive.content
        val old = System.getProperty("user.home")
        val home = createTempDirectory("br1").toFile()
        System.setProperty("user.home", home.absolutePath)
        val prior = ExternalDownloadBridge.onExternalRequest
        val batch = ExternalDownloadBridge.onExternalBatch
        LocalizationManager.start()
        val repo = QueueManagerRepository()
        val vm = DashboardViewModel(repo)
        try {
            for ((index, file) in listOf("via.webm","live.m3u8","stream.mpd").withIndex()) {
                val picker = BrowserMediaPicker(current, raw, "en")
                if (captured != null) {
                    assertEquals(listOf("WEBM","HLS","DASH","WEBM","WEBM"), picker.rows.map { it.format })
                    assertContains(picker.rows.first().details, "180p")
                    assertContains(picker.rows.first().details, " B")
                    assertContains(picker.rows.last().location, "0.1 / 1")
                    assertFalse(picker.submit(index, current, raw.replace("/child", "/changed")))
                    println("Local Chromium " + picker.rows[index].format + " " + picker.rows[index].details)
                }
                assertTrue(picker.submit(index, current, raw))
                val state = vm.uiState.value
                assertTrue(state.isAddDialogVisible)
                assertEquals(current.substringBeforeLast('/') + "/" + file, state.inputUrl)
                assertEquals(if (index == 0) EngineType.HTTP_DIRECT else EngineType.MEDIA_STREAM, state.detectedEngine)
                assertTrue(repo.allTasksFlow.value.isEmpty())
            }
        } finally {
            ExternalDownloadBridge.onExternalRequest = prior
            ExternalDownloadBridge.onExternalBatch = batch
            runCatching { vm.deviceSync.stop() }
            vm.scope.cancel()
            repo.scope.cancel()
            (repo.httpEngine as? com.michelle.raouf.fetch_jet.feature.http_downloader.HttpChunkDownloader)?.scope?.cancel()
            System.setProperty("user.home", old)
            home.deleteRecursively()
        }
    }
}
