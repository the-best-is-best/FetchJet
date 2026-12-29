package com.michelle.raouf.fetch_jet.presentation.dashboard

import com.michelle.raouf.fetch_jet.core.i18n.start.start
import com.michelle.raouf.fetch_jet.core.network.ExternalDownloadBridge
import com.michelle.raouf.fetch_jet.core.network.ExternalDownloadRequest
import com.michelle.raouf.fetch_jet.core.network.NetworkSettings
import com.michelle.raouf.fetch_jet.core.network.SiteLogin
import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.feature.http_downloader.*
import com.michelle.raouf.fetch_jet.feature.queue_manager.DuplicateModelFile
import com.michelle.raouf.fetch_jet.feature.queue_manager.QueueManagerRepository
import com.sun.net.httpserver.HttpServer
import com.tbib.kmp_localization.LocalizationManager
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.plugin
import io.ktor.http.URLProtocol
import kotlinx.coroutines.*
import java.io.File
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.io.path.createTempDirectory
import kotlin.test.*

class MobileModelHandoffTest {
    private val oldHome = System.getProperty("user.home")
    private val oldTmp = System.getProperty("java.io.tmpdir")
    private val root = createTempDirectory("model-handoff").toFile().canonicalFile
    private val prior = ExternalDownloadBridge.onExternalRequest
    private val batch = ExternalDownloadBridge.onExternalBatch
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val pool = Executors.newCachedThreadPool()
    private val requests = CopyOnWriteArrayList<String>()
    private val ranges = CopyOnWriteArrayList<String>()
    private val leaks = CopyOnWriteArrayList<String>()
    private val site = "huggingface.co"
    private val repo = "example/synthetic"
    private val pin = "ab".repeat(20)
    private val url = "https://$site/$repo/tree/$pin"
    private val first = "dir/demo-Q4-01-of-02.gguf"
    private val second = first.replace("-01-", "-02-")
    private val config = "config.json"
    private val files = mapOf(
        first to kotlin.random.Random(37).nextBytes(1_500_000),
        second to kotlin.random.Random(42).nextBytes(2_600_000),
        config to "{}".encodeToByteArray(),
        "other-Q8.gguf" to byteArrayOf(8),
        "missing.bin" to byteArrayOf(1)
    )
    private lateinit var queue: QueueManagerRepository
    private lateinit var vm: DashboardViewModel
    @Volatile private var corrupt = false
    @Volatile private var revision = pin
    @Volatile private var wrongLength = false
    private fun digest(data: ByteArray, algorithm: String = "SHA-256") =
        MessageDigest.getInstance(algorithm).digest(data).joinToString("") { "%02x".format(it) }

    private fun listing(): ByteArray {
        val entries = files.entries.joinToString(",") { (name, bytes) ->
            val integrity = when (name) {
                config -> ""","blobId":"${digest("blob 2\u0000{}".encodeToByteArray(), "SHA-1")}""""
                "missing.bin" -> ""
                else -> ""","lfs":{"sha256":"${digest(bytes)}"}"""
            }
            """{"rfilename":"$name","size":${bytes.size}$integrity}"""
        }
        return """{"private":false,"gated":false,"id":"$repo","sha":"$revision","siblings":[$entries]}""".encodeToByteArray()
    }

    @BeforeTest fun setup() {
        System.setProperty("user.home", root.path)
        System.setProperty("java.io.tmpdir", root.path)
        LocalizationManager.start()
        NetworkSettings.saveLogin(SiteLogin(site, "fixture", "synthetic"))
        NetworkSettings.saveCookie(site, "synthetic=private")
        NetworkSettings.saveCookie("cdn.hf.co", "cdn=private")
        server.executor = pool
        server.createContext("/") { ex ->
            try {
                val path = ex.requestURI.path
                for (key in listOf("Cookie", "Authorization", "Proxy-Authorization"))
                    if (ex.requestHeaders.getFirst(key) != null) leaks.add(key)
                if (path.startsWith("/$repo/resolve/$pin/")) {
                    ex.responseHeaders.add("Location", "https://cdn.hf.co/files/" + path.substringAfter("/$pin/"))
                    ex.responseHeaders.add("Set-Cookie", "server=private")
                    ex.sendResponseHeaders(302, -1)
                    return@createContext
                }
                val name = path.removePrefix("/files/")
                val bytes = if (path == "/api/models/$repo/revision/$pin") listing() else files.getValue(name).let {
                    when {
                        wrongLength -> it + 1.toByte()
                        corrupt -> it.copyOf().apply { this[0] = (this[0] + 1).toByte() }
                        else -> it
                    }
                }
                val range = ex.requestHeaders.getFirst("Range")
                val start = range?.substringAfter('=')?.substringBefore('-')?.toInt() ?: 0
                val end = range?.substringAfter('-')?.toIntOrNull() ?: bytes.lastIndex
                if (range != null) {
                    ranges.add("$name $start " + ex.requestHeaders.getFirst("If-Range"))
                    ex.responseHeaders.add("Content-Range", "bytes $start-$end/${bytes.size}")
                }
                ex.responseHeaders.add("ETag", "\"fixture\"")
                ex.responseHeaders.add("Accept-Ranges", "bytes")
                ex.sendResponseHeaders(if (range == null) 200 else 206, (end - start + 1).toLong())
                for (i in start..end step 8192) {
                    ex.responseBody.write(bytes, i, minOf(8192, end - i + 1))
                    if (name == first) Thread.sleep(8)
                }
            } catch (_: java.io.IOException) {
            } finally {
                ex.close()
            }
        }
        server.start()
        publicModelHttp.current.plugin(HttpSend).intercept { request ->
            requests.add(request.url.buildString())
            for (key in listOf("Cookie", "Authorization", "Proxy-Authorization"))
                if (request.headers[key] != null) leaks.add(key)
            request.url.protocol = URLProtocol.HTTP
            request.url.host = "127.0.0.1"
            request.url.port = server.address.port
            execute(request)
        }
        queue = QueueManagerRepository()
        vm = DashboardViewModel(queue)
        assertTrue(queue.httpEngine.supportsModelTransfers)
    }

    private fun stop() {
        vm.deviceSync.stop()
        vm.scope.cancel()
        queue.scope.cancel()
        (queue.httpEngine as? HttpChunkDownloader)?.scope?.cancel()
    }

    @AfterTest fun cleanup() {
        stop()
        ExternalDownloadBridge.onExternalRequest = prior
        ExternalDownloadBridge.onExternalBatch = batch
        server.stop(0)
        pool.shutdownNow()
        NetworkSettings.removeLogin(site)
        NetworkSettings.removeCookie(site)
        NetworkSettings.removeCookie("cdn.hf.co")
        System.setProperty("user.home", oldHome)
        System.setProperty("java.io.tmpdir", oldTmp)
        root.deleteRecursively()
        assertTrue(leaks.isEmpty(), leaks.toString())
    }

    private suspend fun await(ok: () -> Boolean) {
        withTimeout(20000) { while (!ok()) delay(20) }
    }

    private val tasks get() = queue.httpEngine.getAllTasksFlow().value.values
    private val picker get() = assertNotNull(vm.uiState.value.testLink?.modelPicker)
    private fun click(key: String, scope: String = if (key == ":download") picker.downloadScope else picker.scope) =
        vm.onEvent(DashboardUiEvent.OnModelChoice(scope, key))

    private suspend fun open() {
        vm.onEvent(DashboardUiEvent.OnToggleAddDialog(true))
        vm.onEvent(DashboardUiEvent.OnUrlChanged(url))
        vm.onEvent(DashboardUiEvent.OnDestinationPathChanged(root.path))
        vm.onEvent(DashboardUiEvent.OnAddDownloadClicked)
        await { vm.uiState.value.testLink?.testing == false }
        assertEquals("https://$site/api/models/$repo/revision/$pin?blobs=true", requests.last())
    }

    private fun output(task: DownloadTask) = File(task.destinationPath, task.fileName)

    @Test fun externalDirectModelOpensOnlyThePickerEntry() = runBlocking {
        val request = ExternalDownloadRequest(url, direct = true, cookie = "external=synthetic",
            extraHeaders = mapOf("Authorization" to "synthetic"))
        vm.handleExternalRequest(request)
        assertTrue(vm.uiState.value.isAddDialogVisible)
        assertEquals(url, vm.uiState.value.inputUrl)
        assertTrue(vm.pendingExternalHeaders.isEmpty())
        vm.onEvent(DashboardUiEvent.OnToggleAddDialog(false))
        assertNull(vm.uiState.value.browserFallbackUrl)
        vm.handleExternalBatch(listOf(request))
        assertTrue(vm.uiState.value.isAddDialogVisible)
        assertTrue(queue.enqueueTask(url).isFailure)
        assertTrue(requests.isEmpty())
        assertTrue(queue.allTasksFlow.value.isEmpty())
    }

    @Test fun confirmedShardsResumeAfterCacheRestore() = runBlocking {
        open()
        click(first)
        click(":download")
        click(":review")
        click(":download", "$repo@wrong")
        vm.onEvent(DashboardUiEvent.OnAddDownloadClicked)
        assertTrue(tasks.isEmpty())
        vm.onEvent(DashboardUiEvent.OnToggleAddDialog(false))
        click(":download", "$repo@$pin")
        assertEquals(1, requests.size)
        open()
        click(first)
        click(config)
        click(":review")
        val plan = assertNotNull(picker.plan)
        val oldReview = picker.downloadScope
        click(":edit")
        click(":review")
        click(":download", oldReview)
        assertFalse(vm.uiState.value.isLoading)
        assertTrue(tasks.isEmpty())
        val scope = picker.downloadScope
        repeat(5) { click(":download", scope) }
        await { !vm.uiState.value.isAddDialogVisible && tasks.size == 3 }
        await { tasks.any { it.modelRelative == first && it.downloadedBytes in 1 until it.modelBytes } }
        val paused = tasks.single { it.modelRelative == first }
        queue.pauseTask(paused.id).getOrThrow()
        assertFalse(output(paused).exists())
        await { tasks.count { it.status == DownloadStatus.COMPLETED } == 2 }
        assertFailsWith<DuplicateModelFile> { queue.enqueueModel(plan, root.path) }
        queue.flushTaskCache()
        stop()
        queue = QueueManagerRepository()
        val restored = tasks.single { it.id == paused.id }
        assertEquals(DownloadStatus.PAUSED, restored.status)
        assertEquals(paused.modelRoot, restored.modelRoot)
        assertFalse(restored.canReplaceHttpLink())
        queue.resumeTask(restored.id).getOrThrow()
        await { tasks.all { it.status == DownloadStatus.COMPLETED } }
        assertEquals(3, tasks.size)
        assertEquals(1, tasks.map { it.playlistId }.distinct().size)
        assertEquals(setOf(first, second, config), tasks.map { it.modelRelative }.toSet())
        for (task in tasks) {
            assertEquals("https://$site/$repo/resolve/$pin/${task.modelRelative}", task.url)
            assertEquals(File(task.modelRoot, task.modelRelative), output(task))
            assertTrue(task.requestHeaders.isEmpty())
            assertContentEquals(files.getValue(task.modelRelative), output(task).readBytes())
            if (task.modelRelative == config) assertNull(task.checksumVerified)
            else assertEquals(true, task.checksumVerified)
        }
        assertTrue(ranges.any { it.startsWith("$first ") && !it.startsWith("$first 0 ") && it.endsWith("\"fixture\"") })
        assertTrue(ranges.any { it.startsWith("$second ") })
        assertFalse(requests.any { it.contains("other-Q8") || it.contains("missing.bin") })
        println("Restored 3 pinned files, verified 4100002 bytes, resumed " + ranges.first { it.startsWith(first) })
    }

    @Test fun rejectWrongRevisionMissingIntegrityAndSuspensionThenRetry() = runBlocking {
        revision = "c".repeat(40)
        open()
        assertNull(vm.uiState.value.testLink?.modelPicker)
        revision = pin
        open()
        click("missing.bin")
        click(":review")
        click(":download")
        assertNotNull(vm.uiState.value.errorMessage)
        click(":edit")
        click("missing.bin")
        click(config)
        click(":review")
        queue.blockForegroundScheduling()
        click(":download")
        await { vm.uiState.value.errorMessage != null && !vm.uiState.value.isLoading }
        assertTrue(tasks.isEmpty())
        assertEquals(2, requests.size)
        queue.resumeForegroundScheduling()
        click(":download")
        await { tasks.singleOrNull()?.status == DownloadStatus.COMPLETED }
        assertContentEquals(files.getValue(config), output(tasks.single()).readBytes())
    }

    @Test fun refuseCorruptPayloadSizeChangeAndCollisionThenRecover() = runBlocking {
        open()
        click("other-Q8.gguf")
        click(":review")
        corrupt = true
        click(":download")
        await { tasks.singleOrNull()?.status == DownloadStatus.ERROR }
        val task = tasks.single()
        assertEquals(false, task.checksumVerified)
        assertFalse(output(task).exists())
        corrupt = false
        wrongLength = true
        queue.resumeTask(task.id).getOrThrow()
        await { tasks.single().status == DownloadStatus.ERROR }
        assertFalse(output(task).exists())
        wrongLength = false
        output(task).writeText("preserve")
        queue.resumeTask(task.id).getOrThrow()
        await { tasks.single().status == DownloadStatus.ERROR }
        assertEquals("preserve", output(task).readText())
        assertEquals(1, File(task.modelRoot).listFiles()!!.size)
        assertTrue(output(task).delete())
        queue.resumeTask(task.id).getOrThrow()
        await { tasks.single().status == DownloadStatus.COMPLETED }
        assertContentEquals(files.getValue(task.modelRelative), output(task).readBytes())
        assertEquals(true, tasks.single().checksumVerified)
        assertFails { task.copy(url = task.url.replace(pin, "main")).checkModelRequest() }
        assertFails { task.copy(requestHeaders = mapOf("Cookie" to "synthetic")).checkModelRequest() }
        assertFails { task.copy(modelRelative = "different").checkModelRequest() }
        assertFails { task.copy(expectedChecksum = null).checkModelRequest() }
        for (bad in listOf("http://huggingface.co/a", "https://x@huggingface.co/a", "https://huggingface.co.evil/a"))
            assertFails { modelTransferClient(bad) }
    }
}
