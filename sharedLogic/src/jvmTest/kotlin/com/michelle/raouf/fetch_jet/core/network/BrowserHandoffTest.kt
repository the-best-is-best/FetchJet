package com.michelle.raouf.fetch_jet.core.network

import com.michelle.raouf.fetch_jet.core.i18n.start.start
import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.feature.http_downloader.HttpChunkDownloader
import com.michelle.raouf.fetch_jet.feature.queue_manager.QueueManagerRepository
import com.michelle.raouf.fetch_jet.presentation.dashboard.DashboardUiEvent
import com.michelle.raouf.fetch_jet.presentation.dashboard.DashboardViewModel
import com.sun.net.httpserver.HttpServer
import com.tbib.kmp_localization.LocalizationManager
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createTempDirectory
import kotlin.test.*

class BrowserHandoffTest {
    private val fixtures = System.getenv("FJ_BR2_DIR")?.let { File(it) }
    private val root = createTempDirectory("br2").toFile()
    private val old = System.getProperty("user.home")
    private val prior = ExternalDownloadBridge.onExternalRequest
    private val batch = ExternalDownloadBridge.onExternalBatch
    private lateinit var repo: QueueManagerRepository
    private lateinit var vm: DashboardViewModel
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val page = "http://127.0.0.1:" + server.address.port + "/"
    private val ranges = CopyOnWriteArrayList<String>()
    private val body = fixtures?.resolve("fixtures/resume.webm")?.readBytes() ?: kotlin.random.Random(98).nextBytes(1280000)

    private val alternate = fixtures?.resolve("fixtures/alternate.webm")?.readBytes() ?: body.reversedArray()

    @BeforeTest fun setup() {
        System.setProperty("user.home", root.absolutePath)
        LocalizationManager.start()
        server.createContext("/") { ex ->
            try {
                val key = ex.requestURI.query.orEmpty()
                val body = if (key == "token=changed") alternate else this.body
                val range = ex.requestHeaders.getFirst("Range")
                ranges.add(key + " " + range)
                if (key == "token=expired") {
                    ex.sendResponseHeaders(403, -1)
                } else {
                    val start = range?.substringAfter("=")?.substringBefore("-")?.toIntOrNull() ?: 0
                    val end = range?.substringAfter("-")?.toIntOrNull()?.coerceAtMost(body.lastIndex) ?: body.lastIndex
                    ex.responseHeaders.add("ETag", if (key == "token=changed") "\"v2\"" else "\"v1\"")
                    ex.responseHeaders.add("Accept-Ranges", "bytes")
                    ex.responseHeaders.add("Content-Type", "video/webm")
                    if (range != null) ex.responseHeaders.add("Content-Range", "bytes $start-$end/" + body.size)
                    ex.sendResponseHeaders(if (range == null) 200 else 206, (end-start+1).toLong())
                    for (pos in start..end step 8192) {
                        ex.responseBody.write(body, pos, minOf(8192, end-pos+1))
                        if (key == "token=old") Thread.sleep(12)
                    }
                }
            } catch (_: java.io.IOException) {
            } finally { ex.close() }
        }
        server.start()
        repo = QueueManagerRepository()
        vm = DashboardViewModel(repo)
    }

    @AfterTest fun after() {
        BrowserRequests.close()
        BrowserRecapture.active()?.let { BrowserRecapture.claim(it) }
        ExternalDownloadBridge.onExternalRequest = prior
        ExternalDownloadBridge.onExternalBatch = batch
        vm.deviceSync.stop()
        vm.scope.cancel()
        repo.scope.cancel()
        (repo.httpEngine as? HttpChunkDownloader)?.scope?.cancel()
        server.stop(0)
        System.setProperty("user.home", old)
        root.deleteRecursively()
    }

    private fun snapshot(key: String) = buildJsonObject {
        put("page",page)
        putJsonArray("items") {
            addJsonObject {
                put("frame","0")
                put("framePage",page)
                put("player",1)
                put("url",page + "resume.webm?token=" + key)
            }
        }
    }.toString()

    private suspend fun waitUntil(ok: () -> Boolean) {
        withTimeout(20000) { while (!ok()) delay(25) }
    }

    private fun confirm() {
        vm.onEvent(DashboardUiEvent.OnDestinationPathChanged(root.absolutePath))
        vm.onEvent(DashboardUiEvent.OnConnectionsChanged(1))
        repeat(3) { vm.onEvent(DashboardUiEvent.OnAddDownloadClicked) }
    }

    @Test fun cancelThenConfirmOnce() = runBlocking {
        val raw = fixtures?.resolve("scan.json")?.readText() ?: snapshot("new")
        val current = Json.parseToJsonElement(raw).jsonObject.getValue("page").jsonPrimitive.content
        val target = if (fixtures == null) page + "resume.webm?token=new" else current + "via.webm"
        SiteCookieJar.remember(target,mapOf("Cookie" to "synthetic=must-not-transfer"))
        BrowserRequests.saveScrollPosition(current,387)
        val picker = BrowserMediaPicker(current,raw,"en")
        assertTrue(picker.submit(0,current,raw))
        assertFalse(picker.submit(0,current,raw))
        assertTrue(vm.uiState.value.isAddDialogVisible)
        assertTrue(vm.headersForLink(target).isEmpty())
        vm.onEvent(DashboardUiEvent.OnToggleAddDialog(false))
        assertNull(vm.uiState.value.browserFallbackUrl)
        assertEquals(current,BrowserRequests.url.value)
        assertEquals(0,BrowserRequests.takeSavedScrollPosition(current+"other"))
        assertEquals(387,BrowserRequests.takeSavedScrollPosition(current))
        BrowserRequests.close()
        assertTrue(repo.allTasksFlow.value.isEmpty())
        assertTrue(BrowserMediaPicker(current,raw,"en").submit(0,current,raw))
        assertEquals(target,vm.uiState.value.inputUrl)
        confirm()
        waitUntil { repo.allTasksFlow.value.any { it.status in listOf(DownloadStatus.COMPLETED,DownloadStatus.ERROR) } }
        val task = repo.allTasksFlow.value.single()
        assertEquals(DownloadStatus.COMPLETED,task.status,task.errorMessage)
        assertTrue(task.requestHeaders.isEmpty())
        val saved = File(task.destinationPath,task.fileName)
        assertContentEquals(fixtures?.resolve("fixtures/local.webm")?.readBytes() ?: body,saved.readBytes())
        fixtures?.let { saved.copyTo(it.resolve("selected.webm"),overwrite=true) }
        println("Confirmed once after cancel, bytes=" + saved.length())
    }

    @Test fun attachmentAndOriginBoundaries() {
        val url = page + "download"
        val attachment = BrowserMediaPicker.attachment(page,url,"../unsafe","en")
        assertFalse(attachment.submitPage(page))
        assertTrue(repo.allTasksFlow.value.isEmpty())
        assertFalse(attachment.submit(0,page + "other",""))
        assertTrue(attachment.submit(0,page,""))
        assertTrue(vm.uiState.value.isAddDialogVisible)
        assertEquals(url,vm.uiState.value.inputUrl)
        assertNull(vm.pendingExternalFileName)
        assertTrue(repo.allTasksFlow.value.isEmpty())
        vm.onEvent(DashboardUiEvent.OnToggleAddDialog(false))
        val origin = "https://site.invalid:8000"
        val secret = mapOf("Cookie" to "test=local", "Authorization" to "Bearer test")
        assertEquals(secret, com.michelle.raouf.fetch_jet.feature.http_downloader.headersFor(secret,origin,origin+"/asset"))
        for (other in listOf("http://site.invalid:8000","https://other.invalid:8000","https://site.invalid:9000")) {
            assertTrue(com.michelle.raouf.fetch_jet.feature.http_downloader.headersFor(secret,origin,other).isEmpty())
        }
        assertTrue(BrowserMediaPicker.attachment(origin,url,"unsafe","en").rows.isEmpty())
    }

    @Test fun verifiedResume() = recapture(false)
    @Test fun changedValidatorNeedsConfirmation() = recapture(true)

    private fun recapture(changed:Boolean) = runBlocking {
        val raw = snapshot("old")
        assertTrue(BrowserMediaPicker(page,raw,"en").submit(0,page,raw))
        confirm()
        waitUntil { repo.allTasksFlow.value.singleOrNull()?.downloadedBytes?.let { it in 1L until body.size.toLong() } == true }
        val id = repo.allTasksFlow.value.single().id
        repo.pauseTask(id).getOrThrow()
        waitUntil { repo.allTasksFlow.value.single().status == DownloadStatus.PAUSED }
        val paused = repo.allTasksFlow.value.single()
        assertTrue(paused.downloadedBytes > 0)
        fun arm() = vm.onEvent(DashboardUiEvent.OnRefreshTaskLink(id,true))
        arm()
        val next = snapshot(if (changed) "changed" else "new")
        val cancelled = BrowserMediaPicker(page,next,"en")
        cancelled.cancelReplacement()
        arm()
        assertFalse(cancelled.replace(0,page,next))
        val expired = snapshot("expired")
        assertFalse(BrowserMediaPicker(page,expired,"en").replace(0,page,expired))
        assertEquals(paused.url,repo.allTasksFlow.value.single().url)
        val replacement = BrowserMediaPicker(page,next,"en")
        assertTrue(replacement.replacing)
        assertFalse(replacement.replace(0,page,raw))
        assertTrue(replacement.replace(0,page,next), ranges.toString())
        assertFalse(replacement.replace(0,page,next))
        if (changed) {
            assertNotNull(vm.uiState.value.linkReplacementRestartName)
            assertEquals(paused.url,repo.allTasksFlow.value.single().url)
            vm.onEvent(DashboardUiEvent.OnDismissLinkReplacementRestart)
            assertEquals(DownloadStatus.PAUSED,repo.allTasksFlow.value.single().status)
            arm()
            assertTrue(BrowserMediaPicker(page,next,"en").replace(0,page,next))
            vm.onEvent(DashboardUiEvent.OnConfirmLinkReplacementRestart)
        } else assertNull(vm.uiState.value.linkReplacementRestartName)
        waitUntil { repo.allTasksFlow.value.single().status in listOf(DownloadStatus.ERROR,DownloadStatus.COMPLETED) }
        val done = repo.allTasksFlow.value.single()
        assertEquals(id,done.id)
        assertEquals(DownloadStatus.COMPLETED,done.status,done.errorMessage)
        val file=File(done.destinationPath,done.fileName)
        assertContentEquals(if (changed) alternate else body,file.readBytes())
        val resumed=ranges.any { it.startsWith("token=new bytes=") && !it.startsWith("token=new bytes=0-") }
        if (!changed) assertTrue(resumed,ranges.toString())
        fixtures?.let { file.copyTo(it.resolve(if(changed) "restart.webm" else "resumed.webm"),overwrite=true) }
        println("changed=$changed paused=" + paused.downloadedBytes + " bytes=" + file.length() + " requests=" + ranges)
    }
}
