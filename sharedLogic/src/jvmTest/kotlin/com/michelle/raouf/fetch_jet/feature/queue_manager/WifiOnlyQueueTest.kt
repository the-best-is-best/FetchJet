package com.michelle.raouf.fetch_jet.feature.queue_manager

import com.michelle.raouf.fetch_jet.core.network.DownloadNetworkMonitor
import com.michelle.raouf.fetch_jet.core.network.NetworkSnapshot
import com.michelle.raouf.fetch_jet.core.notification.DownloadNotificationManager
import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.michelle.raouf.fetch_jet.feature.http_downloader.HttpChunkDownloader
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WifiOnlyQueueTest {
    private class FakeNetworkMonitor(initial: NetworkSnapshot) : DownloadNetworkMonitor {
        override val supported: Boolean = true
        private val state = MutableStateFlow(initial)
        override val snapshot: StateFlow<NetworkSnapshot> = state.asStateFlow()
        override fun currentSnapshot(): NetworkSnapshot = state.value
        fun emit(next: NetworkSnapshot) {
            state.value = next
        }
    }

    private val wifi = NetworkSnapshot(hasInternet = true, isWifi = true, isCellular = false, isMetered = false)
    private val cellular = NetworkSnapshot(hasInternet = true, isWifi = false, isCellular = true, isMetered = true)

    private lateinit var home: File
    private lateinit var work: File
    private lateinit var server: HttpServer
    private val repos = ArrayList<QueueManagerRepository>()
    private var oldHome: String? = null
    private val requests = ConcurrentHashMap<String, AtomicInteger>()
    private val slowStarted = CountDownLatch(1)
    private var slowGate = CountDownLatch(0)
    private val clock = AtomicLong(1_700_000_000_000L)
    private val payload = ByteArray(16_384) { (it % 251).toByte() }

    private val base get() = "http://127.0.0.1:${server.address.port}"

    @BeforeTest
    fun setUp() {
        oldHome = System.getProperty("user.home")
        home = File.createTempFile("fj-wifi-", "").also { it.delete(); it.mkdirs() }
        System.setProperty("user.home", home.absolutePath)
        work = File(home, "Downloads").also { it.mkdirs() }
        requests.clear()
        slowGate = CountDownLatch(0)
        clock.set(1_700_000_000_000L)
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/") { ex ->
            val path = ex.requestURI.path
            requests.computeIfAbsent(path) { AtomicInteger(0) }.incrementAndGet()
            val slow = path.startsWith("/slow/")
            ex.responseHeaders.add("Content-Type", "application/octet-stream")
            ex.sendResponseHeaders(200, payload.size.toLong())
            try {
                ex.responseBody.use { out ->
                    if (slow) {
                        out.write(payload, 0, 1024)
                        out.flush()
                        slowStarted.countDown()
                        slowGate.await()
                        out.write(payload, 1024, payload.size - 1024)
                    } else {
                        out.write(payload)
                    }
                }
            } catch (_: Exception) {
            }
        }
        server.start()
    }

    @AfterTest
    fun tearDown() {
        slowGate.countDown()
        repos.forEach { stopRepo(it) }
        repos.clear()
        server.stop(0)
        oldHome?.let { System.setProperty("user.home", it) }
        home.deleteRecursively()
    }

    private fun newRepo(
        monitor: FakeNetworkMonitor,
        wifiOnly: MutableStateFlow<Boolean>
    ): QueueManagerRepository = QueueManagerRepository(
        pathResolver = com.michelle.raouf.fetch_jet.core.filesystem.PathResolver(),
        detectLinkTypeUseCase = DetectLinkTypeUseCase(),
        notificationManager = DownloadNotificationManager(),
        networkMonitor = monitor,
        wifiOnlyPreference = wifiOnly,
        clockMs = { clock.get() }
    ).also { repos.add(it) }

    private fun stopRepo(repo: QueueManagerRepository) {
        repo.scope.cancel()
        (repo.httpEngine as? HttpChunkDownloader)?.scope?.cancel()
    }

    private fun totalRequests(): Int = requests.values.sumOf { it.get() }

    private suspend fun waitFor(check: () -> Boolean) {
        withTimeout(20_000) {
            while (!check()) delay(25)
        }
    }

    private fun taskOf(repo: QueueManagerRepository, id: String): DownloadTask? =
        repo.visibleTasksFlow.value.firstOrNull { it.id == id }

    private suspend fun add(
        repo: QueueManagerRepository,
        name: String,
        path: String,
        scheduledAtMs: Long = 0L
    ): DownloadTask = repo.enqueueTask(
        url = base + path,
        customDestinationPath = work.absolutePath,
        customFileName = name,
        forcedEngineType = EngineType.HTTP_DIRECT,
        sortByType = false,
        scheduledAtMs = scheduledAtMs
    ).getOrThrow()

    @Test
    fun preferenceOffAllowsDownloadsOnMobileData() = runBlocking {
        val monitor = FakeNetworkMonitor(cellular)
        val wifiOnly = MutableStateFlow(false)
        val repo = newRepo(monitor, wifiOnly)

        val task = add(repo, "off.bin", "/fast/off.bin")
        waitFor { taskOf(repo, task.id)?.status == DownloadStatus.COMPLETED }
        assertTrue(totalRequests() >= 1)
    }

    @Test
    fun wifiOnlyPausesActiveHoldsNewAndScheduledThenResumesWithinLimit() = runBlocking {
        slowGate = CountDownLatch(1)
        val monitor = FakeNetworkMonitor(wifi)
        val wifiOnly = MutableStateFlow(true)
        val repo = newRepo(monitor, wifiOnly)
        repo.setMaxConcurrentDownloads(1)

        val taskB = add(repo, "b.bin", "/fast/b.bin", scheduledAtMs = clock.get() + 500_000L)
        repo.pauseTask(taskB.id)
        waitFor { taskOf(repo, taskB.id)?.status == DownloadStatus.PAUSED }

        val taskA = add(repo, "a.bin", "/slow/a.bin")
        waitFor { slowStarted.count == 0L }

        val taskC = add(repo, "c.bin", "/fast/c.bin", scheduledAtMs = clock.get() + 60_000L)
        val taskFuture = add(repo, "future.bin", "/fast/future.bin", scheduledAtMs = clock.get() + 600_000L)

        monitor.emit(cellular)
        waitFor {
            val a = taskOf(repo, taskA.id)
            a?.status == DownloadStatus.PAUSED && a.waitingForWifi
        }
        slowGate.countDown()
        val reqBeforeMobileWait = totalRequests()

        val taskD = add(repo, "d.bin", "/fast/d.bin")
        clock.addAndGet(120_000L)
        delay(1200)

        assertEquals(reqBeforeMobileWait, totalRequests())
        assertEquals(DownloadStatus.PAUSED, taskOf(repo, taskB.id)?.status)
        assertFalse(taskOf(repo, taskB.id)?.waitingForWifi ?: true)
        waitFor { taskOf(repo, taskC.id)?.waitingForWifi == true }
        assertTrue(taskOf(repo, taskD.id)?.waitingForWifi ?: false)
        assertFalse(taskOf(repo, taskFuture.id)?.waitingForWifi ?: true)

        val maxRunning = AtomicInteger(0)
        val sampler = launch {
            while (true) {
                val running = repo.getAllCurrentTasks().count {
                    it.status == DownloadStatus.DOWNLOADING ||
                        it.status == DownloadStatus.CONNECTING ||
                        it.status == DownloadStatus.QUEUED
                }
                maxRunning.accumulateAndGet(running) { prev, next -> maxOf(prev, next) }
                delay(15)
            }
        }

        monitor.emit(wifi)
        waitFor {
            taskOf(repo, taskA.id)?.status == DownloadStatus.COMPLETED &&
                taskOf(repo, taskC.id)?.status == DownloadStatus.COMPLETED &&
                taskOf(repo, taskD.id)?.status == DownloadStatus.COMPLETED
        }
        sampler.cancel()

        assertTrue(maxRunning.get() <= 1, "Expected concurrency <= 1, got ${maxRunning.get()}")
        assertEquals(DownloadStatus.PAUSED, taskOf(repo, taskB.id)?.status)
        assertTrue(taskOf(repo, taskFuture.id)?.waitingInQueue ?: false)
        assertEquals(DownloadStatus.QUEUED, taskOf(repo, taskFuture.id)?.status)
        val ids = repo.visibleTasksFlow.value.map { it.id }
        assertEquals(ids.size, ids.distinct().size)

        clock.addAndGet(600_000L)
        waitFor { taskOf(repo, taskFuture.id)?.status == DownloadStatus.COMPLETED }
        assertEquals(DownloadStatus.PAUSED, taskOf(repo, taskB.id)?.status)
    }

    @Test
    fun restartOnMobileDataPreservesPolicyAndResumesWhenPreferenceDisabled() = runBlocking {
        val monitor = FakeNetworkMonitor(cellular)
        val wifiOnly = MutableStateFlow(true)
        val repo1 = newRepo(monitor, wifiOnly)

        val taskA = add(repo1, "a.bin", "/fast/a.bin")
        val taskB = add(repo1, "b.bin", "/fast/b.bin")
        val taskD = add(repo1, "d.bin", "/fast/d.bin")
        val taskE = add(repo1, "e.bin", "/fast/e.bin")

        repo1.pauseTask(taskB.id)
        repo1.resumeTask(taskA.id)
        repo1.removeTask(taskE.id, deleteFile = false)
        repo1.flushTaskCache()
        delay(200)
        assertEquals(0, totalRequests())

        stopRepo(repo1)
        repos.remove(repo1)

        val repo2 = newRepo(monitor, wifiOnly)
        delay(400)
        assertEquals(0, totalRequests())
        assertNull(taskOf(repo2, taskE.id))
        assertNotNull(taskOf(repo2, taskA.id))
        assertNotNull(taskOf(repo2, taskB.id))
        assertNotNull(taskOf(repo2, taskD.id))
        assertEquals(DownloadStatus.PAUSED, taskOf(repo2, taskB.id)?.status)
        assertFalse(taskOf(repo2, taskB.id)?.waitingForWifi ?: true)
        assertTrue(taskOf(repo2, taskD.id)?.waitingForWifi ?: false)

        wifiOnly.value = false
        waitFor {
            taskOf(repo2, taskA.id)?.status == DownloadStatus.COMPLETED &&
                taskOf(repo2, taskD.id)?.status == DownloadStatus.COMPLETED
        }
        assertEquals(DownloadStatus.PAUSED, taskOf(repo2, taskB.id)?.status)
        val ids = repo2.visibleTasksFlow.value.map { it.id }
        assertEquals(ids.size, ids.distinct().size)
    }

    @Test
    fun manualPauseAndResumeOnMobileDataRespectPolicy() = runBlocking {
        slowGate = CountDownLatch(1)
        val monitor = FakeNetworkMonitor(wifi)
        val wifiOnly = MutableStateFlow(true)
        val repo = newRepo(monitor, wifiOnly)

        val task = add(repo, "m.bin", "/slow/m.bin")
        waitFor { slowStarted.count == 0L }

        monitor.emit(cellular)
        waitFor {
            val t = taskOf(repo, task.id)
            t?.status == DownloadStatus.PAUSED && t.waitingForWifi
        }
        slowGate.countDown()

        repo.pauseTask(task.id)
        waitFor { !(taskOf(repo, task.id)?.waitingForWifi ?: true) }

        val reqBeforeWifi = totalRequests()
        monitor.emit(wifi)
        delay(400)
        assertEquals(reqBeforeWifi, totalRequests())
        assertEquals(DownloadStatus.PAUSED, taskOf(repo, task.id)?.status)

        monitor.emit(cellular)
        delay(100)
        repo.resumeTask(task.id)
        waitFor { taskOf(repo, task.id)?.waitingForWifi == true }
        delay(300)
        assertEquals(reqBeforeWifi, totalRequests())

        monitor.emit(wifi)
        waitFor { taskOf(repo, task.id)?.status == DownloadStatus.COMPLETED }
    }

    @Test
    fun taskCachePolicyPauseLegacyAndManualPrecedence() {
        val legacyJson = """[{"id":"legacy_1","url":"https://example.invalid/f.bin","status":"PAUSED"}]"""
        val legacyDecoded = TaskCache.decode(legacyJson).single()
        assertFalse(legacyDecoded.policyPause)
        assertFalse(legacyDecoded.manualPause)

        val paused = DownloadTask("p1", "https://example.invalid/1", "1", "/d", EngineType.HTTP_DIRECT, status = DownloadStatus.PAUSED)
        val errored = DownloadTask("p2", "https://example.invalid/2", "2", "/d", EngineType.HTTP_DIRECT, status = DownloadStatus.ERROR)
        val manual = DownloadTask("p3", "https://example.invalid/3", "3", "/d", EngineType.HTTP_DIRECT, status = DownloadStatus.PAUSED)
        val done = DownloadTask("p4", "https://example.invalid/4", "4", "/d", EngineType.HTTP_DIRECT, status = DownloadStatus.COMPLETED)

        val encoded = TaskCache.encode(
            tasks = listOf(paused, errored, manual, done),
            manual = setOf("p3"),
            policyPaused = setOf("p1", "p2", "p3", "p4")
        )
        val records = TaskCache.decode(encoded).associateBy { it.id }

        assertTrue(records.getValue("p1").policyPause)
        assertFalse(records.getValue("p1").manualPause)
        assertTrue(records.getValue("p2").policyPause)
        assertFalse(records.getValue("p3").policyPause)
        assertTrue(records.getValue("p3").manualPause)
        assertFalse(records.getValue("p4").policyPause)
    }
}
