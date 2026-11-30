package com.michelle.raouf.fetch_jet.feature.http_downloader

import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okio.Path.Companion.toPath

class HttpChunkDownloader(
    internal val pathResolver: PathResolver = PathResolver(),
    internal val speedLimitProvider: (String) -> Long = { 0L }
) : HttpDownloadEngine {

    override val engineType: EngineType = EngineType.HTTP_DIRECT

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
    private val activeJobs = MutableStateFlow<Map<String, Job>>(emptyMap())
    internal val nameClaimLock = kotlinx.coroutines.sync.Mutex()
    internal val nameClaims = mutableSetOf<String>()
    internal val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    override fun observeTask(taskId: String): Flow<DownloadTask> {
        return MutableStateFlow(tasksState.value[taskId] ?: createEmptyTask(taskId)).asStateFlow()
    }

    override fun enqueueTask(task: DownloadTask): DownloadTask {
        tasksState.update { current -> current + (task.id to task) }
        return task
    }

    override fun setDestination(taskId: String, destinationPath: String, fileName: String?) {
        updateTaskState(taskId) { it.copy(destinationPath = destinationPath, fileName = fileName ?: it.fileName) }
    }

    override suspend fun start(task: DownloadTask): Result<Unit> {
        return try {
            enqueueTask(task)
            // A double resume would run two writers on the same files.
            activeJobs.getAndUpdate { it - task.id }[task.id]?.cancel()
            val job = scope.launch {
                executeDownload(task.id)
            }
            activeJobs.update { it + (task.id to job) }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun pause(taskId: String): Result<Unit> {
        activeJobs.getAndUpdate { it - taskId }[taskId]?.cancel()
        updateTaskState(taskId) {
            it.copy(
                status = DownloadStatus.PAUSED,
                downloadSpeedBytesPerSec = 0L
            )
        }
        return Result.success(Unit)
    }

    override suspend fun resume(taskId: String): Result<Unit> {
        val currentTask =
            tasksState.value[taskId] ?: return Result.failure(Exception("Task not found"))
        return start(currentTask)
    }

    override suspend fun cancel(taskId: String): Result<Unit> {
        val job = activeJobs.getAndUpdate { it - taskId }[taskId]
        job?.cancel()
        // Give the chunk writers a moment to close their files before we delete them, but never
        // wait forever: if the job is stuck in a slow blocking call, Delete must not hang.
        withTimeoutOrNull(5_000L) { job?.join() }
        val task = tasksState.value[taskId]
        if (task != null && task.fileName.isNotBlank()) {
            cleanupTempFiles(task)
        }
        // Whole scratch folder: .partN files, the single-stream .part, anything left behind.
        try { deleteTaskScratchDir(taskId) } catch (_: Exception) {}
        nameClaimLock.withLock { nameClaims.remove(taskId) }
        tasksState.update { current -> current - taskId }
        return Result.success(Unit)
    }

    private suspend fun executeDownload(taskId: String) {
        val initialTask = tasksState.value[taskId] ?: return

        updateTaskState(taskId) {
            it.copy(
                status = DownloadStatus.CONNECTING,
                errorMessage = null,
                checksumVerified = null,
                currentStepText = if (it.currentStepText == NOTE_ARCHIVE_DAMAGED) null else it.currentStepText
            )
        }

        try {
            if (isFtpUrl(initialTask.url)) {
                downloadFtp(taskId)
                return
            }
            // Pieces already fully on disk (a finished file another device handed over): assemble
            // and finish with no network at all, so it still works if the original link has died.
            // The size comes from the pieces themselves, not from a probe of the link.
            val handedOverName = initialTask.fileName
            if (handedOverName.isNotBlank()) {
                val safeName = pathResolver.sanitizeFileName(handedOverName)
                val cp = "${pathResolver.getTempDirectory()}/task_$taskId/$safeName"
                val localTotal = locallyCompleteTotal(cp)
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

            val answer = retryForbiddenOverIpv4(fetchWithRetry {
                resolveFinalUrlAndMetadata(initialTask.url, initialTask.requestHeaders)
            }) {
                resolveFinalUrlAndMetadata(initialTask.url, initialTask.requestHeaders)
            }
            val metadata = fromOriginalLink(initialTask, answer)

            if (metadata.statusCode !in 200..299) {
                val detailMsg = when (metadata.statusCode) {
                    403 -> "HTTP 403: Access Denied by Server (Protected by Akamai/WAF or Geo-block)"
                    404 -> "HTTP 404: File Not Found on Server"
                    401 -> "HTTP 401: Unauthorized (Authentication required)"
                    503 -> "HTTP 503: Service Unavailable"
                    else -> "HTTP Error ${metadata.statusCode}: ${metadata.statusDescription}"
                }
                throw Exception(detailMsg)
            }

            val contentType = metadata.contentType.lowercase()
            if (contentType.contains("text/html")) {
                if (isGoogleDriveLink(metadata.finalUrl) || isGoogleDriveLink(initialTask.url)) {
                    throw Exception(GOOGLE_DRIVE_NO_DOWNLOAD_ERROR)
                }
                throw Exception("Protected by Cloudflare/WAF Challenge. Please use 'Open in Browser' to get the direct file link.")
            }

            val contentLength = metadata.contentLength
            val acceptRanges = metadata.acceptRanges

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
                    serverSupportsResume = acceptRanges && contentLength > 0L
                )
            }

            val baseCacheDir = pathResolver.getTempDirectory()
            val taskCacheDir = "$baseCacheDir/task_$taskId"
            val cachePath = "$taskCacheDir/$targetFileName"
            val finalDestPath = "${initialTask.destinationPath}/$targetFileName"
            try {
                AppFileSystem.createDirectories(taskCacheDir.toPath())
            } catch (_: Exception) {
            }
            val identity = metadata.identity
            val identityPath = "$cachePath.identity".toPath()
            if (identity.ifRange.isNotEmpty()) {
                val saved = runCatching {
                    if (AppFileSystem.exists(identityPath)) FileIdentity.decode(AppFileSystem.read(identityPath) { readUtf8() }) else null
                }.getOrNull()
                if (saved != null && !saved.sameAs(identity)) {
                    // The file on the server is not the one these parts came from: start clean.
                    try { deleteTaskScratchDir(taskId) } catch (_: Exception) {}
                    try { AppFileSystem.createDirectories(taskCacheDir.toPath()) } catch (_: Exception) {}
                }
                try { AppFileSystem.write(identityPath) { writeUtf8(identity.encode()) } } catch (_: Exception) {}
            }

            // Enable parallel multi-connection chunked download if server supports byte ranges and file size > 2MB
            // Download to cache first, then copy to destination upon completion.
            // A resume manifest already on disk (pieces another device handed over, even a whole
            // finished file) always goes through the chunked path so those bytes are reused and
            // assembled instead of being re-fetched - including for files under the 2 MB cutoff.
            val hasResumeManifest = AppFileSystem.exists("$cachePath.chunks".toPath())
            if (hasResumeManifest || (contentLength > 2 * 1024 * 1024 && acceptRanges)) {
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
                    // The server cannot do ranges at all: the parts are worthless, stream it whole.
                    updateTaskState(taskId) {
                        it.copy(
                            serverSupportsResume = false,
                            chunks = emptyList(),
                            currentStepText = "Single connection · ${e.message}"
                        )
                    }
                    cleanupTempFiles(
                        initialTask.copy(
                            fileName = targetFileName,
                            destinationPath = initialTask.destinationPath
                        )
                    )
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
                    downloadSpeedBytesPerSec = 0L
                )
            }
        }
    }

    /** Total bytes when every piece in the on-disk manifest is already fully present, else null. */
    private fun locallyCompleteTotal(cachePath: String): Long? {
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
                ::partSize
            )
        }.getOrNull()
        if (chunks.isNullOrEmpty() || !chunks.all { it.isCompleted }) return null
        return chunks.sumOf { it.endByte - it.startByte + 1 }
    }

    internal fun taskHeaders(taskId: String, requestUrl: String = ""): Map<String, String> {
        val task = tasksState.value[taskId] ?: return emptyMap()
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