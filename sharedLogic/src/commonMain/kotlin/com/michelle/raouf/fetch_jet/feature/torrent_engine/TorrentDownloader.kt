package com.michelle.raouf.fetch_jet.feature.torrent_engine

import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.core.network.useNetworkSettings
import com.michelle.raouf.fetch_jet.core.filesystem.PathResolver
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.tbib.kmp_localization.LocalizationManager
import com.michelle.raouf.fetch_jet.domain.engine.DownloadEngine
import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.michelle.raouf.fetch_jet.domain.model.TorrentFileEntry
import com.michelle.raouf.fetch_jet.feature.hidden.HiddenFiles
import com.michelle.raouf.fetch_jet.feature.hidden.HiddenMove
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.Path.Companion.toPath

/**
 * BitTorrent engine. All networking is done by [TorrentBackend] (libtorrent on desktop and
 * Android); this class turns its progress snapshots into [DownloadTask] updates and keeps a
 * copy of each torrent's metadata so a task can be resumed after the app restarts.
 */
class TorrentDownloader(
    private val pathResolver: PathResolver = PathResolver(),
    private val downloadSpeedLimitProvider: (String) -> Long = { 0L },
    private val uploadSpeedLimitProvider: (String) -> Long = { 0L },
    private val backend: TorrentBackend = createTorrentBackend()
) : DownloadEngine {

    override val engineType: EngineType = EngineType.BITTORRENT

    val isSupported: Boolean get() = backend.isSupported
    fun engineStatus(): String = backend.engineStatus()
    suspend fun installEngine(): Result<Unit> = backend.installEngine()

    val supportsDetails: Boolean get() = backend.supportsDetails
    fun details(taskId: String): TorrentDetails? = backend.details(taskId)
    fun addTracker(taskId: String, url: String): Boolean = backend.addTracker(taskId, url)
    fun recheck(taskId: String): Boolean = backend.recheck(taskId)
    fun setFirstLastPiecesFirst(taskId: String, on: Boolean): Boolean =
        backend.setFirstLastPiecesFirst(taskId, on)

    private val tasksState = MutableStateFlow<Map<String, DownloadTask>>(emptyMap())
    private val activeJobs = mutableMapOf<String, Job>()
    private val jobsLock = Mutex()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val desktopUserAgent =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    /** In-memory metadata cache: task url -> parsed torrent (bytes included). */
    private val metadataLock = Mutex()
    private val metadataCache = linkedMapOf<String, TorrentMetadata>()
    private var metadataCacheBytes = 0L

    private fun metadataCost(url: String, meta: TorrentMetadata): Long =
        meta.torrentBytes.size.toLong() + url.length.toLong() * 2 + meta.name.length.toLong() * 2 +
            meta.files.sumOf { 128L + it.path.length.toLong() * 2 }

    private suspend fun cachedMetadata(url: String): TorrentMetadata? = metadataLock.withLock {
        metadataCache.remove(url)?.also { metadataCache[url] = it }
    }

    private suspend fun rememberMetadata(url: String, meta: TorrentMetadata): TorrentMetadata {
        refuseEscapingTorrent(meta)
        metadataLock.withLock {
            val cost = metadataCost(url, meta)
            metadataCache.remove(url)?.let { metadataCacheBytes -= metadataCost(url, it) }
            if (cost <= MAX_METADATA_CACHE_BYTES) {
                while (metadataCache.size >= MAX_METADATA_CACHE_ENTRIES ||
                    metadataCacheBytes + cost > MAX_METADATA_CACHE_BYTES) {
                    val oldest = metadataCache.entries.firstOrNull() ?: break
                    metadataCacheBytes -= metadataCost(oldest.key, oldest.value)
                    metadataCache.remove(oldest.key)
                }
                metadataCache[url] = meta
                metadataCacheBytes += cost
            }
        }
        return meta
    }

    override fun observeTask(taskId: String): Flow<DownloadTask> =
        tasksState.map { it[taskId] }.filterNotNull()

    fun enqueueTask(task: DownloadTask): DownloadTask {
        tasksState.update { current -> current + (task.id to task) }
        return task
    }

    fun getAllTasksFlow(): StateFlow<Map<String, DownloadTask>> = tasksState.asStateFlow()

    // ---- metadata --------------------------------------------------------------------------

    /** Used by the "Inspect" button and by [start] when a task has no file list yet. */
    suspend fun fetchAndParseTorrent(url: String): Result<ParsedTorrentInfo> {
        return try {
            if (!backend.isSupported) {
                return Result.failure(Exception("BitTorrent downloads are not available on this platform"))
            }
            val meta = resolveMetadata(url)
            refuseEscapingTorrent(meta)
            Result.success(
                ParsedTorrentInfo(
                    name = meta.name,
                    files = meta.files,
                    totalSize = meta.totalSize,
                    webSeeds = emptyList(),
                    announce = null
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Throwable, not Exception: a native-library failure (UnsatisfiedLinkError) is an
            // Error and used to kill the coroutine silently, leaving the spinner forever.
            Result.failure(Exception(describe(e)))
        }
    }

    private fun refuseEscapingTorrent(meta: TorrentMetadata) {
        val escapes = meta.files.worstPathRisk() == TorrentPathRisk.ESCAPES_ROOT ||
                torrentDeclaresEscapingPaths(meta.torrentBytes)
        if (escapes) throw Exception(TORRENT_ESCAPES_FOLDER_ERROR)
    }

    private fun describe(e: Throwable): String {
        val msg = e.message?.takeIf { it.isNotBlank() } ?: e::class.simpleName
        ?: LocalizationManager.Strings.sysUnknownErrorCapital
        return if (e is Exception) msg else "${e::class.simpleName}: $msg"
    }

    private suspend fun resolveMetadata(url: String, taskId: String? = null): TorrentMetadata {
        cachedMetadata(url)?.let { return it }

        // A copy saved by an earlier run of this task (survives app restarts).
        if (taskId != null) {
            cachedTorrentPath(taskId).let { p ->
                if (AppFileSystem.exists(p)) {
                    try {
                        val bytes = AppFileSystem.read(p) { readByteArray() }
                        return rememberMetadata(url, backend.fetchMetadata(null, bytes))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                    }
                }
            }
        }

        val trimmed = url.trim()
        val meta = when {
            trimmed.startsWith("magnet:", ignoreCase = true) -> backend.fetchMetadata(trimmed, null)
            trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith(
                "https://",
                ignoreCase = true
            ) -> {
                backend.fetchMetadata(null, downloadTorrentFile(trimmed))
            }

            else -> {
                // Local .torrent path (quotes from "Copy as path" and file:// URIs accepted)
                val p = normalizeLocalTorrentPath(trimmed).toPath()
                if (!AppFileSystem.exists(p)) throw Exception("Torrent file not found: $trimmed")
                backend.fetchMetadata(null, AppFileSystem.read(p) { readByteArray() })
            }
        }
        return rememberMetadata(url, meta)
    }

    private suspend fun downloadTorrentFile(url: String): ByteArray {
        val client = HttpClient {
            install(HttpTimeout) {
                requestTimeoutMillis = 60_000
                connectTimeoutMillis = 15_000
                socketTimeoutMillis = 30_000
            }
            useNetworkSettings()
        }
        try {
            val safeUrl = url.replace(" ", "%20")
            val response = client.get(safeUrl) {
                header("User-Agent", desktopUserAgent)
                header("Referer", extractReferer(safeUrl))
            }
            if (!response.status.isSuccess()) {
                throw Exception("Failed to download .torrent file: HTTP ${response.status.value}")
            }
            val bytes = response.bodyAsBytes()
            if (bytes.size > MAX_TORRENT_FILE_BYTES) throw Exception(".torrent file is too large")
            return bytes
        } finally {
            client.close()
        }
    }

    private fun cachedTorrentPath(taskId: String) =
        "${pathResolver.getSettingsDirectory()}/torrents/$taskId.torrent".toPath()

    private fun saveTorrentCopy(taskId: String, bytes: ByteArray) {
        try {
            val p = cachedTorrentPath(taskId)
            p.parent?.let { AppFileSystem.createDirectories(it) }
            AppFileSystem.write(p) { write(bytes) }
        } catch (_: Exception) {
        }
    }

    // ---- lifecycle --------------------------------------------------------------------------

    override suspend fun start(task: DownloadTask): Result<Unit> {
        if (!backend.isSupported) {
            return Result.failure(Exception("BitTorrent downloads are not available on this platform"))
        }
        return jobsLock.withLock {
            if (!stopRunnerLocked(task.id)) return@withLock runnerStillStopping()
            enqueueTask(task)
            activeJobs[task.id] = scope.launch { runTorrent(task.id) }
            Result.success(Unit)
        }
    }

    /** Do not release the old task's writer until it has really closed its stream. */
    private suspend fun stopRunnerLocked(taskId: String): Boolean {
        val previous = activeJobs[taskId] ?: return true
        previous.cancel()
        val stopped = withTimeoutOrNull(RUNNER_STOP_TIMEOUT_MS) {
            previous.join()
            true
        } ?: false
        if (stopped) activeJobs.remove(taskId)
        return stopped
    }

    private fun runnerStillStopping(): Result<Unit> =
        Result.failure(IllegalStateException("Previous transfer is still stopping; retry shortly."))

    private suspend fun launchRunner(taskId: String): Boolean = jobsLock.withLock {
        if (!stopRunnerLocked(taskId)) return@withLock false
        activeJobs[taskId] = scope.launch { runTorrent(taskId) }
        true
    }

    override suspend fun pause(taskId: String): Result<Unit> = jobsLock.withLock {
        val stopped = stopRunnerLocked(taskId)
        backend.pause(taskId)
        if (!stopped) return@withLock runnerStillStopping()
        updateTaskState(taskId) {
            it.copy(
                status = DownloadStatus.PAUSED,
                downloadSpeedBytesPerSec = 0L,
                uploadSpeedBytesPerSec = 0L
            )
        }
        Result.success(Unit)
    }

    override suspend fun resume(taskId: String): Result<Unit> {
        val currentTask =
            tasksState.value[taskId] ?: return Result.failure(Exception("Task not found"))
        return start(currentTask.copy(status = DownloadStatus.QUEUED))
    }

    suspend fun relocate(
        taskId: String,
        newDestination: String,
        extraNames: List<String> = emptyList()
    ): HiddenMove {
        val task = tasksState.value[taskId] ?: return HiddenMove.NOTHING_TO_MOVE
        val oldDir = task.destinationPath.trimEnd('/', '\\')
        val newDir = newDestination.trimEnd('/', '\\')
        if (oldDir.replace('\\', '/') == newDir.replace('\\', '/')) return HiddenMove.NOTHING_TO_MOVE
        val names = (listOf(task.fileName) + extraNames).filter { it.isNotBlank() }
        if (names.any { AppFileSystem.exists("$newDir/$it".toPath()) }) return HiddenMove.FAILED
        val wasActive = task.status == DownloadStatus.DOWNLOADING || task.status == DownloadStatus.CONNECTING ||
                task.status == DownloadStatus.QUEUED
        if (!jobsLock.withLock { stopRunnerLocked(taskId) }) return HiddenMove.FAILED
        try {
            backend.remove(taskId, deleteFiles = false)
        } catch (_: Throwable) {
        }
        var result = HiddenMove.NOTHING_TO_MOVE
        for (name in names) {
            val one = HiddenFiles.move("$oldDir/$name".toPath(), "$newDir/$name".toPath())
            if (one == HiddenMove.FAILED) {
                result = one
                break
            }
            if (one != HiddenMove.NOTHING_TO_MOVE && result != HiddenMove.COPIED_SOURCE_KEPT) result = one
        }
        if (result != HiddenMove.FAILED) {
            updateTaskState(taskId) {
                it.copy(
                    destinationPath = newDestination,
                    currentStepText = if (it.currentStepText == "Seeding") "Completed" else it.currentStepText,
                    uploadSpeedBytesPerSec = 0L
                )
            }
        } else {
            for (name in names) {
                HiddenFiles.move("$newDir/$name".toPath(), "$oldDir/$name".toPath())
            }
        }
        if (wasActive) {
            updateTaskState(taskId) { it.copy(status = DownloadStatus.CONNECTING, currentStepText = "Connecting to peers") }
            launchRunner(taskId)
        }
        return result
    }

    override suspend fun cancel(taskId: String): Result<Unit> = cancel(taskId, deleteFiles = false)

    suspend fun cancel(taskId: String, deleteFiles: Boolean): Result<Unit> = jobsLock.withLock {
        if (!stopRunnerLocked(taskId)) return@withLock runnerStillStopping()
        backend.remove(taskId, deleteFiles = deleteFiles)
        tasksState.update { current -> current - taskId }
        try {
            val p = cachedTorrentPath(taskId)
            if (AppFileSystem.exists(p)) AppFileSystem.delete(p)
        } catch (_: Exception) {
        }
        Result.success(Unit)
    }

    private suspend fun runTorrent(taskId: String) {
        val initialTask = tasksState.value[taskId] ?: return
        updateTaskState(taskId) {
            it.copy(
                status = DownloadStatus.CONNECTING,
                errorMessage = null,
                currentStepText = "Fetching metadata"
            )
        }

        try {
            val meta = resolveMetadata(initialTask.url, taskId)
            currentCoroutineContext().ensureActive()
            refuseEscapingTorrent(meta)
            saveTorrentCopy(taskId, meta.torrentBytes)

            // Keep the user's selection/priorities if they already chose files, otherwise all.
            val current = tasksState.value[taskId] ?: return
            val files: List<TorrentFileEntry> = if (current.torrentFiles.isNotEmpty()) {
                meta.files.map { mf ->
                    val chosen = current.torrentFiles.firstOrNull { it.index == mf.index }
                    if (chosen != null) mf.copy(
                        isSelected = chosen.isSelected,
                        priority = chosen.priority
                    ) else mf
                }
            } else meta.files
            val selected = files.filter { it.isSelected }.map { it.index }.toSet()
            if (selected.isEmpty()) throw Exception("No files selected for download in this torrent.")
            val priorities = files.associate { it.index to it.priority }
            val totalSelected = files.filter { it.isSelected }.sumOf { it.size }
            val name = pathResolver.sanitizeFileName(meta.name)
            val requestedName = pathResolver.sanitizeFileName(current.fileName.ifBlank { meta.name })
            val savePath = if (requestedName != name) {
                val parent = current.destinationPath.toPath()
                AppFileSystem.createDirectories(parent)
                val copy = parent / requestedName
                AppFileSystem.createDirectory(copy, mustCreate = true)
                copy.toString()
            } else current.destinationPath

            updateTaskState(taskId) {
                it.copy(
                    fileName = name,
                    destinationPath = savePath,
                    torrentFiles = files,
                    totalBytes = totalSelected,
                    status = DownloadStatus.CONNECTING,
                    currentStepText = "Connecting to peers"
                )
            }

            // Torrents published by archive.org and similar sites carry "url-list" web seeds
            // and have almost no peers: the files are served over plain HTTP. That is where
            // FDM / Ezoo get their full speed from, so fetch them that way first and keep
            // libtorrent as the fallback when the HTTP source fails.
            val webSeeds = webSeedUrls(meta, initialTask)
            val unsafeNames = files.filter { it.isSelected }.unsafelyNamed()
            if (unsafeNames.isNotEmpty()) {
                println("TorrentDownloader: ${unsafeNames.size} file(s) with unsafe names, left to the torrent engine (no HTTP pass)")
            }
            if (webSeeds.isNotEmpty() && unsafeNames.isEmpty()) {
                val done =
                    downloadViaWebSeeds(taskId, meta, files, webSeeds, savePath)
                val again = tasksState.value[taskId] ?: return
                updateTaskState(taskId) {
                    it.copy(
                        status = DownloadStatus.CONNECTING,
                        currentStepText = if (done) "Verifying torrent pieces" else "Connecting to peers"
                    )
                }
                // libtorrent will re-check whatever the HTTP pass already wrote.
                if (again.status == DownloadStatus.PAUSED) return
            }

            currentCoroutineContext().ensureActive()
            backend.add(
                taskId = taskId,
                torrentBytes = meta.torrentBytes,
                savePath = savePath,
                selected = selected,
                priorities = priorities,
                disableUpload = current.disableUpload,
                downloadLimitBytesPerSec = downloadSpeedLimitProvider(taskId),
                uploadLimitBytesPerSec = uploadSpeedLimitProvider(taskId)
            )

            var lastDown = -1L
            var lastUp = -1L
            while (true) {
                val p = backend.progress(taskId)
                if (p == null) {
                    delay(POLL_MS)
                    continue
                }
                if (p.error != null) throw Exception(p.error)

                // Speed limits can change in the settings while running.
                val down = downloadSpeedLimitProvider(taskId)
                val up = uploadSpeedLimitProvider(taskId)
                if (down != lastDown || up != lastUp) {
                    backend.setLimits(taskId, down, up)
                    lastDown = down; lastUp = up
                }

                val t = tasksState.value[taskId] ?: return
                val updatedFiles = t.torrentFiles.map { f ->
                    val done = p.fileProgress.getOrNull(f.index) ?: f.downloadedBytes
                    f.copy(downloadedBytes = done, isCompleted = f.isSelected && done >= f.size)
                }
                val wanted = if (p.wantedBytes > 0) p.wantedBytes else totalSelected
                val progress =
                    if (wanted > 0) (p.downloadedBytes.toFloat() / wanted).coerceIn(0f, 1f) else 0f

                if (p.isFinished) {
                    // Completion is not seeding. Stop the actual session first, regardless
                    // of legacy share-ratio settings; do not publish Completed while peers
                    // can still request pieces from this task.
                    stopCompletedTorrent(taskId)
                    updateTaskState(taskId) {
                        it.copy(
                            status = DownloadStatus.COMPLETED,
                            downloadedBytes = wanted,
                            totalBytes = wanted,
                            progress = 1f,
                            downloadSpeedBytesPerSec = 0L,
                            uploadSpeedBytesPerSec = 0L,
                            torrentFiles = updatedFiles,
                            currentStepText = "Completed"
                        )
                    }
                    return
                }

                updateTaskState(taskId) {
                    it.copy(
                        status = DownloadStatus.DOWNLOADING,
                        downloadedBytes = p.downloadedBytes,
                        totalBytes = wanted,
                        progress = progress,
                        downloadSpeedBytesPerSec = p.downloadRate,
                        uploadSpeedBytesPerSec = p.uploadRate,
                        torrentFiles = updatedFiles,
                        currentStepText = "${p.stateText} · ${p.peers} peers (${p.seeds} seeds)"
                    )
                }
                delay(POLL_MS)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            try {
                backend.pause(taskId)
            } catch (_: Throwable) {
            }
            updateTaskState(taskId) {
                it.copy(
                    status = DownloadStatus.ERROR,
                    errorMessage = describe(e),
                    downloadSpeedBytesPerSec = 0L,
                    uploadSpeedBytesPerSec = 0L
                )
            }
        }
    }

    /** Do not advertise completion until the backend has stopped and disconnected peers. */
    private suspend fun stopCompletedTorrent(taskId: String) {
        try {
            backend.pause(taskId)
            val stopped = withTimeoutOrNull(COMPLETION_STOP_TIMEOUT_MS) {
                while (true) {
                    val stopped = backend.progress(taskId)
                    if (stopped?.isPaused == true && stopped.peers == 0) break
                    delay(COMPLETION_STOP_POLL_MS)
                }
                true
            } ?: false
            if (stopped) return
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A backend failure must not silently publish a successful completion.
        }
        // Release the task without deleting its downloaded data; report the unconfirmed stop.
        backend.remove(taskId, deleteFiles = false)
        throw IllegalStateException("Download saved, but stopping torrent sharing could not be confirmed. Please retry.")
    }

    // ---- web seeds (BEP 19) -----------------------------------------------------------------

    /** HTTP sources of the torrent's files: its url-list plus any the user/inspection added. */
    private fun webSeedUrls(meta: TorrentMetadata, task: DownloadTask): List<String> {
        val fromTorrent = try {
            TorrentMetadataParser.parse(
                meta.torrentBytes,
                task.url.takeIf { it.startsWith("http", ignoreCase = true) }
            ).webSeeds
        } catch (_: Throwable) {
            emptyList()
        }
        return (fromTorrent + task.webSeedUrls)
            .map { it.trim() }
            .filter { it.startsWith("http://", true) || it.startsWith("https://", true) }
            .distinct()
    }

    /** BEP 19: multi-file torrents append "name/path" to a base ending in "/". */
    private fun webSeedFileUrl(base: String, path: String): String {
        val multi = path.contains('/')
        if (!multi && !base.endsWith("/")) return base
        val b = if (base.endsWith("/")) base else "$base/"
        return b + path.split('/').joinToString("/") { encodeUrlSegment(it) }
    }

    private fun encodeUrlSegment(seg: String): String {
        val keep = "-_.~!*'()"
        val sb = StringBuilder()
        for (b in seg.encodeToByteArray()) {
            val c = b.toInt() and 0xff
            val ch = c.toChar()
            if ((ch in 'a'..'z') || (ch in 'A'..'Z') || (ch in '0'..'9') || keep.indexOf(ch) >= 0) sb.append(
                ch
            )
            else sb.append('%').append(c.toString(16).uppercase().padStart(2, '0'))
        }
        return sb.toString()
    }

    /**
     * Downloads every selected file over HTTP. Returns true when all of them are complete,
     * false when a file could not be fetched from any seed (caller falls back to libtorrent).
     * Files already on disk are resumed from their current size.
     */
    private suspend fun downloadViaWebSeeds(
        taskId: String,
        meta: TorrentMetadata,
        files: List<TorrentFileEntry>,
        seeds: List<String>,
        savePath: String
    ): Boolean {
        val selected = files.filter { it.isSelected }
        val root = savePath.trimEnd('/', '\\').toPath()
        var fileState = files
        var doneBytes = 0L
        var lastSpeed = 0L

        fun publish(currentIndex: Int, currentBytes: Long, speed: Long, host: String) {
            val total = selected.sumOf { it.size }
            val downloaded = (doneBytes + currentBytes).coerceAtMost(total)
            fileState = fileState.map { f ->
                if (f.index == currentIndex) f.copy(downloadedBytes = currentBytes.coerceAtMost(f.size)) else f
            }
            updateTaskState(taskId) {
                it.copy(
                    status = DownloadStatus.DOWNLOADING,
                    downloadedBytes = downloaded,
                    totalBytes = total,
                    progress = if (total > 0) (downloaded.toFloat() / total).coerceIn(
                        0f,
                        1f
                    ) else 0f,
                    downloadSpeedBytesPerSec = speed,
                    uploadSpeedBytesPerSec = 0L,
                    torrentFiles = fileState,
                    currentStepText = "Downloading from $host"
                )
            }
        }

        for (f in selected) {
            val target = root.resolve(f.path.toPath())
            val onDisk = try {
                AppFileSystem.metadataOrNull(target)?.size ?: 0L
            } catch (_: Exception) {
                0L
            }
            if (f.size > 0 && onDisk >= f.size) {
                doneBytes += f.size
                fileState = fileState.map { x ->
                    if (x.index == f.index) x.copy(
                        downloadedBytes = f.size,
                        isCompleted = true
                    ) else x
                }
                continue
            }
            try {
                target.parent?.let { AppFileSystem.createDirectories(it) }
            } catch (_: Exception) {
            }

            var fileOk = false
            var lastError: String? = null
            for (seed in seeds) {
                val url = webSeedFileUrl(seed, f.path)
                val host = url.substringAfter("://").substringBefore('/')
                val start = try {
                    AppFileSystem.metadataOrNull(target)?.size ?: 0L
                } catch (_: Exception) {
                    0L
                }
                publish(f.index, start, lastSpeed, host)
                val r = streamUrlToFile(
                    urlStr = url,
                    targetPath = target,
                    userAgent = desktopUserAgent,
                    speedLimitProvider = { downloadSpeedLimitProvider(taskId) },
                    startByte = start
                ) { got, speed ->
                    lastSpeed = speed
                    publish(f.index, got, speed, host)
                }
                if (r.isSuccess) {
                    val finalSize = try {
                        AppFileSystem.metadataOrNull(target)?.size ?: 0L
                    } catch (_: Exception) {
                        0L
                    }
                    // A short body (server cut the connection) is not done: next seed / retry.
                    if (f.size <= 0 || finalSize >= f.size) {
                        fileOk = true
                        break
                    }
                    lastError = "incomplete body from $host"
                } else {
                    lastError = r.exceptionOrNull()?.message
                }
            }
            if (!fileOk) {
                println("TorrentDownloader: web seed failed for file ${f.index}: $lastError - falling back to peers")
                return false
            }
            doneBytes += f.size
            fileState = fileState.map { x ->
                if (x.index == f.index) x.copy(
                    downloadedBytes = f.size,
                    isCompleted = true
                ) else x
            }
        }

        val total = selected.sumOf { it.size }
        updateTaskState(taskId) {
            it.copy(
                status = DownloadStatus.CONNECTING,
                downloadedBytes = total,
                totalBytes = total,
                progress = 1f,
                downloadSpeedBytesPerSec = 0L,
                uploadSpeedBytesPerSec = 0L,
                torrentFiles = fileState.map { if (it.isSelected) it.copy(isCompleted = false) else it },
                currentStepText = "Verifying torrent pieces"
            )
        }
        return true
    }

    // ---- file selection ---------------------------------------------------------------------

    fun updateFileSelection(taskId: String, fileIndex: Int, isSelected: Boolean) {
        scope.launch {
            var files: List<TorrentFileEntry> = emptyList()
            tasksState.update { current ->
                val task = current[taskId] ?: return@update current
                files =
                    task.torrentFiles.map { f -> if (f.index == fileIndex) f.copy(isSelected = isSelected) else f }
                val newTotal = files.filter { it.isSelected }.sumOf { it.size }
                current + (taskId to task.copy(torrentFiles = files, totalBytes = newTotal))
            }
            applySelection(taskId, files)
        }
    }

    fun updateFilePriority(taskId: String, fileIndex: Int, priority: Int) {
        scope.launch {
            var files: List<TorrentFileEntry> = emptyList()
            tasksState.update { current ->
                val task = current[taskId] ?: return@update current
                files =
                    task.torrentFiles.map { f -> if (f.index == fileIndex) f.copy(priority = priority) else f }
                current + (taskId to task.copy(torrentFiles = files))
            }
            applySelection(taskId, files)
        }
    }

    private suspend fun applySelection(taskId: String, files: List<TorrentFileEntry>) {
        val selected = files.filter { it.isSelected }.map { it.index }.toSet()
        val priorities = files.associate { it.index to it.priority }
        backend.setFileSelection(taskId, selected, priorities)
        val task = tasksState.value[taskId] ?: return
        val needsRun = files.any { it.isSelected && !it.isCompleted }
        val running = jobsLock.withLock { activeJobs[taskId]?.isActive == true }
        if (needsRun && !running && task.status != DownloadStatus.PAUSED) {
            launchRunner(taskId)
        }
    }

    private fun updateTaskState(taskId: String, transform: (DownloadTask) -> DownloadTask) {
        tasksState.update { current ->
            val existing = current[taskId] ?: return@update current
            current + (taskId to transform(existing))
        }
    }

    private companion object {
        const val RUNNER_STOP_TIMEOUT_MS = 2_000L
        const val POLL_MS = 700L
        const val COMPLETION_STOP_TIMEOUT_MS = 5_000L
        const val COMPLETION_STOP_POLL_MS = 50L
        const val MAX_TORRENT_FILE_BYTES = 20 * 1024 * 1024
        const val MAX_METADATA_CACHE_ENTRIES = 32
        const val MAX_METADATA_CACHE_BYTES = 32L * 1024 * 1024
    }
}
