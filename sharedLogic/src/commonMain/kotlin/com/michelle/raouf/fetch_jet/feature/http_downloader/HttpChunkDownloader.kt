package com.michelle.raouf.fetch_jet.feature.http_downloader

import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.core.filesystem.directBudget
import com.michelle.raouf.fetch_jet.core.filesystem.PathResolver
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.michelle.raouf.fetch_jet.core.network.NetworkClient
import com.michelle.raouf.fetch_jet.core.network.useNetworkSettings
import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.michelle.raouf.fetch_jet.domain.model.withoutStalePreparingStep
import com.tbib.kmp_localization.LocalizationManager
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpRedirect
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.CoroutineStart
import okio.Path.Companion.toPath

class HttpChunkDownloader(
    internal val pathResolver: PathResolver = PathResolver(),
    internal val speedLimitProvider: (String) -> Long = { 0L }
) : HttpDownloadEngine {

    override val engineType: EngineType = EngineType.HTTP_DIRECT
    override val supportsModelTransfers: Boolean get() = true

    private val clients = NetworkClient {
        HttpClient {
            install(HttpRedirect) {
                checkHttpMethod = false
            }
            install(HttpTimeout) {
                requestTimeoutMillis = null
                connectTimeoutMillis = 60_000L
                socketTimeoutMillis = 60_000L
            }
            useNetworkSettings()
        }
    }
    internal val client: HttpClient get() = clients.current

    internal val tasksState = MutableStateFlow<Map<String, DownloadTask>>(emptyMap())
    private val lifecycle = Array(64) { Mutex() }
    private fun lock(id: String) = lifecycle[id.hashCode().and(Int.MAX_VALUE) % lifecycle.size]
    private val activeJobs = MutableStateFlow<Map<String, Job>>(emptyMap())
    internal val nameClaimLock = kotlinx.coroutines.sync.Mutex()
    internal val nameClaims = mutableSetOf<String>()
    internal val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    override fun observeTask(taskId: String): Flow<DownloadTask> {
        return tasksState.map { it[taskId] ?: createEmptyTask(taskId) }
    }

    override fun enqueueTask(task: DownloadTask): DownloadTask {
        tasksState.update { current -> current + (task.id to task) }
        return task
    }

    override fun setDestination(taskId: String, destinationPath: String, fileName: String?) {
        updateTaskState(taskId) { it.copy(destinationPath = destinationPath, fileName = fileName ?: it.fileName) }
    }

    override suspend fun start(task: DownloadTask): Result<Unit> = lock(task.id).withLock {
        startLocked(task)
    }

    private suspend fun startLocked(task: DownloadTask): Result<Unit> {
        activeJobs.value[task.id]?.cancelAndJoin()
        enqueueTask(task.copy(status = DownloadStatus.QUEUED))
        val job = scope.launch(start = CoroutineStart.LAZY) { executeDownload(task.id) }
        activeJobs.update { it + (task.id to job) }
        job.start()
        return Result.success(Unit)
    }

    override suspend fun pause(taskId: String): Result<Unit> = lock(taskId).withLock {
        activeJobs.value[taskId]?.cancelAndJoin()
        activeJobs.update { it - taskId }
        updateTaskState(taskId) {
            if (it.status == DownloadStatus.COMPLETED) it
            else it.copy(status = DownloadStatus.PAUSED, downloadSpeedBytesPerSec = 0L)
        }
        Result.success(Unit)
    }

    override suspend fun resume(taskId: String): Result<Unit> = lock(taskId).withLock {
        val task = tasksState.value[taskId] ?: return@withLock Result.failure(Exception("Task not found"))
        // ERROR is visible before the worker finishes releasing its budget. Do not lose an immediate retry.
        if (task.status == DownloadStatus.ERROR) activeJobs.value[taskId]?.join()
        if (task.status == DownloadStatus.COMPLETED || activeJobs.value[taskId]?.isActive == true) {
            return@withLock Result.success(Unit)
        }
        startLocked(task)
    }

    override suspend fun cancel(taskId: String): Result<Unit> = lock(taskId).withLock {
        activeJobs.value[taskId]?.cancelAndJoin()
        activeJobs.update { it - taskId }
        val task = tasksState.value[taskId]
        if (task != null && task.fileName.isNotBlank()) {
            cleanupTempFiles(task)
        }
        // Whole scratch folder: .partN files, the single-stream .part, anything left behind.
        try { deleteTaskScratchDir(taskId) } catch (_: Exception) {}
        nameClaimLock.withLock { nameClaims.remove(taskId) }
        tasksState.update { current -> current - taskId }
        Result.success(Unit)
    }

    private suspend fun executeDownload(taskId: String) {
        val initialTask = tasksState.value[taskId] ?: return

        updateTaskState(taskId) {
            it.copy(
                status = DownloadStatus.CONNECTING,
                errorMessage = null,
                httpLinkUnavailable = false,
                checksumVerified = null,
                currentStepText = if (it.currentStepText == NOTE_ARCHIVE_DAMAGED) null else it.currentStepText
            )
        }

        try {
            if (initialTask.isModelTransfer) {
                initialTask.checkModelRequest()
                initialTask.checkModelPath()
            }
            if (initialTask.restartHttpFromZero) {
                val dir = "${pathResolver.getDownloadTempDirectory(taskId, initialTask.destinationPath)}/task_$taskId".toPath()
                if (AppFileSystem.exists(dir)) AppFileSystem.deleteRecursively(dir)
                updateTaskState(taskId) { it.copy(restartHttpFromZero = false) }
            }
            if (isFtpUrl(initialTask.url)) {
                if (initialTask.fileName.isNotBlank()) {
                    val name = pathResolver.sanitizeFileName(initialTask.fileName)
                    val cache = "${pathResolver.getDownloadTempDirectory(taskId, initialTask.destinationPath)}/task_$taskId/$name"
                    if (retryPublication(initialTask, cache)) return
                    restoreRepairBackups(cache)
                }
                downloadFtp(taskId)
                return
            }
            // Pieces already fully on disk (a finished file another device handed over): assemble
            // and finish with no network at all, so it still works if the original link has died.
            // The size comes from the pieces themselves, not from a probe of the link.
            val handedOverName = initialTask.fileName
            if (handedOverName.isNotBlank()) {
                val safeName = pathResolver.sanitizeFileName(handedOverName)
                val cp = "${pathResolver.getDownloadTempDirectory(taskId, initialTask.destinationPath)}/task_$taskId/$safeName"
                if (retryPublication(initialTask, cp)) return
                restoreRepairBackups(cp)
                val localTotal = locallyCompleteTotal(cp, initialTask.totalBytes)
                if (localTotal != null) {
                    updateTaskState(taskId) {
                        it.copy(fileName = safeName, serverSupportsResume = true)
                    }
                    downloadParallelChunks(
                        taskId,
                        initialTask.url,
                        cp,
                        "${initialTask.destinationPath}/$safeName",
                        localTotal
                    )
                    return
                }
            }

            val metadata = if (initialTask.isModelTransfer) {
                fetchWithRetry { resolveFinalUrlAndMetadata(initialTask.url, model = true) }
            } else {
                val answer = retryForbiddenOverIpv4(fetchWithRetry {
                    resolveFinalUrlAndMetadata(initialTask.url, initialTask.requestHeaders)
                }) {
                    resolveFinalUrlAndMetadata(initialTask.url, initialTask.requestHeaders)
                }
                fromOriginalLink(initialTask, answer)
            }

            if (metadata.statusCode !in 200..299) {
                val detailMsg = when (metadata.statusCode) {
                    403 -> "HTTP 403: Access Denied by Server (Protected by Akamai/WAF or Geo-block)"
                    404 -> "HTTP 404: File Not Found on Server"
                    401 -> "HTTP 401: Unauthorized (Authentication required)"
                    503 -> "HTTP 503: Service Unavailable"
                    else -> "HTTP Error ${metadata.statusCode}: ${metadata.statusDescription}"
                }
                if (isHttpLinkUnavailable(metadata.statusCode)) throw HttpLinkUnavailableException(detailMsg)
                throw Exception(detailMsg)
            }

            val contentType = metadata.contentType.lowercase()
            if (contentType.contains("text/html")) {
                if (isGoogleDriveLink(metadata.finalUrl) || isGoogleDriveLink(initialTask.url)) {
                    throw Exception(GOOGLE_DRIVE_NO_DOWNLOAD_ERROR)
                }
                throw Exception("Protected by Cloudflare/WAF Challenge. Please use 'Open in Browser' to get the direct file link.")
            }

            val contentLength = if (initialTask.isModelTransfer) {
                check(metadata.contentLength < 0 || metadata.contentLength == initialTask.modelBytes) {
                    "Model file size differs from the pinned listing"
                }
                initialTask.modelBytes
            } else metadata.contentLength
            val acceptRanges = metadata.acceptRanges
            val identity = metadata.identity

            val rawFileName = if (initialTask.fileName.isBlank()) {
                extractFileName(
                    metadata.finalUrl,
                    metadata.contentDisposition,
                    metadata.contentType
                )
            } else {
                initialTask.fileName
            }
            val targetFileName = claimFileName(taskId, pathResolver.sanitizeFileName(rawFileName), keepFiles = initialTask.fileName.isBlank())

            updateTaskState(taskId) {
                // Resume needs byte ranges and a known length (see downloadSingleStream).
                it.copy(
                    fileName = targetFileName,
                    serverSupportsResume = acceptRanges && contentLength > 0L && identity.strongETag != null
                )
            }

            val baseCacheDir = pathResolver.getDownloadTempDirectory(taskId, initialTask.destinationPath)
            val taskCacheDir = "$baseCacheDir/task_$taskId"
            val cachePath = "$taskCacheDir/$targetFileName"
            val finalDestPath = "${initialTask.destinationPath}/$targetFileName"
            val scratchDir = taskCacheDir.toPath()
            val identityPath = "$cachePath.identity".toPath()
            val saved = if (AppFileSystem.exists(identityPath)) {
                checkNotNull(FileIdentity.decode(AppFileSystem.read(identityPath) { readUtf8() })) {
                    "Unreadable resource identity. Saved bytes have been preserved."
                }
            } else null
            if (saved?.canResume(identity) != true) {
                if (AppFileSystem.exists(scratchDir)) AppFileSystem.deleteRecursively(scratchDir)
                AppFileSystem.createDirectories(scratchDir)
                if (identity.strongETag != null) {
                    val tmp = "$cachePath.identity.tmp".toPath()
                    AppFileSystem.write(tmp) { writeUtf8(identity.encode()) }
                    AppFileSystem.atomicMove(tmp, identityPath)
                }
            }

            // Enable parallel multi-connection chunked download if server supports byte ranges and file size > 2MB
            // Download to cache first, then copy to destination upon completion.
            // A resume manifest already on disk (pieces another device handed over, even a whole
            // finished file) always goes through the chunked path so those bytes are reused and
            // assembled instead of being re-fetched - including for files under the 2 MB cutoff.
            val hasResumeManifest = AppFileSystem.exists("$cachePath.chunks".toPath())
            val singleInProgress = AppFileSystem.exists("$cachePath.part".toPath())
            if (!singleInProgress && (hasResumeManifest || (contentLength > 2 * 1024 * 1024 && acceptRanges))) {
                try {
                    downloadParallelChunks(
                        taskId,
                        metadata.finalUrl,
                        cachePath,
                        finalDestPath,
                        contentLength,
                        identity,
                        serverChecksum = metadata.serverChecksum
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: RangeNotHonouredException) {
                    updateTaskState(taskId) {
                        it.copy(
                            serverSupportsResume = false,
                            chunks = emptyList(),
                            currentStepText = "Single connection · ${e.message}"
                        )
                    }
                    downloadSingleStream(
                        taskId,
                        metadata.finalUrl,
                        cachePath,
                        finalDestPath,
                        contentLength,
                        identity,
                        metadata.serverChecksum
                    )
                }
                // Any other failure (network blip after the retries, 429, disk) keeps the parts
                // already downloaded: the task shows ERROR and Resume continues from them.
                // (Before, every part of a multi-GB file was deleted and it restarted from zero.)
            } else {
                downloadSingleStream(
                    taskId,
                    metadata.finalUrl,
                    cachePath,
                    finalDestPath,
                    contentLength,
                    identity,
                    metadata.serverChecksum
                )
            }
        } catch (e: CancellationException) {
            // pause()/cancel() already set the status; do not overwrite it with ERROR
            throw e
        } catch (e: FileChangedException) {
            try { deleteTaskScratchDir(taskId) } catch (_: Exception) {}
            updateTaskState(taskId) {
                it.copy(
                    status = DownloadStatus.ERROR,
                    errorMessage = "The file changed on the server while it was downloading. Press Resume to download the new version from the start.",
                    downloadSpeedBytesPerSec = 0L,
                    downloadedBytes = 0L,
                    progress = 0f,
                    chunks = emptyList()
                )
            }
        } catch (e: ChecksumMismatchException) {
            try { deleteTaskScratchDir(taskId) } catch (_: Exception) {}
            updateTaskState(taskId) {
                it.copy(
                    status = DownloadStatus.ERROR,
                    errorMessage = e.message,
                    checksumVerified = false,
                    downloadSpeedBytesPerSec = 0L,
                    downloadedBytes = 0L,
                    progress = 0f,
                    chunks = emptyList()
                )
            }
        } catch (e: Exception) {
            updateTaskState(taskId) {
                it.copy(
                    status = DownloadStatus.ERROR,
                    errorMessage = e.message ?: LocalizationManager.Strings.sysDownloadFailed,
                    httpLinkUnavailable = e is HttpLinkUnavailableException,
                    downloadSpeedBytesPerSec = 0L
                )
            }
        } finally {
            directBudget.release(taskId)
        }
    }

    /** Total bytes when every piece in the on-disk manifest is already fully present, else null. */
    private fun locallyCompleteTotal(cachePath: String, expectedTotal: Long): Long? {
        val manifestPath = "$cachePath.chunks".toPath()
        if (!AppFileSystem.exists(manifestPath)) return null
        fun partSize(index: Int): Long {
            val p = "$cachePath.part$index".toPath()
            return if (AppFileSystem.exists(p)) AppFileSystem.metadataOrNull(p)?.size ?: 0L
            else 0L
        }

        val chunks = runCatching {
            ChunkLayout.fromManifest(
                AppFileSystem.read(manifestPath) { readUtf8() },
                expectedTotal,
                ::partSize
            )
        }.getOrNull()
        if (chunks.isNullOrEmpty() || !chunks.all { it.isCompleted }) return null
        if (chunks.map { it.chunkIndex }.toSet().size != chunks.size) return null
        var next = 0L
        for (chunk in chunks.sortedBy { it.startByte }) {
            if (chunk.startByte != next || chunk.endByte !in chunk.startByte until Long.MAX_VALUE) return null
            next = chunk.endByte + 1
        }
        return next.takeIf { expectedTotal <= 0 || it == expectedTotal }
    }

    internal fun taskHeaders(taskId: String, requestUrl: String = ""): Map<String, String> {
        val task = tasksState.value[taskId] ?: return emptyMap()
        if (task.isModelTransfer) return emptyMap()
        return headersFor(task.requestHeaders, task.url, requestUrl)
    }

    private var fileCounter = 0L
    internal fun timeSourceMs(): Long {
        fileCounter++
        return fileCounter * 10000L + kotlin.random.Random.nextLong(1000L, 9999L)
    }

    internal fun updateTaskState(taskId: String, transform: (DownloadTask) -> DownloadTask) {
        tasksState.update { current ->
            val existing = current[taskId] ?: return@update current
            current + (taskId to transform(existing).withoutStalePreparingStep())
        }
    }

    private fun createEmptyTask(taskId: String): DownloadTask {
        return DownloadTask(
            id = taskId,
            url = "",
            fileName = "",
            destinationPath = "",
            engineType = EngineType.HTTP_DIRECT
        )
    }

    override fun getAllTasksFlow(): StateFlow<Map<String, DownloadTask>> = tasksState.asStateFlow()
}
