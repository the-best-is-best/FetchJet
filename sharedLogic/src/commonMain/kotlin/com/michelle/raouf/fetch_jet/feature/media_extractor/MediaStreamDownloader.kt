package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.core.filesystem.PathResolver
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.michelle.raouf.fetch_jet.core.network.NetworkClient
import com.michelle.raouf.fetch_jet.core.network.useNetworkSettings
import com.michelle.raouf.fetch_jet.domain.engine.DownloadEngine
import com.michelle.raouf.fetch_jet.domain.engine.ResumeDeferredException
import com.michelle.raouf.fetch_jet.feature.http_downloader.ServerBusyException
import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.michelle.raouf.fetch_jet.domain.model.RetainedSectionState
import com.michelle.raouf.fetch_jet.domain.model.MediaQualityEntry
import com.michelle.raouf.fetch_jet.domain.model.SubtitleTrack
import com.michelle.raouf.fetch_jet.domain.model.STEP_PREPARING_FILE
import com.michelle.raouf.fetch_jet.domain.model.withoutStalePreparingStep
import com.tbib.kmp_localization.LocalizationManager
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpRedirect
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import com.michelle.raouf.fetch_jet.domain.model.playlistToMeasure
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import com.michelle.raouf.fetch_jet.feature.video_cut.VideoCut
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.Path.Companion.toPath
import com.michelle.raouf.fetch_jet.feature.http_downloader.localDigest
import okio.ByteString.Companion.encodeUtf8
import kotlin.coroutines.coroutineContext

class MediaStreamDownloader(

    internal val pathResolver: PathResolver = PathResolver(),

    internal val speedLimitProvider: (String) -> Long = { 0L }

) : DownloadEngine {
    @kotlin.concurrent.Volatile
    internal var lastHlsError: String? = null

    @kotlin.concurrent.Volatile
    internal var lastSubtitles: List<SubtitleTrack> = emptyList()

    @kotlin.concurrent.Volatile
    var lastInspectDrm: Boolean = false
        internal set

    @kotlin.concurrent.Volatile
    var lastInspectRefused: Boolean = false
        internal set

    /** HTTP/1.1-only client for piece downloads (googlevideo rejects ranged requests over h2). */
    private val streamClients =
        NetworkClient { com.michelle.raouf.fetch_jet.core.network.createStreamHttpClient() }
    internal val streamClient: HttpClient get() = streamClients.current

    private val clients = NetworkClient {
        HttpClient {
            install(HttpRedirect) {
                checkHttpMethod = false
            }
            install(HttpTimeout) {
                requestTimeoutMillis = null
                connectTimeoutMillis = 60000L
                socketTimeoutMillis = 60000L
            }
            useNetworkSettings()
        }
    }
    internal val client: HttpClient get() = clients.current

    override val engineType: EngineType = EngineType.MEDIA_STREAM

    internal val tasksState = MutableStateFlow<Map<String, DownloadTask>>(emptyMap())

    private val lifecycle = Array(64) { Mutex() }
    private fun lock(id: String) = lifecycle[id.hashCode().and(Int.MAX_VALUE) % lifecycle.size]
    internal val activeJobs = MutableStateFlow<Map<String, Job>>(emptyMap())

    internal val hlsClipOffsetsMs = MutableStateFlow<Map<String, Long>>(emptyMap())

    internal val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    internal val desktopUserAgent =

        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    override fun observeTask(taskId: String): Flow<DownloadTask> {

        return MutableStateFlow(tasksState.value[taskId] ?: createEmptyTask(taskId)).asStateFlow()

    }

    fun enqueueTask(task: DownloadTask): DownloadTask {

        tasksState.update { current -> current + (task.id to task) }

        return task

    }

    fun setDestination(taskId: String, destinationPath: String, fileName: String? = null) {
        updateTaskState(taskId) { it.copy(destinationPath = destinationPath, fileName = fileName ?: it.fileName) }
    }

    enum class SectionAction { CHECK, KEEP, TRIM }
    data class SectionRecovery(val action: SectionAction, val message: String, val verified: Boolean = false)

    private data class SectionOffer(
        val task: DownloadTask,
        val file: okio.Path,
        val digest: String,
        val timing: VideoCut.SectionTiming,
        val verified: Boolean = false
    ) {
        fun matches(current: DownloadTask) = task.id == current.id && task.url == current.url &&
            task.originalUrl == current.originalUrl && task.formatId == current.formatId &&
            task.pairedAudioUrl == current.pairedAudioUrl && task.createdAtEpochMs == current.createdAtEpochMs &&
            task.clipStart == current.clipStart && task.clipEnd == current.clipEnd && !current.clipByCutting &&
            task.destinationPath == current.destinationPath && current.fileName == task.fileName &&
            task.selectedClipFormat == current.selectedClipFormat
    }

    private fun DownloadTask.sectionIdentity(digest: String): String =
        listOf(id, createdAtEpochMs.toString(), url, originalUrl, pairedAudioUrl, formatId, fileName, clipStart, clipEnd, digest + selectedClipFormat)
            .joinToString("") { value -> value.orEmpty().length.toString() + ":" + value.orEmpty() }
            .encodeUtf8().sha256().hex()

    private suspend fun verifyFirstFrame(id: String, file: okio.Path, expected: String) {
        if (!matchesClipStart(file, expected)) {
            updateTaskState(id) { it.copy(retainedSection = RetainedSectionState.MISSING_START) }
            error(LocalizationManager.Strings.clipMissingStart)
        }
    }

    private val sectionOffers = MutableStateFlow<Map<String, SectionOffer>>(emptyMap())

    private fun sectionDir(task: DownloadTask): okio.Path {
        require(task.id.isNotBlank() && task.id.all { it.isLetterOrDigit() || it in "_-" })
        return "${pathResolver.getDownloadTempDirectory(task.id, task.destinationPath)}/task_${task.id}".toPath()
    }

    internal suspend fun attemptTailRepair(task: DownloadTask, file: okio.Path, start: Long, length: Long): ClipTailRepair? {
        val dir = sectionDir(task)
        if (start <= 0L || length !in 1L..600_000L || file.parent != dir ||
            file.name != task.fileName || !file.name.endsWith(".mp4", true)) return null
        val sub = dir / "tail-copy-${kotlin.random.Random.nextLong()}"
        AppFileSystem.createDirectory(sub, mustCreate = true)
        var proof: ClipTailRepair? = null
        try {
            proof = repairClipTail(file, sub / file.name, start, length)
            return proof
        } finally {
            if (proof == null) runCatching { deleteRecursively(sub) }
        }
    }

    private suspend fun verifyTailRepair(task: DownloadTask, repair: ClipTailRepair, source: okio.Path) {
        val output = repair.output
        val meta = AppFileSystem.metadataOrNull(output)
        check(repair.source == source && output.name == source.name && output.parent?.parent == sectionDir(task) &&
            output.parent?.name?.matches(Regex("tail-copy--?[0-9]{1,19}")) == true &&
            meta?.isRegularFile == true && meta.symlinkTarget == null &&
            localDigest(source) == repair.sourceDigest && localDigest(output) == repair.outputDigest
        ) { LocalizationManager.Strings.clipSavedFileUnavailable }
    }

    internal suspend fun verifySectionForPublication(expected: DownloadTask, file: okio.Path, repair: ClipTailRepair? = null) {
        val current = checkNotNull(tasksState.value[expected.id])
        val source = current.stagedSection(sectionDir(current))
        val digest = localDigest(source)
        val identity = expected.sectionIdentity(digest)
        check(expected.retainedSection == null && expected.retainedSectionIdentity.isEmpty() &&
            current.retainedSection == RetainedSectionState.UNVERIFIED && !current.clipByCutting &&
            current.status in setOf(DownloadStatus.CONNECTING, DownloadStatus.DOWNLOADING) &&
            current.engineType == EngineType.MEDIA_STREAM && current.destinationPath == expected.destinationPath &&
            current.retainedSectionIdentity == identity && current.sectionIdentity(digest) == identity &&
            (if (repair == null) source == file else repair.output == file)
        ) { LocalizationManager.Strings.clipSavedFileUnavailable }
        if (repair != null) verifyTailRepair(current, repair, source)
    }

    internal suspend fun offerOriginalSection(
        task: DownloadTask,
        file: okio.Path,
        timing: VideoCut.SectionTiming,
        digest: String? = null,
        verified: Boolean = false
    ): Boolean {
        if (file.parent != sectionDir(task) || !AppFileSystem.metadata(file).isRegularFile) return false
        val hash = localDigest(file)
        require(digest == null || hash == digest)
        val offer = SectionOffer(task, file, hash, timing, verified)
        updateTaskState(task.id) { it.copy(retainedSectionIdentity = task.sectionIdentity(hash)) }
        sectionOffers.update { it + (task.id to offer) }
        return true
    }

    internal fun pauseForSectionChoice(id: String, report: VideoCut.SectionTiming, verified: Boolean): String {
        val strings = LocalizationManager.Strings
        val nextState = when {
            verified -> RetainedSectionState.VERIFIED
            report.trimFrames != null -> RetainedSectionState.TRIM_READY
            else -> RetainedSectionState.BOUNDED
        }
        val step = when {
            verified -> "${strings.clipKeepOriginal} · ${report.description()}"
            report.trimFrames != null -> "${strings.clipLocalTrimHint} ${report.description()}"
            else -> "${strings.clipTimingBound} ${report.description()}"
        }
        updateTaskState(id) {
            it.copy(
                status = DownloadStatus.PAUSED,
                errorMessage = null,
                downloadSpeedBytesPerSec = 0L,
                postProcessLabel = null,
                postProcessProgress = -1f,
                currentStepText = step,
                retainedSection = nextState
            )
        }
        return step
    }

    internal suspend fun inspectSection(
        id: String, input: String, start: Long, length: Long?, measured: (VideoCut.SectionTiming) -> Unit
    ): VideoCut.SectionBounds {
        var missingStart = false
        val bounds = VideoCut.sectionBounds(input, start, length, onMissingStart = { missingStart = true }, measured = measured)
        if (missingStart) {
            updateTaskState(id) { it.copy(retainedSection = RetainedSectionState.MISSING_START) }
            throw Exception(LocalizationManager.Strings.clipMissingStart)
        }
        return bounds
    }

    fun sectionRecovery(task: DownloadTask): SectionRecovery? {
        if (task.retainedSection == RetainedSectionState.MISSING_START) return null
        val eligibleStatus = task.status == DownloadStatus.ERROR ||
            (task.status == DownloadStatus.PAUSED && (task.retainedSection != null || sectionOffers.value.containsKey(task.id)))
        if (!eligibleStatus || task.engineType != EngineType.MEDIA_STREAM ||
            task.clipByCutting || !isClipTask(task) || VideoCut.isAudioName(task.fileName)) return null
        val strings = LocalizationManager.Strings
        val offer = sectionOffers.value[task.id]
        if (offer == null) {
            if (task.retainedSection != null || task.retainedSectionIdentity.isNotBlank() ||
                (task.fileName.endsWith(".webm", true) && runCatching { task.legacySection(sectionDir(task)) }.getOrNull() != null)
            ) {
                return SectionRecovery(SectionAction.CHECK, strings.clipCheckSaved)
            }
            val error = task.errorMessage.orEmpty()
            if (task.downloadedBytes <= 0L || (!error.startsWith(strings.clipOriginalUnavailable) &&
                !error.startsWith(strings.clipTimingBound) && !error.startsWith(strings.clipLocalTrimHint))) return null
            return SectionRecovery(SectionAction.CHECK, strings.clipCheckSaved)
        }
        if (!offer.matches(task)) return null
        if (offer.verified) {
            return SectionRecovery(SectionAction.KEEP, "${strings.clipKeepOriginal} · ${offer.timing.description()}", verified = true)
        }
        val trim = offer.timing.trimFrames != null
        val hint = if (trim) strings.clipLocalTrimHint else strings.clipTimingBound
        return SectionRecovery(if (trim) SectionAction.TRIM else SectionAction.KEEP, "$hint ${offer.timing.description()}")
    }

    internal fun canKeepOriginal(task: DownloadTask) = sectionRecovery(task)?.action == SectionAction.KEEP

    internal suspend fun keepOriginalSection(id: String) = recoverSection(id, SectionAction.KEEP)

    suspend fun recoverSection(id: String, choice: SectionAction): Boolean {
        val job = lock(id).withLock {
            val task = tasksState.value[id] ?: return false
            if (sectionRecovery(task)?.action != choice || activeJobs.value[id]?.isActive == true) return false
            val job = scope.async(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                processSection(task, choice)
            }
            activeJobs.update { it + (id to job) }
            job.start()
            job
        }
        return try {
            job.await()
        } catch (e: CancellationException) {
            job.cancel()
            throw e
        }
    }

    private suspend fun processSection(task: DownloadTask, choice: SectionAction): Boolean {
        val id = task.id
        val strings = LocalizationManager.Strings
        val label = if (choice == SectionAction.TRIM) STEP_CUTTING_CLIP else strings.stepCheckingFile
        updateTaskState(id) {
            it.copy(
                status = DownloadStatus.DOWNLOADING, errorMessage = null, postProcessLabel = label,
                retainedSection = it.retainedSection ?: RetainedSectionState.UNVERIFIED
            )
        }
        var temporary: okio.Path? = null
        var stagedFile: okio.Path? = null
        var stagedDigest: String? = null
        return try {
            val dir = sectionDir(task)
            val format = task.clipFormat()
            val file = task.stagedSection(dir)
            stagedFile = file
            val digest = localDigest(file)
            val identity = task.sectionIdentity(digest)
            val saved = task.retainedSectionIdentity
            val pending = saved.substringAfter(':', "").takeIf { it.matches(Regex("[0-9a-f]{64}")) }
            check(saved.isEmpty() || saved == identity || pending != null && choice == SectionAction.CHECK &&
                (saved == "$identity:$pending" || saved == task.sectionIdentity("first:$pending") + ":" + pending)
            ) { strings.clipOriginalUnavailable }
            stagedDigest = digest
            val checkpoint = if (pending == null) identity else "$identity:$pending"
            updateTaskState(id) { it.copy(retainedSectionIdentity = checkpoint) }
            val source = probeClipContainer(file)
            val ready = if (!source.matches(format) || file.name != task.fileName) {
                val sub = dir / "remux-${kotlin.random.Random.nextLong()}"
                AppFileSystem.createDirectory(sub, mustCreate = true)
                temporary = sub
                val out = sub / task.fileName
                copyClipContainer(file, source, out, format)
                out
            } else file
            if (choice == SectionAction.CHECK) {
                if (pending != null) verifyFirstFrame(id, ready, pending)
                validateClipRange(task)
                val start = clipTimeMs(task.clipStart) ?: 0L
                val length = clipTimeMs(task.clipEnd)?.minus(start)
                var measured: VideoCut.SectionTiming? = null
                val bounds = inspectSection(id, ready.toString(), start, length) { measured = it }
                if (bounds == VideoCut.SectionBounds.INVALID && measured == null && ready == file && length != null) {
                    val repair = attemptTailRepair(task, file, start, length)
                    if (repair != null) {
                        temporary = repair.output.parent
                        coroutineContext.ensureActive()
                        val current = checkNotNull(tasksState.value[id])
                        check(current.status == DownloadStatus.DOWNLOADING && current.sectionIdentity(digest) == identity &&
                            current.retainedSectionIdentity == checkpoint && !current.clipByCutting &&
                            current.destinationPath == task.destinationPath && current.engineType == EngineType.MEDIA_STREAM)
                        verifyTailRepair(task, repair, file)
                        val target = "${task.destinationPath}/${repair.output.name}".toPath()
                        check(moveFinishedFileIntoPlace(id, task, repair.output, target, dir.toString(),
                            repair.timing.naturalDifferenceMs))
                        sectionOffers.update { it - id }
                        return true
                    }
                }
                val report = checkNotNull(measured) { strings.clipOriginalUnavailable }
                val verified = bounds == VideoCut.SectionBounds.MATCH
                check(offerOriginalSection(task, file, report, digest, verified = verified))
                coroutineContext.ensureActive()
                pauseForSectionChoice(id, report, verified)
                return true
            }
            val offer = checkNotNull(sectionOffers.value[id])
            require(offer.file == file && digest == offer.digest && offer.matches(task))
            val selected = if (choice == SectionAction.TRIM) {
                val length = checkNotNull(clipTimeMs(task.clipEnd)) - (clipTimeMs(task.clipStart) ?: 0L)
                val sub = dir / "trim-${kotlin.random.Random.nextLong()}"
                AppFileSystem.createDirectory(sub, mustCreate = true)
                temporary = sub
                check(ready == file && format in setOf("mp4", "m4v", "mov")) { strings.clipContainerMismatch }
                val out = sub / task.fileName
                check(VideoCut.cut(file.toString(), out.toString(), 0L, length, {
                    reportPostProcess(id, STEP_CUTTING_CLIP, it.fraction.coerceIn(0f, 0.99f))
                }))
                var result: VideoCut.SectionTiming? = null
                val bounds = VideoCut.sectionBounds(out.toString(), 0L, length) { result = it }
                check(bounds != VideoCut.SectionBounds.INVALID && result?.frames == offer.timing.trimFrames)
                check(probeClipContainer(out).matches(format)) { strings.clipContainerMismatch }
                out
            } else if (ready != file) {
                val start = clipTimeMs(task.clipStart) ?: 0L
                var measured: VideoCut.SectionTiming? = null
                val bounds = VideoCut.sectionBounds(ready.toString(), start, clipTimeMs(task.clipEnd)?.minus(start)) { measured = it }
                check(bounds != VideoCut.SectionBounds.INVALID && measured == offer.timing) { strings.clipOriginalUnavailable }
                ready
            } else file
            coroutineContext.ensureActive()
            val current = checkNotNull(tasksState.value[id])
            check(current.status == DownloadStatus.DOWNLOADING && offer.matches(current))
            val target = "${task.destinationPath}/${selected.name}".toPath()
            check(localDigest(file) == digest)
            check(moveFinishedFileIntoPlace(id, task, selected, target, dir.toString()))
            sectionOffers.update { it - id }
            true
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                temporary?.let { runCatching { deleteRecursively(it) } }
                temporary = null
                updateTaskState(id) {
                    it.copy(
                        status = DownloadStatus.PAUSED,
                        postProcessLabel = null,
                        postProcessProgress = -1f,
                        downloadSpeedBytesPerSec = 0L
                    )
                }
            }
            throw e
        } catch (e: Exception) {
            val preserved = stagedFile != null && stagedDigest != null &&
                runCatching { AppFileSystem.metadataOrNull(stagedFile)?.isRegularFile == true && localDigest(stagedFile) == stagedDigest }
                    .getOrDefault(false)
            if (!preserved) {
                sectionOffers.update { it - id }
            }
            val message = e.message?.takeIf { it.isNotBlank() } ?: strings.videoCutFailed
            updateTaskState(id) {
                if (it.status == DownloadStatus.PAUSED) it else it.copy(
                    status = DownloadStatus.ERROR,
                    postProcessLabel = null,
                    postProcessProgress = -1f,
                    errorMessage = message
                )
            }
            false
        } finally {
            temporary?.let { runCatching { deleteRecursively(it) } }
        }
    }

    override suspend fun start(task: DownloadTask): Result<Unit> = lock(task.id).withLock {
        startLocked(task)
    }

    private suspend fun startLocked(task: DownloadTask): Result<Unit> {
        return try {
            activeJobs.value[task.id]?.let { previous ->
                if (previous.isActive) return Result.success(Unit)
                previous.join()
            }

            val isClip =
                (!task.clipStart.isNullOrBlank() || !task.clipEnd.isNullOrBlank()) && !task.clipByCutting
            val keepSegments = isClip &&
                (task.formatId == HlsDownloader.FORMAT_ID ||
                    (task.formatId.isNullOrBlank() && HlsDownloader.isHlsUrl(task.originalUrl ?: task.url)))
            if (isClip && !keepSegments) {
                val retained = sectionRecovery(task.copy(status = DownloadStatus.ERROR))
                if (retained != null || task.retainedSection != null || task.retainedSectionIdentity.isNotBlank()) {
                    return Result.failure(Exception(retained?.message ?: LocalizationManager.Strings.clipCheckSaved))
                }
            }
            sectionOffers.update { it - task.id }
            if (isClip && !keepSegments) {
                try {
                    deleteRecursively("${pathResolver.getDownloadTempDirectory(task.id, task.destinationPath)}/task_${task.id}".toPath())
                } catch (_: Exception) {
                }
            }
            val fresh = if (isClip) task.copy(
                serverSupportsResume = null,
                chunks = emptyList(),
                connections = 0,
                downloadedBytes = 0L,
                progress = 0f,
                postProcessLabel = null,
                postProcessProgress = -1f,
                currentStepText = null,
                errorMessage = null,
                retainedSection = null,
                retainedSectionIdentity = "",
                clipTimingDifferenceMs = 0L
            ) else task
            enqueueTask(fresh.copy(status = DownloadStatus.QUEUED, downloadSpeedBytesPerSec = 0L))

            val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                executeMediaDownload(task.id)
            }
            activeJobs.update { it + (task.id to job) }
            job.start()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun pause(taskId: String): Result<Unit> = lock(taskId).withLock {
        if (tasksState.value[taskId]?.status == DownloadStatus.COMPLETED) return@withLock Result.success(Unit)
        updateTaskState(taskId) {
            if (it.status == DownloadStatus.COMPLETED) it else it.copy(
                status = DownloadStatus.PAUSED,
                chunks = it.chunks.map { chunk -> chunk.copy(isActive = false) },
                connections = 0,
                downloadSpeedBytesPerSec = 0L
            )
        }
        val currentJob = activeJobs.value[taskId]
        currentJob?.cancel()
        // Wait (briefly) until yt-dlp/ffmpeg is really gone, so an immediate Resume never works
        // on files the old process is still writing. Capped: on iOS the in-app engine cannot
        // be interrupted and an unbounded wait would freeze Pause.
        currentJob?.let { withTimeoutOrNull(3000L) { it.join() } }
        Result.success(Unit)
    }

    /** Cancellation may precede the actual close of the previous native worker. */
    internal fun hasUnfinishedWorker(taskId: String): Boolean =
        activeJobs.value[taskId]?.isCompleted == false

    override suspend fun resume(taskId: String): Result<Unit> = lock(taskId).withLock {
        val currentTask =
            tasksState.value[taskId] ?: return@withLock Result.failure(Exception("Task not found"))
        if (currentTask.status == DownloadStatus.COMPLETED) return@withLock Result.success(Unit)
        if ((currentTask.status == DownloadStatus.PAUSED || currentTask.status == DownloadStatus.ERROR) &&
            hasUnfinishedWorker(taskId)) {
            // Do not report success without starting, or block the queue waiting for a
            // native process to release its files. The scheduler keeps the resume intent.
            return@withLock Result.failure(ResumeDeferredException())
        }
        startLocked(currentTask)
    }

    override suspend fun cancel(taskId: String): Result<Unit> = lock(taskId).withLock {
        activeJobs.value[taskId]?.let {
            it.cancel()
            it.join()
        }
        sectionOffers.update { it - taskId }
        activeJobs.update { it - taskId }
        val destination = tasksState.value[taskId]?.destinationPath
        tasksState.update { current -> current - taskId }
        // The task's scratch folder (yt-dlp .part files, temp copies) is of no use any more.
        try { deleteRecursively("${pathResolver.getDownloadTempDirectory(taskId, destination)}/task_$taskId".toPath()) } catch (_: Exception) {}
        Result.success(Unit)
    }

    internal suspend fun executeMediaDownload(taskId: String) {
        MediaToolsLock.awaitIdle()
        var initialTask = tasksState.value[taskId] ?: return
        hlsClipOffsetsMs.update { it - taskId }
        if (!coroutineContext.isActive || tasksState.value[taskId]?.status == DownloadStatus.PAUSED) {
            return
        }

        updateTaskState(taskId) {
            if (it.status == DownloadStatus.PAUSED) it
            else it.copy(
                status = DownloadStatus.CONNECTING,
                currentStepText = if (it.currentStepText == STEP_PREPARING_FILE) it.currentStepText else "Connecting...",
                errorMessage = null
            )
        }

        val effectiveUrl = resolveEffectiveMediaUrl(initialTask.url)
        val cccSelection = isCccRecordingId(initialTask.formatId)
        val downloadSourceUrl = if (cccSelection) initialTask.url
            else resolveEffectiveMediaUrl(initialTask.originalUrl ?: initialTask.url)
        // Sites where the browser cookie made things worse (see inspectMediaQualities) get none.
        initialTask = initialTask.copy(
            requestHeaders = com.michelle.raouf.fetch_jet.core.network.SiteCookieJar.effective(
                downloadSourceUrl,
                initialTask.requestHeaders
            )
        )

        val fileName = resolveMediaFileName(initialTask, effectiveUrl)
        initialTask = initialTask.copy(fileName = fileName)

        updateTaskState(taskId) {
            it.copy(fileName = fileName)
        }

        val baseCacheDir = pathResolver.getDownloadTempDirectory(taskId, initialTask.destinationPath)
        val cacheDir = "$baseCacheDir/task_$taskId"
        val cacheTargetPath = "$cacheDir/$fileName".toPath()
        val finalTargetPath = "${initialTask.destinationPath}/$fileName".toPath()
        try {
            AppFileSystem.createDirectories(cacheDir.toPath())
        } catch (_: Exception) {
        }

        var downloadedRealFile = false
        var tailRepair: ClipTailRepair? = null

        try {
            val cccRecording = cccDirectRecording(initialTask)
            if (cccSelection && cccRecording == null) throw CccRecordingUnavailable()
            val isClipping = isClipTask(initialTask) && !initialTask.clipByCutting
            val toolInstalled = isMediaExtractorToolInstalled()
            if (cccSelection && isClipping && !toolInstalled)
                throw MediaToolMissingException("Media tool is required to download only a clip.")
            // The section tool gets the exact selected direct URL and no internal CCC format ID.
            val toolTask = if (cccRecording != null) initialTask.copy(formatId = null) else initialTask
            val useOwnHls = initialTask.formatId == HlsDownloader.FORMAT_ID ||
                (HlsDownloader.isHlsUrl(downloadSourceUrl) && initialTask.formatId.isNullOrBlank())
            val sectionVideo = isClipping && !useOwnHls && !VideoCut.isAudioName(fileName)
            if (isClipping) validateClipRange(initialTask)
            if (sectionVideo) initialTask.clipFormat()
            if (toolInstalled || (useOwnHls && isClipping) || cccRecording != null) {
                val currentLimit = speedLimitProvider(taskId)
                // The platform layer names the real steps as soon as yt-dlp has chosen the formats.
                val initialStep = if (isClipping) "Clipping Video..." else "Preparing download..."
                val streams = MultiStreamProgress()
                updateTaskState(taskId) {
                    if (it.status == DownloadStatus.PAUSED) it
                    else it.copy(
                        status = DownloadStatus.DOWNLOADING,
                        currentStepText = initialStep
                    )
                }
                val hlsOutputPath = hlsOutputFor(cacheDir, fileName, cacheTargetPath)
                var directDone = false
                if (!useOwnHls && !isClipping) {
                    directDone = try {
                        downloadWithOwnEngine(
                            taskId,
                            initialTask,
                            downloadSourceUrl,
                            cacheDir,
                            cacheTargetPath.toString(),
                            fileName
                        )
                    } catch (e: CancellationException) {
                        if (tasksState.value[taskId]?.status == DownloadStatus.PAUSED) return
                        throw e
                    } catch (e: Exception) {
                        // Do not switch the selected recording or retry a refused CDN through
                        // another extractor. Resume/retry remains on the selected recording.
                        if (cccRecording != null) throw e
                        if (e is com.michelle.raouf.fetch_jet.feature.http_downloader.LocalWriteFailure) throw e
                        if (e is HlsSegmentFailure) {
                            val savedBytes = tasksState.value[taskId]?.downloadedBytes ?: 0L
                            val retryAfter = (e.cause as? ServerBusyException)?.retryAfterMs
                            if (savedBytes > 0L || retryAfter != null) throw e
                        }
                        com.michelle.raouf.fetch_jet.core.log.AppLog.e("MediaStream: own engine failed, using yt-dlp: ${e.message}")
                        try {
                            AppFileSystem.delete(cacheTargetPath)
                        } catch (_: Exception) {
                        }
                        updateTaskState(taskId) {
                            if (it.status == DownloadStatus.PAUSED) it
                            else it.copy(
                                currentStepText = "yt-dlp fallback · ${
                                    (e.message ?: e::class.simpleName ?: "error").take(
                                        90
                                    )
                                }",
                                chunks = emptyList(),
                                connections = 0,
                                postProcessLabel = null,
                                postProcessProgress = -1f,
                                postProcessStartedAtMs = 0L,
                                totalBytes = 0L,
                                progress = 0f,
                                downloadedBytes = 0L
                            )
                        }
                        false
                    }
                    if (tasksState.value[taskId]?.status == DownloadStatus.PAUSED) return
                    if (cccRecording != null && !directDone) throw CccRecordingUnavailable()
                }

                val firstFrame = if (sectionVideo) {
                    probeClipStart(initialTask, downloadSourceUrl, cacheDir.toPath(), currentLimit)
                } else null
                if (!coroutineContext.isActive || tasksState.value[taskId]?.status == DownloadStatus.PAUSED) return
                val success = if (directDone) true else try {
                    if (useOwnHls) {
                        updateTaskState(taskId) {
                            if (it.status == DownloadStatus.PAUSED) it else it.copy(
                                currentStepText = "Downloading parts…"
                            )
                        }
                        downloadWithOwnHls(
                            taskId,
                            initialTask,
                            downloadSourceUrl,
                            cacheDir,
                            hlsOutputPath
                        )
                    } else {
                        com.michelle.raouf.fetch_jet.core.log.AppLog.d {
                            "MediaStream: yt-dlp download started"
                        }
                        downloadWithYtDlp(
                            taskId, toolTask, downloadSourceUrl, cacheDir, fileName,
                            isClipping, currentLimit, streams
                        )
                    }
                } catch (e: CancellationException) {
                    if (useOwnHls && tasksState.value[taskId]?.status == DownloadStatus.PAUSED) return
                    throw e
                } catch (e: Exception) {
                    if (useOwnHls) throw Exception("HLS: ${e.message}", e)
                    false
                }

                if (tasksState.value[taskId]?.status == DownloadStatus.PAUSED) {
                    return
                }

                // yt-dlp failed (or a merge failed): the cache may still hold an intermediate
                // file like "name.f137.mp4". Do NOT pick it up as the finished download.
                if (!success) {
                    if (isClipping && !useOwnHls) throw sectionFailure(initialTask)
                    if (useOwnHls) throw Exception("HLS: ${lastHlsError ?: "the stream could not be downloaded"}")
                    throw Exception(
                        MediaToolErrors.last(cacheDir)
                            ?.let { "yt-dlp: ${it.removePrefix("ERROR:").trim()}" }
                            ?: "Media tool reported a failure. Check the URL, quality or your network."
                    )
                }

                val hlsClipOffset = hlsClipOffsetsMs.value[taskId]
                var timingDifferenceMs = 0L
                val foundCachePath =
                    (if (sectionVideo) {
                        val pending = firstFrame?.let { initialTask.sectionIdentity("first:$it") + ":" + it }.orEmpty()
                        updateTaskState(taskId) { it.copy(retainedSection = RetainedSectionState.UNVERIFIED,
                            retainedSectionIdentity = pending) }
                        val staged = initialTask.stagedSection(cacheDir.toPath())
                        val identity = initialTask.sectionIdentity(localDigest(staged))
                        updateTaskState(taskId) { it.copy(retainedSectionIdentity =
                            if (firstFrame != null) "$identity:$firstFrame" else identity) }
                        check(staged == cacheTargetPath && probeClipContainer(staged).matches(initialTask.clipFormat())) {
                            LocalizationManager.Strings.clipContainerMismatch
                        }
                        if (firstFrame != null) {
                            verifyFirstFrame(taskId, staged, firstFrame)
                            updateTaskState(taskId) { it.copy(retainedSectionIdentity = identity) }
                        }
                        staged
                    } else if (hlsOutputPath != cacheTargetPath && AppFileSystem.exists(hlsOutputPath)) hlsOutputPath
                    else findFinishedFileInCache(cacheDir, cacheTargetPath, fileName))
                        ?.let { convertAudioIfNeeded(taskId, it, fileName, cacheDir) }
                        ?.let {
                            when {
                                !isClipTask(initialTask) -> it
                                hlsClipOffset != null -> cutClipExactly(taskId, initialTask, it, hlsClipOffset, false)
                                useOwnHls && isClipping -> throw sectionFailure(initialTask)
                                isClipping -> cutClipExactly(
                                    taskId, initialTask, it, clipTimeMs(initialTask.clipStart) ?: 0L, true,
                                    onTailRepair = { proof -> tailRepair = proof }
                                ) { difference -> timingDifferenceMs = difference }
                                else -> cutClipExactly(taskId, initialTask, it, 0L, false)
                            }
                        }
                coroutineContext.ensureActive()
                if (tasksState.value[taskId]?.status == DownloadStatus.PAUSED) return
                if (sectionVideo) {
                    if (tailRepair != null && firstFrame != null) {
                        check(matchesClipStart(checkNotNull(foundCachePath), firstFrame)) {
                            LocalizationManager.Strings.clipOriginalUnavailable
                        }
                    }
                    verifySectionForPublication(initialTask, checkNotNull(foundCachePath), tailRepair)
                }
                coroutineContext.ensureActive()
                downloadedRealFile =
                    moveFinishedFileIntoPlace(
                        taskId,
                        initialTask,
                        foundCachePath,
                        finalTargetPath,
                        cacheDir,
                        timingDifferenceMs
                    )
            }

            // Anything after yt-dlp (HTTP fallback) is a plain download: no merge line.
            if (!downloadedRealFile) {
                updateTaskState(taskId) {
                    it.copy(
                        postProcessLabel = null,
                        postProcessProgress = -1f,
                        postProcessStartedAtMs = 0L
                    )
                }
            }

            if (!coroutineContext.isActive || tasksState.value[taskId]?.status == DownloadStatus.PAUSED) {
                return
            }

            if (!downloadedRealFile) {
                if (isClipTask(initialTask)) throw sectionFailure(initialTask)
                if (cccSelection) throw CccRecordingUnavailable()
                downloadedRealFile = downloadWithHttpFallback(
                    taskId, initialTask, effectiveUrl, cacheDir, cacheTargetPath, finalTargetPath
                )
            }

            if (!downloadedRealFile) {
                throw Exception("Unable to extract direct video stream. The video may be private, age-restricted, or protected.")
            }

            if ((initialTask.subtitleTracks.any { it.isSelected } || initialTask.subtitleLanguages.isNotBlank()) &&
                tasksState.value[taskId]?.status != DownloadStatus.PAUSED
            ) {
                try {
                    processSubtitles(taskId, initialTask)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }
        } catch (e: CancellationException) {
            // Task was paused or cancelled by user. Preserve files and state!
            return
        } catch (e: Exception) {
            if (tasksState.value[taskId]?.status == DownloadStatus.PAUSED) {
                return
            }
            // Keep the task's own cache (yt-dlp .part files resume on retry) and NEVER touch the
            // destination: nothing of this run was written there, and a same-named file the user
            // already had must survive a failed download.

            updateTaskState(taskId) {
                if (it.status == DownloadStatus.PAUSED) it
                else it.copy(
                    status = DownloadStatus.ERROR,
                    postProcessLabel = null,
                    errorMessage = e.message
                        ?: LocalizationManager.Strings.sysDownloadFailedNetwork,
                    downloadSpeedBytesPerSec = 0L
                )
            }
            return
        } finally {
            if (!downloadedRealFile) tailRepair?.output?.parent?.let { runCatching { deleteRecursively(it) } }
        }

        if (downloadedRealFile) {
            updateTaskState(taskId) {
                if (it.status == DownloadStatus.PAUSED) it
                else it.copy(
                    status = DownloadStatus.COMPLETED,
                    progress = 1.0f,
                    downloadSpeedBytesPerSec = 0L,
                    currentStepText = "Completed"
                )
            }
        }
    }

    suspend fun resolveEffectiveMediaUrl(url: String): String {
        val current = redditPostUrl(url) ?: normalizeYouTubeUrl(url.trim())
        if (isRedditShareUrl(current)) {
            val redirect = try {
                kotlinx.coroutines.withTimeoutOrNull(8_000) {
                    val response = client.get(current) { header(HttpHeaders.UserAgent, desktopUserAgent) }
                    canonicalRedditShareTarget(response.call.request.url.toString())
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            return redirect ?: resolveRedditShareInBrowser(current) ?: current
        }
        // Facebook share links: yt-dlp follows them itself (with the right cookies/headers).
        // Resolving them here got a 400 or a generic /watch/live/ page from Facebook, and
        // yt-dlp then saw an "Unsupported URL".
        if (current.contains(
                "facebook.com/share/",
                ignoreCase = true
            ) || current.contains("fb.watch/", ignoreCase = true)
        ) {
            return current.replace("m.facebook.com", "www.facebook.com")
        }
        // facebook.com/watch/live/?ref=…&v=ID (the Live tab) → the plain watch URL yt-dlp knows.
        if (current.contains("facebook.com/", ignoreCase = true)) {
            Regex("""[?&]v=(\d{8,})""").find(current)?.groupValues?.get(1)?.let { id ->
                if (!current.contains("/watch/?v=")) return "https://www.facebook.com/watch/?v=$id"
            }
        }
        val isRedirectLink = current.contains("m.facebook.com/", ignoreCase = true) ||
                current.contains("tiktok.com/t/", ignoreCase = true) ||
                current.contains("vm.tiktok.com/", ignoreCase = true) ||
                current.contains("vt.tiktok.com/", ignoreCase = true)

        if (!isRedirectLink) return current

        return try {
            val response: HttpResponse = client.get(current) {
                header(HttpHeaders.UserAgent, desktopUserAgent)
                header(
                    HttpHeaders.Accept,
                    "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
                )
            }
            val finalUrl = response.call.request.url.toString()
            // A Facebook "redirect" to a page without a video id (/watch/live/?ref=…) is useless:
            // keep the link the user gave and let yt-dlp resolve it.
            if (finalUrl.contains("facebook.com", ignoreCase = true) &&
                !Regex("""\d{8,}""").containsMatchIn(finalUrl.substringAfter("facebook.com"))
            ) return current
            if (finalUrl.isNotBlank() && !finalUrl.contains("/login") && !finalUrl.contains("checkpoint")) {
                if (finalUrl.contains("m.facebook.com")) {
                    finalUrl.replace("m.facebook.com", "www.facebook.com")
                } else {
                    finalUrl
                }
            } else {
                val body = response.bodyAsText()
                val canonicalMatch = Regex(
                    """<link\s+rel=["']canonical["']\s+href=["']([^"']+)["']""",
                    RegexOption.IGNORE_CASE
                ).find(body)
                    ?: Regex(
                        """<meta\s+property=["']og:url["']\s+content=["']([^"']+)["']""",
                        RegexOption.IGNORE_CASE
                    ).find(body)
                val canonical = canonicalMatch?.groupValues?.get(1)?.let { cleanEscapedUrl(it) }
                if (!canonical.isNullOrBlank() && !canonical.contains("/login") && !canonical.contains(
                        "checkpoint"
                    )
                ) {
                    if (canonical.contains("m.facebook.com")) canonical.replace(
                        "m.facebook.com",
                        "www.facebook.com"
                    ) else canonical
                } else {
                    current
                }
            }
        } catch (_: Exception) {
            current
        }
    }

    internal var mediaCounter = 0L

    internal fun timeSourceMs(): Long {

        mediaCounter++

        return mediaCounter * 10000L + kotlin.random.Random.nextLong(1000L, 9999L)

    }

    internal fun updateTaskState(taskId: String, transform: (DownloadTask) -> DownloadTask) {
        tasksState.update { current ->
            val existing = current[taskId] ?: return@update current
            var next = transform(existing).withoutStalePreparingStep()
            // The post-processing line only exists while the task is running.
            if (next.postProcessLabel != null && next.status != DownloadStatus.DOWNLOADING &&
                next.status != DownloadStatus.CONNECTING
            ) {
                next = next.copy(
                    postProcessLabel = null,
                    postProcessProgress = -1f,
                    postProcessStartedAtMs = 0L
                )
            }
            current + (taskId to next)
        }
    }

    /** The size of the quality's stream from its own parts (sound included), or -1. */
    suspend fun measuredStreamSize(
        quality: MediaQualityEntry,
        pageUrl: String,
        requestHeaders: Map<String, String>
    ): Long {
        val playlist = quality.playlistToMeasure ?: return -1L
        val supplied = if (requestHeaders.keys.any { it.equals(HttpHeaders.Referrer, true) }) requestHeaders
        else requestHeaders + (HttpHeaders.Referrer to (quality.referer ?: pageUrl))
        val headers = HlsDownloader.headersFor(pageUrl, playlist, supplied)
        val started = kotlin.time.TimeSource.Monotonic.markNow()
        val bytes = kotlinx.coroutines.withTimeoutOrNull(15_000L) {
            try {
                val picture = HlsDownloader.sampledBytes(client, playlist, headers)
                val sound = quality.audioUrl?.takeIf { it != playlist }
                    ?.let { HlsDownloader.sampledBytes(client, it, HlsDownloader.headersFor(playlist, it, headers)) } ?: 0L
                if (picture > 0L && sound >= 0L) picture + sound else -1L
            } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                throw e
            } catch (_: Exception) {
                -1L
            }
        } ?: -1L
        com.michelle.raouf.fetch_jet.core.log.AppLog.d {
            "Inspect: stream size of ${quality.formatId} (stream ${quality.streamFormatId}): " +
                    "listed ${quality.size}, from its parts $bytes in ${started.elapsedNow().inWholeMilliseconds}ms"
        }
        return bytes
    }

    private suspend fun sizesOfWhatDownloads(
        qualities: List<MediaQualityEntry>,
        pageUrl: String,
        requestHeaders: Map<String, String>
    ): List<MediaQualityEntry> {
        // One link answers for all: a site that refuses its plain files refuses each of them.
        val file = qualities.firstOrNull { it.streamSize > 0L && it.directUrl.startsWith("http") }
            ?: return qualities
        val status = kotlinx.coroutines.withTimeoutOrNull(5_000L) {
            try {
                client.prepareGet(file.directUrl) {
                    requestHeaders.forEach { (name, value) -> header(name, value) }
                    if (requestHeaders.keys.none { it.equals(HttpHeaders.Referrer, true) }) {
                        header(HttpHeaders.Referrer, pageUrl)
                    }
                    header(HttpHeaders.Range, "bytes=0-0")
                }.execute { response ->
                    val type = response.headers[HttpHeaders.ContentType]
                    if (response.status.value < 400 && com.michelle.raouf.fetch_jet.domain.model.looksLikeNotMedia(type)) 415
                    else response.status.value
                }
            } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
        com.michelle.raouf.fetch_jet.core.log.AppLog.d {
            "Inspect: file link of ${file.formatId} answered $status; file ${file.size} bytes, stream ~${file.streamSize} bytes"
        }
        return if (status != null && status >= 400) com.michelle.raouf.fetch_jet.domain.model.showStreamSizes(qualities)
        else qualities
    }

    suspend fun inspectMediaQualities(
        url: String,
        requestHeaders: Map<String, String> = emptyMap()
    ): List<MediaQualityEntry> {
        lastSubtitles = emptyList()
        lastInspectDrm = false
        lastInspectRefused = false
        MediaRefusal.clear()
        if (com.michelle.raouf.fetch_jet.feature.http_downloader.isFtpLink(url)) return emptyList()
        if (FACEBOOK_STORY.containsMatchIn(url)) return emptyList()
        SiteBusy.check(url)
        if (MediaDrm.looksLikeDash(url) && MediaDrm.isProtected(client, url.trim(), requestHeaders)) {
            lastInspectDrm = true
            return emptyList()
        }
        // CCC public events first: no platform tool, cookies, page scraper or second retry.
        // Authenticated/captured requests keep the existing route.
        if (useCccPrimary(url, requestHeaders)) {
            MediaSubtitleStore.clear(url)
            val qualities = inspectCccOrFallback(url, requestHeaders, ::fetchCccMetadata) {
                MediaToolsLock.awaitIdle()
                if (!isMediaExtractorToolInstalled()) throw MediaToolMissingException(
                    "Media tool is required for fallback. Open Settings > Media tools."
                )
                val found = inspectPlatformQualities(url.trim(), requestHeaders)
                lastSubtitles = MediaSubtitleStore.last(url)
                found
            }
            return checkNotNull(qualities)
        }
        // A playlist link (.m3u8): FetchJet's own HLS engine reads the renditions itself. The
        // CDNs that block yt-dlp / ffmpeg (Cloudflare on Udemy...) let this client through.
        inspectHlsVariants(url, requestHeaders)?.let { return it }

        MediaToolsLock.awaitIdle()
        val effectiveUrl = resolveEffectiveMediaUrl(url)

        val list = mutableListOf<MediaQualityEntry>()

        var currentIndex = 0
        var toolMissing: MediaToolMissingException? = null

        try {
            val titleStarted = kotlin.time.TimeSource.Monotonic.markNow()
            val resolvedTitle = try {
                if (isYouTubeUrl(effectiveUrl)) fetchYouTubeTitle(effectiveUrl) else fetchGenericMediaTitle(
                    effectiveUrl
                )
            } catch (_: Exception) {
                null
            }
            com.michelle.raouf.fetch_jet.core.log.AppLog.d { "Inspect: title fetch ${titleStarted.elapsedNow().inWholeMilliseconds}ms" }

            // 0. Try platform-specific quality inspector (e.g. yt-dlp on Desktop)

            // The browser's Cookie/Referer help on sites that need a login (Udemy) but can make
            // others serve a page the extractor cannot read (Facebook, logged in). Try with the
            // headers first, then without them.
            val platformQualities = try {
                inspectPlatformWithCookieRetry(effectiveUrl, requestHeaders)
            } catch (e: MediaToolMissingException) {
                com.michelle.raouf.fetch_jet.core.log.AppLog.e("Inspect: ${e.message}")
                toolMissing = e
                emptyList()
            }
            lastSubtitles = MediaSubtitleStore.last(effectiveUrl)

            if (platformQualities.isNotEmpty()) return withTitleAndDuration(
                sizesOfWhatDownloads(platformQualities, effectiveUrl, requestHeaders),
                resolvedTitle
            )

            // The extractor named this site as one it will never serve: reading the page for a
            // stream would only invent a quality that fails when the download starts.
            val refusal = listOf(lastMediaInspectionError(), MediaRefusal.lastError())
                .firstOrNull { MediaRefusal.errorSaysRefused(it) }
            if (refusal != null) {
                if (MediaDrm.errorSaysDrm(refusal)) lastInspectDrm = true else lastInspectRefused = true
                return emptyList()
            }
            if (redditPostUrl(effectiveUrl) != null) return emptyList()

            currentIndex = if (isYouTubeUrl(effectiveUrl)) {
                inspectYouTubeFallbacks(effectiveUrl, list, currentIndex)
            } else {
                inspectWebPage(effectiveUrl, resolvedTitle, list, currentIndex)
            }
        } catch (e: SiteBusyException) {
            throw e
        } catch (_: Exception) {
        }

        list.removeAll { it.directUrl.contains("watch?v=") || it.directUrl.contains("youtu.be/") }

        if (list.isEmpty()) {
            val fallbackUrl = resolveAnyValidYouTubeStream(effectiveUrl)

            if (!fallbackUrl.isNullOrBlank()) {
                list.add(
                    MediaQualityEntry(
                        index = 0,
                        qualityLabel = "720p (HD - MP4)",
                        directUrl = fallbackUrl,
                        format = "mp4",
                        size = -1L,
                        isSelected = true
                    )
                )
            }
        }

        val resolvedTitle = try {
            if (isYouTubeUrl(effectiveUrl)) fetchYouTubeTitle(effectiveUrl) else fetchGenericMediaTitle(
                effectiveUrl
            )
        } catch (_: Exception) {
            null
        }

        if (resolvedTitle != null) {
            for (i in list.indices) {
                if (list[i].videoTitle.isNullOrBlank()) {
                    list[i] = list[i].copy(videoTitle = resolvedTitle)
                }
            }
        }

        if (list.isNotEmpty() && list.none { it.isSelected }) {
            list[0] = list[0].copy(isSelected = true)
        }

        if (list.isEmpty()) {
            val inside = MediaUrls.streamInside(url)
            if (inside != null) {
                val headers = if (requestHeaders.keys.any { it.equals("Referer", true) }) requestHeaders
                else requestHeaders + ("Referer" to url)
                val found = inspectMediaQualities(inside, headers)
                if (found.isNotEmpty()) return found.map {
                    it.copy(originalUrl = it.originalUrl ?: inside, referer = url)
                }
            }
            toolMissing?.let { throw it }
        }
        return list
    }

    internal fun createEmptyTask(taskId: String): DownloadTask {

        return DownloadTask(

            id = taskId,

            url = "",

            fileName = "",

            destinationPath = "",

            engineType = EngineType.MEDIA_STREAM

        )

    }

    fun getAllTasksFlow(): StateFlow<Map<String, DownloadTask>> = tasksState.asStateFlow()

    internal fun deleteRecursively(path: okio.Path) {
        try {
            if (!AppFileSystem.exists(path)) return
            val metadata = AppFileSystem.metadataOrNull(path)
            if (metadata?.isDirectory == true) {
                AppFileSystem.listOrNull(path)?.forEach { child ->
                    deleteRecursively(child)
                }
            }
            AppFileSystem.delete(path)
        } catch (_: Exception) {
        }
    }
}

/** "HH:MM:SS", "MM:SS" or plain seconds -> seconds; null when unreadable. */
internal fun parseTimeToSecondsOrNull(t: String): Double? {
    val parts = t.trim().split(':').map { it.trim() }
    if (parts.any { it.isEmpty() || it.toDoubleOrNull() == null }) return null
    return when (parts.size) {
        1 -> parts[0].toDouble()
        2 -> parts[0].toDouble() * 60 + parts[1].toDouble()
        3 -> parts[0].toDouble() * 3600 + parts[1].toDouble() * 60 + parts[2].toDouble()
        else -> null
    }
}

/** Facebook story pages: yt-dlp has no extractor for them, the browser's captured video is the way. */
private val FACEBOOK_STORY = Regex("""^https?://([\w-]+\.)?facebook\.com/stories/""", RegexOption.IGNORE_CASE)
