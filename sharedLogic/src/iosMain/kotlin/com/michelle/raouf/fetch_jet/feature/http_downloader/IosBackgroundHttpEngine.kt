package com.michelle.raouf.fetch_jet.feature.http_downloader

import com.michelle.raouf.fetch_jet.core.filesystem.PathResolver
import com.michelle.raouf.fetch_jet.core.filesystem.relocateAppPath
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import platform.Foundation.NSRecursiveLock
import kotlin.time.TimeSource
import okio.ByteString.Companion.encodeUtf8
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.tbib.kmp_localization.LocalizationManager
import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSNumber
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionDownloadDelegateProtocol
import platform.Foundation.NSURLSessionDownloadTask
import platform.Foundation.NSURLSessionTaskStateRunning
import platform.Foundation.NSURLSessionTaskStateSuspended
import platform.Foundation.NSURLSessionTask
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.setValue
import platform.Foundation.writeToFile
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import kotlin.coroutines.resume

/**
 * Lets the Swift AppDelegate hand over the completion handler from
 * `application(_:handleEventsForBackgroundURLSession:completionHandler:)`.
 * Called from Swift as `IosBackgroundSessionBridge.shared.completionHandler = { ... }`.
 */
object IosBackgroundSessionBridge {
    private val completion = MutableStateFlow<(() -> Unit)?>(null)
    var completionHandler: (() -> Unit)?
        get() = completion.value
        set(value) { completion.value = value }

    internal fun takeCompletion(): (() -> Unit)? = completion.getAndUpdate { null }

    const val SESSION_IDENTIFIER = "com.michelle.raouf.fetch_jet.background-downloads"
}

/**
 * HTTP engine for iOS built on a *background* NSURLSession.
 *
 * Why: iOS kills ordinary sockets as soon as the app is suspended. The old approach
 * (playing silent audio to stay alive) burns battery and is an App Review rejection.
 * A background session is the sanctioned mechanism: the system daemon performs the
 * transfer, survives suspension and even app termination, and relaunches the app to
 * deliver results.
 *
 * Limits versus the desktop engine: one connection per file (the system decides),
 * pause = `cancelByProducingResumeData` (needs a server that honours Range), no
 * per-task speed limit (the system does not expose one).
 */
@OptIn(ExperimentalForeignApi::class)
class IosBackgroundHttpEngine(
    private val pathResolver: PathResolver
) : HttpDownloadEngine {

    override val engineType: EngineType = EngineType.HTTP_DIRECT

    private val tasksState = MutableStateFlow<Map<String, DownloadTask>>(emptyMap())

    private val stateLock = NSRecursiveLock()
    private inline fun <T> locked(block: () -> T): T {
        stateLock.lock()
        try { return block() } finally { stateLock.unlock() }
    }

    private val ownership = BackgroundTransferOwnership<NSURLSessionDownloadTask> { it.taskIdentifier.toLong() }
    private val restoredTasks = mutableSetOf<String>()
    private val speedSamples = mutableMapOf<String, Pair<Double, Long>>()
    private val clock = TimeSource.Monotonic.markNow()
    private val completionScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun detach(id: String): BackgroundTransferOwnership.Detached<NSURLSessionDownloadTask> {
        speedSamples.remove(id)
        return ownership.detach(id)
    }

    private fun currentOrAdopt(id: String, task: NSURLSessionTask): Boolean =
        (task as? NSURLSessionDownloadTask)?.let { ownership.adoptIfUnseen(id, it) } == true

    private fun pendingFile(id: String) = iosPendingDeliveryPath(pathResolver.getSettingsDirectory(), id)

    private val session: NSURLSession by lazy {
        val config = NSURLSessionConfiguration
            .backgroundSessionConfigurationWithIdentifier(IosBackgroundSessionBridge.SESSION_IDENTIFIER)
        config.sessionSendsLaunchEvents = true
        config.discretionary = false
        config.allowsCellularAccess = true
        config.timeoutIntervalForResource = 7 * 24 * 3600.0 // a week: large files on slow links
        NSURLSession.sessionWithConfiguration(
            config,
            delegate = Delegate(),
            delegateQueue = NSOperationQueue().apply { maxConcurrentOperationCount = 1 }
        )
            .also { reattachRunningTasks(it) }
    }

    init {
        // Recreate the background session at every launch (not on the first start()): this is
        // what makes the system deliver the events of transfers that finished while the app
        // was suspended or killed, and what lets us adopt transfers still running.
        session
    }

    override fun observeTask(taskId: String): Flow<DownloadTask> =
        tasksState.map { it[taskId] }.filterNotNull()

    override fun enqueueTask(task: DownloadTask): DownloadTask = locked {
        tasksState.update { current ->
            val live = ownership.owner(task.id)
            val restored = if (live != null && task.status == DownloadStatus.PAUSED) {
                // The system is still transferring this one: keep it "downloading", the
                // persisted copy only knows it was active before the app went away.
                task.copy(status = DownloadStatus.DOWNLOADING, errorMessage = null)
            } else task
            current + (task.id to restored)
        }
        restoredTasks.add(task.id)
        if (!task.restartHttpFromZero && task.status != DownloadStatus.COMPLETED &&
            NSFileManager.defaultManager.fileExistsAtPath(pendingFile(task.id))
        ) {
            val current = tasksState.value[task.id] ?: task
            detach(task.id).task?.cancel()
            deliver(task.id, current.fileName.ifBlank { task.fileName }, current.destinationPath)
        }
        task
    }

    override fun getAllTasksFlow(): StateFlow<Map<String, DownloadTask>> = tasksState.asStateFlow()

    override fun setDestination(taskId: String, destinationPath: String, fileName: String?) {
        locked { updateTask(taskId) { it.copy(destinationPath = destinationPath, fileName = fileName ?: it.fileName) } }
    }

    // ---- lifecycle ------------------------------------------------------------------------

    override suspend fun start(task: DownloadTask): Result<Unit> {
        // A complete private delivery needs no network connection. Never bypass the
        // selected proxy or captured-origin policy for a new background request.
        if ((task.restartHttpFromZero || !NSFileManager.defaultManager.fileExistsAtPath(pendingFile(task.id))) &&
            backgroundNeedsForeground(com.michelle.raouf.fetch_jet.core.network.NetworkSettings.activeProxy().isOn,
                false, task.requestHeaders)) {
            pause(task.id)
            return Result.failure(IllegalStateException(
                "This download needs the foreground engine for its proxy or sign-in. Refresh the link or start again."))
        }
        return runCatching {
            locked {
                if (task.restartHttpFromZero) deleteIfExists(pendingFile(task.id))
                enqueueTask(task)
                val current = tasksState.value[task.id] ?: task
                if (current.status == DownloadStatus.COMPLETED) return@runCatching
                if (NSFileManager.defaultManager.fileExistsAtPath(pendingFile(task.id))) {
                    detach(task.id).task?.cancel()
                    deliver(task.id, current.fileName.ifBlank { task.fileName }, current.destinationPath)
                    return@runCatching
                }
                ownership.owner(task.id)?.let { live ->
                    val state = live.state
                    if (state == NSURLSessionTaskStateRunning || state == NSURLSessionTaskStateSuspended) {
                        if (state == NSURLSessionTaskStateSuspended) live.resume()
                        updateTask(task.id) { it.copy(status = DownloadStatus.DOWNLOADING, errorMessage = null) }
                        return@runCatching
                    }
                }
                detach(task.id).task?.cancel()
                val url = NSURL.URLWithString(task.url.trim())
                    ?: throw IllegalArgumentException("Invalid URL")
                val resume = if (task.restartHttpFromZero) null else NSData.dataWithContentsOfFile(resumeDataPath(task.id))
                val native = if (resume != null) session.downloadTaskWithResumeData(resume) else {
                    val request = NSMutableURLRequest(uRL = url)
                    request.setValue(USER_AGENT, forHTTPHeaderField = "User-Agent")
                    task.requestHeaders.forEach { (name, value) ->
                        if (value.isNotBlank() && name.lowercase() !in UNSETTABLE_HEADERS) request.setValue(value, forHTTPHeaderField = name)
                    }
                    session.downloadTaskWithRequest(request)
                }
                native.taskDescription = task.id
                ownership.replace(task.id, native)
                deleteIfExists(resumeDataPath(task.id))
                deleteIfExists(legacyResumeDataPath(task.id))
                updateTask(task.id) {
                    it.copy(status = DownloadStatus.CONNECTING, errorMessage = null,
                        httpLinkUnavailable = false, downloadSpeedBytesPerSec = 0L, restartHttpFromZero = false)
                }
                native.resume()
            }
        }
    }

    override suspend fun pause(taskId: String): Result<Unit> {
        val paused = locked {
            val detached = detach(taskId)
            updateTask(taskId) { it.copy(status = DownloadStatus.PAUSED, downloadSpeedBytesPerSec = 0L) }
            detached
        }
        val native = paused.task ?: return Result.success(Unit)
        if (hasStrongETag(native)) {
            val saved = withTimeoutOrNull(5_000L) {
                suspendCancellableCoroutine<Unit> { continuation ->
                    native.cancelByProducingResumeData { data ->
                        locked {
                            if (continuation.isActive &&
                                ownership.detachedGenerationMatches(taskId, paused.generation) &&
                                tasksState.value[taskId]?.status == DownloadStatus.PAUSED) {
                                data?.writeToFile(resumeDataPath(taskId), atomically = true)
                            }
                        }
                        if (continuation.isActive) continuation.resume(Unit)
                    }
                }
            }
            if (saved == null) native.cancel()
        } else native.cancel()
        return Result.success(Unit)
    }

    override suspend fun resume(taskId: String): Result<Unit> {
        val task = locked { tasksState.value[taskId] } ?: return Result.failure(Exception("Task not found"))
        return start(task)
    }

    override suspend fun cancel(taskId: String): Result<Unit> = locked {
        detach(taskId).task?.cancel()
        restoredTasks.remove(taskId)
        deleteIfExists(pendingFile(taskId))
        deleteIfExists(resumeDataPath(taskId))
        deleteIfExists(legacyResumeDataPath(taskId))
        tasksState.update { it - taskId }
        Result.success(Unit)
    }

    // ---- helpers --------------------------------------------------------------------------

    /** After a relaunch the system may still be running our transfers: adopt them. */
    private fun reattachRunningTasks(s: NSURLSession) {
        s.getAllTasksWithCompletionHandler { tasks ->
            tasks?.forEach { any ->
                val native = any as? NSURLSessionDownloadTask ?: return@forEach
                val id = native.taskDescription ?: return@forEach
                locked {
                    if (!ownership.adoptIfUnseen(id, native)) {
                        native.cancel()
                        return@locked
                    }
                    if (tasksState.value[id] == null) {
                    // The queue's restore will usually fill this in; keep a placeholder.
                    tasksState.update {
                        if (id in it) it else it + (id to DownloadTask(
                            id = id,
                            url = native.originalRequest?.URL?.absoluteString ?: "",
                            fileName = "",
                            destinationPath = pathResolver.getDownloadsDirectory(),
                            engineType = EngineType.HTTP_DIRECT,
                            status = DownloadStatus.DOWNLOADING
                        ))
                    }
                    }
                }
            }
        }
    }

    private fun resumeDataPath(taskId: String): String =
        "${pathResolver.getSettingsDirectory()}/$taskId.etag.resume"

    private fun legacyResumeDataPath(taskId: String): String =
        "${pathResolver.getSettingsDirectory()}/$taskId.resume"

    private fun hasStrongETag(task: NSURLSessionTask): Boolean {
        val response = task.response as? NSHTTPURLResponse ?: return false
        val tag = response.allHeaderFields.entries.firstOrNull { (key, _) ->
            (key as? String)?.equals("ETag", ignoreCase = true) == true
        }?.value as? String ?: return false
        return FileIdentity(tag.trim(), "", 0).strongETag != null
    }

    private fun deleteIfExists(path: String) {
        val fm = NSFileManager.defaultManager
        if (fm.fileExistsAtPath(path)) fm.removeItemAtPath(path, null)
    }

    private fun updateTask(taskId: String, transform: (DownloadTask) -> DownloadTask) {
        tasksState.update { current ->
            val existing = current[taskId] ?: return@update current
            current + (taskId to transform(existing))
        }
    }

    private fun deliver(id: String, rawName: String, destination: String) {
        val fileName = pathResolver.sanitizeFileName(rawName).trim().takeIf { name ->
            name.isNotBlank() && name.any { it != '.' }
        } ?: "download_file"
        val destDir =
            relocateAppPath(destination.ifBlank { pathResolver.getDownloadsDirectory() })
        val fm = NSFileManager.defaultManager
        if (!fm.fileExistsAtPath(destDir)) fm.createDirectoryAtPath(destDir, true, null, null)
        var finalName = fileName
        var destPath = "$destDir/$finalName"
        var n = 1
        while (fm.fileExistsAtPath(destPath)) {
            val stem = fileName.substringBeforeLast('.')
            val ext = fileName.substringAfterLast('.', "")
            finalName = if (ext.isEmpty()) "$stem ($n)" else "$stem ($n).$ext"
            destPath = "$destDir/$finalName"
            n++
        }
        val moved =
            fm.moveItemAtPath(pendingFile(id), destPath, null)
        if (!moved) {
            updateTask(id) {
                it.copy(
                    status = DownloadStatus.ERROR,
                    errorMessage = LocalizationManager.Strings.sysCouldNotSaveFileTo(destDir)
                )
            }
            return
        }
        deleteIfExists(resumeDataPath(id))
        val size = (fm.attributesOfItemAtPath(destPath, null)
            ?.get("NSFileSize") as? NSNumber)?.longValue
            ?: 0L
        updateTask(id) {
            it.copy(
                status = DownloadStatus.COMPLETED,
                fileName = finalName,
                destinationPath = destDir,
                downloadedBytes = size,
                totalBytes = size,
                progress = 1f,
                downloadSpeedBytesPerSec = 0L
            )
        }
    }

    private fun now(): Double = clock.elapsedNow().inWholeMilliseconds / 1000.0

    // ---- NSURLSession delegate ------------------------------------------------------------

    private inner class Delegate : NSObject(), NSURLSessionDownloadDelegateProtocol {

        @ObjCSignatureOverride
        override fun URLSession(
            session: NSURLSession,
            downloadTask: NSURLSessionDownloadTask,
            didWriteData: Long,
            totalBytesWritten: Long,
            totalBytesExpectedToWrite: Long
        ) = locked {
            val id = downloadTask.taskDescription ?: return@locked
            if (!currentOrAdopt(id, downloadTask)) return@locked
            val t = now()
            val prev = speedSamples[id]
            val speed = if (prev != null && t - prev.first >= 0.5) {
                ((totalBytesWritten - prev.second) / (t - prev.first)).toLong().coerceAtLeast(0L)
            } else null
            if (prev == null || speed != null) speedSamples[id] = t to totalBytesWritten
            val total = if (totalBytesExpectedToWrite > 0) totalBytesExpectedToWrite else 0L
            updateTask(id) {
                it.copy(
                    status = DownloadStatus.DOWNLOADING,
                    downloadedBytes = totalBytesWritten,
                    totalBytes = if (total > 0) total else it.totalBytes,
                    progress = if (total > 0) (totalBytesWritten.toFloat() / total).coerceIn(
                        0f,
                        1f
                    ) else it.progress,
                    downloadSpeedBytesPerSec = speed ?: it.downloadSpeedBytesPerSec
                )
            }
        }

        @ObjCSignatureOverride
        override fun URLSession(
            session: NSURLSession,
            downloadTask: NSURLSessionDownloadTask,
            didFinishDownloadingToURL: NSURL
        ) = locked {
            val id = downloadTask.taskDescription ?: return@locked
            if (!currentOrAdopt(id, downloadTask)) return@locked
            val task = tasksState.value[id]
            val response = downloadTask.response as? NSHTTPURLResponse
            val statusCode = response?.statusCode?.toInt()
            if (!backgroundResponseIsFile(statusCode, response?.MIMEType)) {
                updateTask(id) {
                    it.copy(
                        status = DownloadStatus.ERROR,
                        errorMessage = if (statusCode != null && statusCode in 200..299)
                            LocalizationManager.Strings.testLinkWebPage else "HTTP ${statusCode ?: 0}",
                        httpLinkUnavailable = statusCode == null || isHttpLinkUnavailable(statusCode)
                    )
                }
                return@locked
            }
            val suggested = response?.suggestedFilename
            val rawName = task?.fileName?.ifBlank { null }
                ?: suggested
                ?: downloadTask.originalRequest?.URL?.lastPathComponent
                ?: "download_file"
            val fm = NSFileManager.defaultManager
            val pending = pendingFile(id)
            if (!fm.moveItemAtURL(didFinishDownloadingToURL, NSURL.fileURLWithPath(pending), null)) {
                updateTask(id) { it.copy(status = DownloadStatus.ERROR,
                    errorMessage = LocalizationManager.Strings.sysCouldNotSaveFileTo(pending)) }
                return@locked
            }
            val restored = tasksState.value[id]
            if (id !in restoredTasks || restored == null) return@locked
            deliver(id, restored.fileName.ifBlank { rawName }, restored.destinationPath)
        }

        @ObjCSignatureOverride
        override fun URLSession(
            session: NSURLSession,
            task: NSURLSessionTask,
            didCompleteWithError: NSError?
        ) = locked {
            val id = task.taskDescription ?: return@locked
            if (!currentOrAdopt(id, task) || !ownership.finishIfCurrent(id, task.taskIdentifier.toLong())) return@locked
            speedSamples.remove(id)
            val error = didCompleteWithError ?: return@locked // success already handled above
            // code -999 = cancelled: either our pause() (resume data saved) or cancel().
            if (error.code == -999L) return@locked
            val resumeData = error.userInfo["NSURLSessionDownloadTaskResumeData"] as? NSData
            if (hasStrongETag(task)) resumeData?.writeToFile(resumeDataPath(id), atomically = true)
            updateTask(id) {
                it.copy(
                    status = DownloadStatus.ERROR,
                    errorMessage = error.localizedDescription,
                    downloadSpeedBytesPerSec = 0L
                )
            }
        }

        override fun URLSessionDidFinishEventsForBackgroundURLSession(session: NSURLSession) {
            // iOS relaunched us in the background to deliver results; tell it we are done.
            val handler = IosBackgroundSessionBridge.takeCompletion() ?: return
            completionScope.launch {
                try {
                    withTimeoutOrNull(5_000L) {
                        com.michelle.raouf.fetch_jet.feature.queue_manager.QueueManagerRepository.getInstance().flushTaskCache()
                    }
                } finally {
                    dispatch_async(dispatch_get_main_queue()) { handler() }
                }
            }
        }
    }

    private companion object {
        val UNSETTABLE_HEADERS = setOf("cookie", "authorization", "host", "content-length", "connection", "proxy-authorization", "transfer-encoding", "x-fetchjet-header-scope")
        const val USER_AGENT =
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148 FetchJet"
    }
}

internal fun iosPendingDeliveryPath(settings: String, id: String): String =
    "$settings/${id.encodeUtf8().sha256().hex()}.delivery"

actual fun createHttpEngine(
    pathResolver: PathResolver,
    speedLimitProvider: (String) -> Long
): HttpDownloadEngine = IosHybridHttpEngine(pathResolver, speedLimitProvider)
