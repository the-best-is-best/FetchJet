package com.michelle.raouf.fetch_jet.feature.queue_manager

import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.core.filesystem.PathResolver
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.michelle.raouf.fetch_jet.core.network.DownloadNetworkMonitor
import com.michelle.raouf.fetch_jet.core.network.DownloadNetworkPolicy
import com.michelle.raouf.fetch_jet.core.network.platformDownloadNetworkMonitor
import com.michelle.raouf.fetch_jet.core.notification.DownloadNotificationManager
import com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings
import com.michelle.raouf.fetch_jet.core.util.verifyFileChecksum
import com.michelle.raouf.fetch_jet.feature.hidden.HiddenFiles
import com.michelle.raouf.fetch_jet.feature.hidden.HiddenStore
import com.michelle.raouf.fetch_jet.feature.hidden.logName
import com.michelle.raouf.fetch_jet.feature.hidden.shownName
import com.michelle.raouf.fetch_jet.domain.engine.ResumeDeferredException
import com.michelle.raouf.fetch_jet.domain.model.DownloadErrorAction
import com.michelle.raouf.fetch_jet.domain.model.DownloadErrorClassifier
import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.michelle.raouf.fetch_jet.domain.model.canResume
import com.michelle.raouf.fetch_jet.domain.model.isPausableInBatch
import com.michelle.raouf.fetch_jet.domain.model.isResumableInBatch
import com.michelle.raouf.fetch_jet.feature.http_downloader.HttpDownloadEngine
import com.michelle.raouf.fetch_jet.feature.http_downloader.HttpChunkDownloader
import com.michelle.raouf.fetch_jet.feature.http_downloader.HttpLinkReplacement
import com.michelle.raouf.fetch_jet.feature.http_downloader.canReplaceHttpLink
import com.michelle.raouf.fetch_jet.feature.http_downloader.probeLinkReplacement
import com.michelle.raouf.fetch_jet.feature.http_downloader.replacementSourcePage
import com.michelle.raouf.fetch_jet.feature.http_downloader.createHttpEngine
import com.michelle.raouf.fetch_jet.feature.media_extractor.MediaStreamDownloader
import com.michelle.raouf.fetch_jet.feature.media_extractor.sectionSizeSeed
import com.michelle.raouf.fetch_jet.feature.media_extractor.HlsDownloader
import com.michelle.raouf.fetch_jet.feature.media_extractor.addSubtitlesToFinished
import com.michelle.raouf.fetch_jet.feature.torrent_engine.TorrentDownloader
import com.tbib.kmp_localization.LocalizationManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.Path.Companion.toPath
import kotlin.concurrent.Volatile

class QueueManagerRepository internal constructor(
    val pathResolver: PathResolver,
    val detectLinkTypeUseCase: DetectLinkTypeUseCase,
    val notificationManager: DownloadNotificationManager,
    private val networkMonitor: DownloadNetworkMonitor,
    private val wifiOnlyPreference: StateFlow<Boolean>,
    private val clockMs: () -> Long
) {

    constructor(
        pathResolver: PathResolver = PathResolver(),
        detectLinkTypeUseCase: DetectLinkTypeUseCase = DetectLinkTypeUseCase(),
        notificationManager: DownloadNotificationManager = DownloadNotificationManager()
    ) : this(
        pathResolver = pathResolver,
        detectLinkTypeUseCase = detectLinkTypeUseCase,
        notificationManager = notificationManager,
        networkMonitor = platformDownloadNetworkMonitor(),
        wifiOnlyPreference = BehaviorSettings.wifiOnlyDownloads,
        clockMs = ::nowEpochMs
    )

    companion object {
        private val defaultInstance by lazy { QueueManagerRepository() }

        fun getInstance(): QueueManagerRepository = defaultInstance
    }

    // Lives in the app's settings folder, not in the user's Downloads (where it was
    // visible, synced by OneDrive, and held signed URLs). Old location is migrated once.
    private val persistencePath by lazy {
        val newPath = "${pathResolver.getSettingsDirectory()}/tasks_cache.json".toPath()
        val oldPath = "${pathResolver.getDownloadsDirectory()}/kortex_tasks_cache.json".toPath()
        try {
            if (!AppFileSystem.exists(newPath) && AppFileSystem.exists(oldPath)) {
                AppFileSystem.copy(oldPath, newPath)
                AppFileSystem.delete(oldPath)
            }
        } catch (_: Exception) {
        }
        newPath
    }
    private val persistenceLock = Mutex()
    private val protectionWarning by lazy {
        TaskProtectionWarning("${pathResolver.getSettingsDirectory()}/task_protection_warning".toPath())
    }
    val secureStorageWarning get() = protectionWarning.active
    private var hasSeenTasks = false

    private val _globalDownloadSpeedLimit = MutableStateFlow(0L)
    val globalDownloadSpeedLimit: StateFlow<Long> = _globalDownloadSpeedLimit.asStateFlow()

    private val _globalUploadSpeedLimit = MutableStateFlow(0L)

    fun setGlobalDownloadSpeedLimit(limit: Long) {
        _globalDownloadSpeedLimit.value = limit
    }

    fun setGlobalUploadSpeedLimit(limit: Long) {
        _globalUploadSpeedLimit.value = limit
    }

    val httpEngine: HttpDownloadEngine = createHttpEngine(
        pathResolver = pathResolver,
        speedLimitProvider = { taskId -> getEffectiveDownloadLimit(taskId) }
    )
    val torrentEngine: TorrentDownloader = TorrentDownloader(
        downloadSpeedLimitProvider = { taskId -> getEffectiveDownloadLimit(taskId) },
        uploadSpeedLimitProvider = { taskId -> getEffectiveUploadLimit(taskId) }
    )
    val mediaEngine: MediaStreamDownloader = MediaStreamDownloader(
        speedLimitProvider = { taskId -> getEffectiveDownloadLimit(taskId) }
    )

    internal fun getAllCurrentTasks(): List<DownloadTask> {
        val httpTasks = httpEngine.getAllTasksFlow().value.values
        val torrentTasks = torrentEngine.getAllTasksFlow().value.values
        val mediaTasks = mediaEngine.getAllTasksFlow().value.values
        return (httpTasks + torrentTasks + mediaTasks).toList()
    }

    fun getEffectiveDownloadLimit(taskId: String): Long {
        val allTasks = getAllCurrentTasks()
        val task = allTasks.firstOrNull { it.id == taskId }
        val taskLimit = task?.maxDownloadSpeedBytesPerSec ?: 0L
        val configuredLimit = _globalDownloadSpeedLimit.value
        val onlyInUse = configuredLimit > 0L &&
                com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings.speedLimitOnlyInUse.value
        val globalLimit = com.michelle.raouf.fetch_jet.core.power.effectiveLimit(
            configuredLimit,
            onlyInUse,
            if (onlyInUse) com.michelle.raouf.fetch_jet.core.power.UserIdle.idleMs() else null
        )

        if (globalLimit <= 0L && taskLimit <= 0L) return 0L

        val activeTasks = allTasks.filter {
            it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.CONNECTING
        }
        // The global limit is shared by priority weight: High gets the biggest slice, Low the
        // smallest (High:Normal:Low = 3:2:1). Recomputed live, so changing a running download's
        // priority re-splits the speed at once without pausing anything.
        val priorityWeight = { p: Int -> if (p > 0) 3L else if (p < 0) 1L else 2L }
        val totalWeight = activeTasks.sumOf { priorityWeight(it.priority) }.coerceAtLeast(1L)
        val myWeight = priorityWeight(task?.priority ?: 0)
        val perTaskGlobal =
            if (globalLimit > 0L) maxOf(16 * 1024L, globalLimit * myWeight / totalWeight) else 0L

        return when {
            taskLimit > 0L && perTaskGlobal > 0L -> minOf(taskLimit, perTaskGlobal)
            taskLimit > 0L -> taskLimit
            perTaskGlobal > 0L -> perTaskGlobal
            else -> 0L
        }
    }

    fun getEffectiveUploadLimit(taskId: String): Long {
        val allTasks = getAllCurrentTasks()
        val task = allTasks.firstOrNull { it.id == taskId }
        val taskLimit = task?.maxUploadSpeedBytesPerSec ?: 0L
        val globalLimit = _globalUploadSpeedLimit.value

        if (globalLimit <= 0L && taskLimit <= 0L) return 0L

        val activeTasks = allTasks.filter {
            it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.CONNECTING
        }
        val activeCount = maxOf(1, activeTasks.size)
        val perTaskGlobal =
            if (globalLimit > 0L) maxOf(16 * 1024L, globalLimit / activeCount) else 0L

        return when {
            taskLimit > 0L && perTaskGlobal > 0L -> minOf(taskLimit, perTaskGlobal)
            taskLimit > 0L -> taskLimit
            perTaskGlobal > 0L -> perTaskGlobal
            else -> 0L
        }
    }

    internal val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val taskSequence = MutableStateFlow(0L)

    internal fun generateUniqueTaskId(): String {
        val sequence = taskSequence.updateAndGet { it + 1 }
        val randomNum = kotlin.random.Random.nextLong(100000L, 999999L)
        return "task_${sequence}_$randomNum"
    }

    // ---- Queue & schedule ------------------------------------------------------------------
    // Downloads that wait (for their start time, or for a free slot) live here, not in an
    // engine: an engine only ever sees a download when it really starts.

    /** Waiting downloads, by id. */
    internal val pendingTasks = MutableStateFlow<Map<String, DownloadTask>>(emptyMap())

    private val queueSettingsFile get() = "${pathResolver.getSettingsDirectory()}/queue.properties".toPath()

    private val _maxConcurrentDownloads = MutableStateFlow(loadMaxConcurrent())

    /** How many downloads run at the same time; 0 = no limit. */
    val maxConcurrentDownloads: StateFlow<Int> = _maxConcurrentDownloads.asStateFlow()

    fun setMaxConcurrentDownloads(count: Int) {
        _maxConcurrentDownloads.value = count.coerceIn(0, 20)
        try {
            queueSettingsFile.parent?.let { AppFileSystem.createDirectories(it) }
            AppFileSystem.write(queueSettingsFile) {
                writeUtf8("# FetchJet queue settings\n")
                writeUtf8("maxConcurrentDownloads=${_maxConcurrentDownloads.value}\n")
            }
        } catch (_: Exception) {
        }
        pumpQueue()
    }

    private fun loadMaxConcurrent(): Int = try {
        if (!AppFileSystem.exists(queueSettingsFile)) 3
        else AppFileSystem.read(queueSettingsFile) { readUtf8() }.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith("maxConcurrentDownloads=") }
            ?.substringAfter('=')?.trim()?.toIntOrNull()?.coerceIn(0, 20) ?: 3
    } catch (_: Exception) {
        3
    }

    /** Downloads the engines are running (or starting) now. */
    private fun runningCount(): Int = getAllCurrentTasks().count {
        it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.CONNECTING ||
            it.status == DownloadStatus.QUEUED ||
            (it.engineType == EngineType.MEDIA_STREAM &&
                (it.status == DownloadStatus.PAUSED || it.status == DownloadStatus.ERROR) &&
                mediaEngine.hasUnfinishedWorker(it.id))
    }

    private fun hasFreeSlot(): Boolean {
        val max = _maxConcurrentDownloads.value
        return max <= 0 || runningCount() < max
    }

    /**
     * Paused / failed downloads that "Resume all" put back in line: they stay paused in their
     * engine until the queue gives them a slot, then they continue from where they stopped.
     */
    private val resumeQueue = MutableStateFlow<Set<String>>(emptySet())
    private val policyPausedTasks = MutableStateFlow<Set<String>>(emptySet())
    private val scheduleNowMs = MutableStateFlow(clockMs())

    private val pumpLock = Mutex()
    private val actions = Mutex()
    // Guarded by pumpLock. Only set for an orderly desktop process exit.
    private var desktopExiting = false
    private val foregroundSchedulingAllowed = MutableStateFlow(true)

    private fun isNetworkTransferAllowed(): Boolean =
        DownloadNetworkPolicy.allowsTransfer(wifiOnlyPreference.value, networkMonitor.currentSnapshot())

    internal fun enforceNetworkPolicyNow() {
        scope.launch { applyNetworkPolicy(isNetworkTransferAllowed()) }
    }

    private fun observeNetworkPolicy() {
        scope.launch {
            combine(wifiOnlyPreference, networkMonitor.snapshot) { wifiOnly, snapshot ->
                DownloadNetworkPolicy.allowsTransfer(wifiOnly, snapshot)
            }.distinctUntilChanged().conflate().collect { allowed ->
                applyNetworkPolicy(allowed)
            }
        }
    }

    private fun promoteEligiblePolicyPausedLocked(now: Long): Boolean {
        val currentIds = policyPausedTasks.value
        if (currentIds.isEmpty()) return false
        val engineTasks = getAllCurrentTasks().associateBy { it.id }
        val manual = manualPauses.value
        val nextPolicy = mutableSetOf<String>()
        val toResume = mutableSetOf<String>()
        for (id in currentIds) {
            val task = engineTasks[id] ?: continue
            if (id in manual) continue
            if (task.status != DownloadStatus.PAUSED && task.status != DownloadStatus.ERROR) continue
            if (task.scheduledAtMs > now) {
                nextPolicy.add(id)
            } else if (task.canResumeInBatch(now)) {
                toResume.add(id)
            }
        }
        val changed = nextPolicy != currentIds
        if (changed) policyPausedTasks.value = nextPolicy
        if (toResume.isNotEmpty()) resumeQueue.update { it + toResume }
        return changed
    }

    private suspend fun applyNetworkPolicy(allowed: Boolean) {
        actions.withLock {
            val currentlyAllowed = allowed && isNetworkTransferAllowed()
            if (!currentlyAllowed) {
                var policyChanged = false
                val activeIds = pumpLock.withLock {
                    val queued = resumeQueue.getAndUpdate { emptySet() }
                        .filter { it !in manualPauses.value }
                    if (queued.isNotEmpty()) {
                        policyPausedTasks.update { it + queued }
                        policyChanged = true
                    }
                    getAllCurrentTasks().filter {
                        it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.CONNECTING ||
                            it.status == DownloadStatus.QUEUED
                    }.map { it.id }.distinct()
                }
                val pausedIds = coroutineScope {
                    activeIds.map { id ->
                        async { id.takeIf { pauseEngine(it).isSuccess } }
                    }.awaitAll().filterNotNull()
                }
                if (pausedIds.isNotEmpty()) {
                    pumpLock.withLock {
                        val engineTasks = getAllCurrentTasks().associateBy { it.id }
                        val manual = manualPauses.value
                        val confirmed = pausedIds.filter { id ->
                            val t = engineTasks[id]
                            t != null && t.status == DownloadStatus.PAUSED && id !in manual
                        }
                        if (confirmed.isNotEmpty()) {
                            policyPausedTasks.update { it + confirmed }
                            policyChanged = true
                        }
                    }
                }
                if (policyChanged || policyPausedTasks.value.isNotEmpty()) {
                    flushTaskCache()
                }
            } else {
                var policyChanged = false
                var shouldPump = false
                pumpLock.withLock {
                    if (!isNetworkTransferAllowed()) return@withLock
                    policyChanged = promoteEligiblePolicyPausedLocked(clockMs())
                    shouldPump = pendingTasks.value.isNotEmpty() || resumeQueue.value.isNotEmpty()
                }
                if (policyChanged) flushTaskCache()
                if (shouldPump) pumpQueue()
            }
        }
    }

    /** Starts waiting downloads whose time has come, while there are free slots (oldest first). */
    private fun pumpQueue() {
        scope.launch {
            var policyChanged = false
            pumpLock.withLock {
                if (desktopExiting || !foregroundSchedulingAllowed.value || !isNetworkTransferAllowed()) return@withLock
                val now = clockMs()
                policyChanged = promoteEligiblePolicyPausedLocked(now)
                val engineTasks = getAllCurrentTasks().associateBy { it.id }
                val due = dueQueueOrder(
                    pendingTasks.value.values, resumeQueue.value.mapNotNull { engineTasks[it] }, now
                )
                for (task in due) {
                    if (!foregroundSchedulingAllowed.value || !isNetworkTransferAllowed() || !hasFreeSlot()) break
                    val taken = pendingTasks.getAndUpdate { it - task.id }[task.id]
                    if (taken != null) {
                        startOnEngine(taken)
                    } else if (task.id in resumeQueue.value) {
                        val current = getAllCurrentTasks().firstOrNull { it.id == task.id }
                        if (current == null || !canResumeInBatchAt(current, now)) {
                            resumeQueue.update { it - task.id }
                            continue
                        }
                        val resumed = resumeOnEngine(current)
                        if (resumed.isFailure) {
                            val error = checkNotNull(resumed.exceptionOrNull())
                            if (error is ResumeDeferredException) break
                            resumeQueue.update { it - task.id }
                            markStartFailure(current, error)
                            continue
                        }
                        // Some engines can acknowledge a Resume while their previous
                        // worker is still releasing resources. Keep this task in line
                        // until its status acknowledges dispatch; later tasks must not
                        // overtake it or spend the same dispatch slot.
                        val latest = getAllCurrentTasks().firstOrNull { it.id == task.id }
                        if (latest != null && latest.status == DownloadStatus.PAUSED) break
                        resumeQueue.update { it - task.id }
                    }
                }
                // Use the latest snapshot, not the one from before committing starts.
                val latestTasks = getAllCurrentTasks().associateBy { it.id }
                resumeQueue.update { ids ->
                    ids.filterTo(mutableSetOf()) { id ->
                        val t = latestTasks[id]
                        t != null && id !in manualPauses.value &&
                            (t.status == DownloadStatus.PAUSED || t.status == DownloadStatus.ERROR)
                    }
                }
            }
            if (policyChanged) flushTaskCache()
        }
    }

    private suspend fun resumeOnEngine(task: DownloadTask): Result<Unit> = try {
        when (task.engineType) {
            EngineType.HTTP_DIRECT -> httpEngine.resume(task.id)
            EngineType.BITTORRENT -> torrentEngine.resume(task.id)
            EngineType.MEDIA_STREAM -> mediaEngine.resume(task.id)
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private val lockedTaskHeaders = MutableStateFlow<Map<String, PersistedTask>>(emptyMap())
    private val manualPauses = MutableStateFlow<Set<String>>(emptySet())

    private fun DownloadTask.isVisibleForGlobalBatch(): Boolean =
        !hidden && !HiddenStore.state.value.hides(this)

    fun canPauseInBatch(task: DownloadTask): Boolean = task.isPausableInBatch(clockMs())

    fun canResumeInBatch(task: DownloadTask): Boolean = canResumeInBatchAt(task, clockMs())

    private fun canResumeInBatchAt(task: DownloadTask, now: Long): Boolean =
        task.id !in manualPauses.value &&
            task.isResumableInBatch(now) &&
            (task.engineType != EngineType.MEDIA_STREAM || mediaEngine.sectionRecovery(task) == null)

    private fun DownloadTask.canResumeInBatch(now: Long = clockMs()) = canResumeInBatchAt(this, now)

    fun pauseAll() = pauseGroup(null)

    fun resumeAll() = resumeGroup(null)

    internal fun pauseGroup(ids: Collection<String>?) {
        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            pauseGroupNow(ids)
        }
    }

    private suspend fun pauseGroupNow(
        ids: Collection<String>?,
        parallel: Boolean = false,
        includeHidden: Boolean = false
    ) {
        val selected = ids?.toSet()
        actions.withLock {
            kotlinx.coroutines.yield()
            var pausedWaiting = false
            val active = pumpLock.withLock {
                val now = clockMs()
                val visiblePending = pendingTasks.value.values.filter {
                    (selected != null || it.scheduledAtMs <= now) &&
                        (selected != null || includeHidden || it.isVisibleForGlobalBatch())
                }
                val engineMap = getAllCurrentTasks().associateBy { it.id }
                val allowedResumeIds = resumeQueue.value.filter { id ->
                    selected != null || includeHidden || engineMap[id]?.isVisibleForGlobalBatch() == true
                }
                val activeEngineIds = engineMap.values.filter {
                    (it.isPausableInBatch(now) || (selected != null && it.status == DownloadStatus.QUEUED)) &&
                        (selected != null || includeHidden || it.isVisibleForGlobalBatch())
                }.map { it.id }
                val targetPolicyIds = if (selected != null) selected
                else if (includeHidden) null
                else (engineMap.values.filter { it.isVisibleForGlobalBatch() }.map { it.id } +
                    visiblePending.map { it.id }).toSet()
                policyPausedTasks.update { current ->
                    if (targetPolicyIds == null) emptySet() else current - targetPolicyIds
                }
                val idsToPause = visiblePending.map { it.id } + allowedResumeIds + activeEngineIds
                idsToPause.distinct().filter { id ->
                    if (selected != null && id !in selected) return@filter false
                    val waited = pauseWaiting(id)
                    if (waited) pausedWaiting = true
                    !waited
                }
            }
            if (parallel) coroutineScope { active.forEach { id -> launch { pauseEngine(id) } } }
            else active.forEach { pauseEngine(it) }
            if ((active.isNotEmpty() || pausedWaiting) && !parallel) flushTaskCache()
        }
    }

    /** Android's data-sync foreground budget has expired. Freeze dispatch immediately. */
    fun blockForegroundScheduling() { foregroundSchedulingAllowed.value = false }

    /** Reopening the app replenishes the OS budget; previously paused tasks stay paused. */
    fun resumeForegroundScheduling() {
        foregroundSchedulingAllowed.value = true
        pumpQueue()
    }

    /** Await actual pause and persist resumable data, not just a launched pause operation. */
    suspend fun pauseAndFlushForForegroundTimeout() {
        try { pauseGroupNow(null, parallel = true, includeHidden = true) } finally { flushTaskCache() }
    }

    internal fun resumeGroup(ids: Collection<String>?) {
        val selected = ids?.toSet()
        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            actions.withLock {
                kotlinx.coroutines.yield()
                var flushNeeded = false
                var shouldPump = false
                pumpLock.withLock {
                    val now = clockMs()
                    val eligible = getAllCurrentTasks().filter {
                        (selected == null && it.isVisibleForGlobalBatch() || (selected != null && it.id in selected)) &&
                            canResumeInBatchAt(it, now)
                    }.map { it.id }
                    if (!isNetworkTransferAllowed()) {
                        if (eligible.isNotEmpty()) {
                            policyPausedTasks.update { it + eligible }
                            resumeQueue.update { it - eligible.toSet() }
                            flushNeeded = true
                        }
                    } else {
                        if (eligible.isNotEmpty()) {
                            policyPausedTasks.update { it - eligible.toSet() }
                            resumeQueue.update { it + eligible }
                        }
                        shouldPump = true
                    }
                }
                if (flushNeeded) flushTaskCache()
                if (shouldPump) pumpQueue()
            }
        }
    }

    private fun markStartFailure(task: DownloadTask, e: Throwable) {
        // A failed start must preserve the latest known progress, not an older
        // queue snapshot. Do not overwrite a download that finished meanwhile.
        val current = getAllCurrentTasks().firstOrNull { it.id == task.id } ?: task
        if (current.status == DownloadStatus.COMPLETED) return
        val failed = current.copy(
            status = DownloadStatus.ERROR,
            errorMessage = e.message ?: LocalizationManager.Strings.sysCouldNotStart
        )
        when (task.engineType) {
            EngineType.HTTP_DIRECT -> httpEngine.enqueueTask(failed)
            EngineType.BITTORRENT -> torrentEngine.enqueueTask(failed)
            EngineType.MEDIA_STREAM -> mediaEngine.enqueueTask(failed)
        }
    }

    private suspend fun startOnEngine(task: DownloadTask) {
        val fresh = task.copy(
            status = DownloadStatus.QUEUED,
            scheduledAtMs = 0L,
            waitingInQueue = false,
            queuePosition = 0
        )
        val result = try {
            when (fresh.engineType) {
                EngineType.HTTP_DIRECT -> httpEngine.start(fresh)
                EngineType.BITTORRENT -> torrentEngine.start(fresh)
                EngineType.MEDIA_STREAM -> mediaEngine.start(fresh)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
        result.onFailure { e -> markStartFailure(fresh, e) }
    }

    /** Checksum verdicts overlaid onto the engine tasks (true = match, false = mismatch). */
    private val _checksumResults = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    private class ExtractState(val fraction: Float, val startedAt: Long)
    private val extractState = MutableStateFlow<Map<String, ExtractState>>(emptyMap())
    private val scanState = MutableStateFlow<Map<String, Long>>(emptyMap())
    private val scanResults = MutableStateFlow<Map<String, String>>(emptyMap())
    private val checksumVerifyingIds = mutableSetOf<String>()

    private val networkBlockedFlow = combine(wifiOnlyPreference, networkMonitor.snapshot) { wifiOnly, snapshot ->
        !DownloadNetworkPolicy.allowsTransfer(wifiOnly, snapshot)
    }.distinctUntilChanged()

    private val rawTasksFlow: kotlinx.coroutines.flow.Flow<List<DownloadTask>> = combine(
        httpEngine.getAllTasksFlow(),
        torrentEngine.getAllTasksFlow(),
        mediaEngine.getAllTasksFlow(),
        pendingTasks,
        resumeQueue
    ) { httpTasks, torrentTasks, mediaTasks, pending, resumeIds ->
        val now = clockMs()
        val inLine = (httpTasks.values + torrentTasks.values + mediaTasks.values).filter {
            it.id in resumeIds && (it.status == DownloadStatus.PAUSED || it.status == DownloadStatus.ERROR)
        }
        val dueOrder = dueQueueOrder(pending.values, inLine, now)
            .mapIndexed { i, t -> t.id to i + 1 }.toMap()
        val waiting = pending.values.map {
            it.copy(
                status = DownloadStatus.QUEUED,
                waitingInQueue = true,
                queuePosition = dueOrder[it.id] ?: 0
            )
        }
        val inLineIds = inLine.map { it.id }.toSet()
        val engineTasks = (httpTasks.values + torrentTasks.values + mediaTasks.values).map {
            if (it.id in inLineIds) it.copy(
                status = DownloadStatus.QUEUED,
                waitingInQueue = true,
                errorMessage = null,
                queuePosition = dueOrder[it.id] ?: 0
            ) else it
        }
        (engineTasks + waiting)
            .sortedByDescending { it.createdAtEpochMs }
    }

    private val duePendingIdsFlow = combine(pendingTasks, scheduleNowMs) { pending, now ->
        pending.values.filter { it.scheduledAtMs <= now }.mapTo(mutableSetOf()) { it.id }
    }.distinctUntilChanged()

    private val baseTasksFlow: kotlinx.coroutines.flow.Flow<List<DownloadTask>> = combine(
        rawTasksFlow,
        networkBlockedFlow,
        policyPausedTasks,
        duePendingIdsFlow
    ) { tasks, blocked, policyIds, duePendingIds ->
        if (!blocked) tasks
        else {
            val now = clockMs()
            tasks.map { task ->
                val waitingForWifi = when {
                    task.waitingInQueue -> task.scheduledAtMs <= now || task.id in duePendingIds
                    task.id in policyIds && (task.status == DownloadStatus.PAUSED || task.status == DownloadStatus.ERROR) -> true
                    else -> false
                }
                if (waitingForWifi) task.copy(waitingForWifi = true) else task
            }
        }
    }

    private val overlaidTasksFlow = combine(
        baseTasksFlow,
        _checksumResults,
        extractState,
        scanState,
        scanResults
    ) { tasks, results, extracting, scanning, scanned ->
        val withChecksums =
            if (results.isEmpty() && scanned.isEmpty()) tasks
            else tasks.map {
                val checked = if (it.id in results) it.copy(checksumVerified = results[it.id]) else it
                scanned[it.id]?.let { verdict -> checked.copy(scanResult = verdict) } ?: checked
            }
        if (extracting.isEmpty() && scanning.isEmpty()) withChecksums
        else withChecksums.map { task ->
            scanning[task.id]?.let { since ->
                return@map task.copy(
                    postProcessLabel = LocalizationManager.Strings.scanningState,
                    postProcessProgress = -1f,
                    postProcessStartedAtMs = since
                )
            }
            val state = extracting[task.id] ?: return@map task
            task.copy(
                postProcessLabel = LocalizationManager.Strings.extractingState((state.fraction * 100).toInt()),
                postProcessProgress = state.fraction,
                postProcessStartedAtMs = state.startedAt
            )
        }
    }

    val allTasksFlow: StateFlow<List<DownloadTask>> = combine(
        overlaidTasksFlow,
        HiddenStore.state,
        HiddenWork.leaving
    ) { tasks, hiddenState, leaving ->
        if (hiddenState.ids.isEmpty() && hiddenState.playlists.isEmpty()) tasks
        else tasks.map {
            when {
                it.id in leaving -> {
                    val origin = HiddenStore.originOf(it.id)
                    if (origin != null && HiddenFiles.isPrivate(pathResolver, it.destinationPath)) it.copy(destinationPath = origin) else it
                }
                hiddenState.hides(it) -> it.copy(hidden = true)
                else -> it
            }
        }
    }.stateIn(
        scope = scope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    val visibleTasksFlow: StateFlow<List<DownloadTask>> = allTasksFlow
        .map { tasks -> tasks.filter { !it.hidden } }
        .stateIn(scope = scope, started = SharingStarted.Eagerly, initialValue = emptyList())

    fun currentVisibleTasks(): List<DownloadTask> {
        val waiting = pendingTasks.value
        val resuming = resumeQueue.value
        val hiddenState = HiddenStore.state.value
        return (waiting.values + getAllCurrentTasks()).distinctBy { it.id }
            .filter { !it.hidden && !hiddenState.hides(it) }
            .map {
                if (it.id in resuming && (it.status == DownloadStatus.PAUSED || it.status == DownloadStatus.ERROR))
                    it.copy(status = DownloadStatus.QUEUED)
                else it
            }
    }

    private val _archiveEvents = kotlinx.coroutines.flow.MutableSharedFlow<com.michelle.raouf.fetch_jet.feature.archive_extract.ArchiveEvent>(extraBufferCapacity = 16)

    /** One event per archive the app opened (or failed to open) after its download finished. */
    val archiveEvents: kotlinx.coroutines.flow.SharedFlow<com.michelle.raouf.fetch_jet.feature.archive_extract.ArchiveEvent> =
        _archiveEvents.asSharedFlow()

    private val _scanEvents = kotlinx.coroutines.flow.MutableSharedFlow<com.michelle.raouf.fetch_jet.feature.file_scan.ScanEvent>(extraBufferCapacity = 16)

    val scanEvents: kotlinx.coroutines.flow.SharedFlow<com.michelle.raouf.fetch_jet.feature.file_scan.ScanEvent> =
        _scanEvents.asSharedFlow()

    private val unfinishedSeen = mutableSetOf<String>()
    private val extractingIds = MutableStateFlow<Set<String>>(emptySet())

    private val activeRunningTaskIds = mutableSetOf<String>()
    private val completedNotifiedTaskIds = mutableSetOf<String>()
    private val runningPlaylists = mutableMapOf<String, String>()

    /**
     * One notice when every video of a playlist that ran in this session is done (finished or
     * failed), instead of one per video. A list paused or still waiting is not done yet.
     */
    private fun notifyFinishedPlaylists(tasks: List<DownloadTask>) {
        for (task in tasks) {
            if (task.playlistId.isNotEmpty() &&
                (task.status == DownloadStatus.DOWNLOADING || task.status == DownloadStatus.CONNECTING)
            ) runningPlaylists[task.playlistId] = task.playlistTitle
        }
        val finished = runningPlaylists.keys.filter { id ->
            tasks.filter { it.playlistId == id }.all { it.status == DownloadStatus.COMPLETED || it.status == DownloadStatus.ERROR }
        }
        for (id in finished) {
            val title = runningPlaylists.remove(id).orEmpty()
            val members = tasks.filter { it.playlistId == id }
            if (members.isEmpty()) continue
            if (members.all { it.hidden }) continue
            val done = members.count { it.status == DownloadStatus.COMPLETED }
            val failed = members.size - done
            val text = com.michelle.raouf.fetch_jet.feature.media_extractor.playlistDoneText(title, done, failed)
            println("Playlist done: $title ($done finished, $failed failed)")
            com.michelle.raouf.fetch_jet.core.notification.SystemNotice.show(
                "playlist-$id", LocalizationManager.Strings.sysPlaylistDoneTitle, text
            )
        }
    }

    internal val hideLock = Mutex()

    internal val finishWatch = MutableStateFlow<Map<String, String>>(emptyMap())

    init {
        HiddenStore.ensureLoaded()
        observeTasksForNotifications()
        observeArchiveExtraction()
        observeChecksumVerification()
        loadAndRestoreTasks()
        observeNetworkPolicy()
        observeTasksForPersistence()
        observeHiddenTasks()
        // Starts queued / scheduled downloads when a slot frees up or their time comes.
        scope.launch {
            while (true) {
                delay(1000)
                if (pendingTasks.value.isNotEmpty() || resumeQueue.value.isNotEmpty() || policyPausedTasks.value.isNotEmpty()) {
                    scheduleNowMs.value = clockMs()
                    pumpQueue()
                }
            }
        }
        scope.launch {
            combine(
                httpEngine.getAllTasksFlow(),
                torrentEngine.getAllTasksFlow(),
                mediaEngine.getAllTasksFlow()
            ) { http, torrent, media ->
                var running = 0
                for (map in arrayOf(http, torrent, media)) {
                    for (t in map.values) {
                        if (t.status == DownloadStatus.DOWNLOADING || t.status == DownloadStatus.CONNECTING ||
                            t.status == DownloadStatus.QUEUED
                        ) running++
                    }
                }
                running
            }.distinctUntilChanged().collect {
                if ((pendingTasks.value.isNotEmpty() || resumeQueue.value.isNotEmpty()) && hasFreeSlot()) pumpQueue()
            }
        }
    }

    private fun observeTasksForNotifications() {
        scope.launch {
            allTasksFlow.collect { tasks ->
                val currentTaskIds = tasks.map { it.id }.toSet()

                val removedTaskIds = activeRunningTaskIds.filter { it !in currentTaskIds }
                removedTaskIds.forEach { taskId ->
                    notificationManager.cancelNotification(taskId)
                    activeRunningTaskIds.remove(taskId)
                    completedNotifiedTaskIds.remove(taskId)
                }

                tasks.forEach { task ->
                    if (task.hidden) {
                        if (activeRunningTaskIds.remove(task.id)) notificationManager.cancelNotification(task.id)
                        return@forEach
                    }
                    if (task.status == DownloadStatus.DOWNLOADING || task.status == DownloadStatus.CONNECTING) {
                        activeRunningTaskIds.add(task.id)
                        completedNotifiedTaskIds.remove(task.id)
                        val percent = (task.progress * 100).toInt()
                        val speedStr = formatSpeed(task.downloadSpeedBytesPerSec)
                        val name = task.fileName.ifBlank {
                            com.michelle.raouf.fetch_jet.feature.http_downloader.displayUrl(task.url).substringAfterLast("/")
                        }
                        notificationManager.showOrUpdateNotification(
                            taskId = task.id,
                            fileName = name,
                            progressPercent = percent,
                            speedText = speedStr,
                            downloadedBytes = task.downloadedBytes,
                            totalBytes = task.totalBytes
                        )
                    } else if (task.status == DownloadStatus.COMPLETED) {
                        if (task.playlistId.isNotEmpty() && activeRunningTaskIds.contains(task.id)) {
                            completedNotifiedTaskIds.add(task.id)
                            activeRunningTaskIds.remove(task.id)
                            notificationManager.cancelNotification(task.id)
                        } else if (activeRunningTaskIds.contains(task.id) && !completedNotifiedTaskIds.contains(
                                task.id
                            )
                        ) {
                            completedNotifiedTaskIds.add(task.id)
                            activeRunningTaskIds.remove(task.id)
                            val name = task.fileName.ifBlank {
                            com.michelle.raouf.fetch_jet.feature.http_downloader.displayUrl(task.url).substringAfterLast("/")
                        }
                            notificationManager.showOrUpdateNotification(
                                taskId = task.id,
                                fileName = name,
                                progressPercent = 100,
                                speedText = "Completed",
                                downloadedBytes = task.totalBytes,
                                totalBytes = task.totalBytes
                            )
                        }
                    } else if (activeRunningTaskIds.remove(task.id)) {
                        // Paused, failed, back in line (QUEUED / IDLE): no longer downloading.
                        notificationManager.cancelNotification(task.id)
                    }
                }
                notifyFinishedPlaylists(tasks)
            }
        }
    }

    /**
     * When a download with a user-supplied checksum finishes, hash the file once and publish the
     * verdict (true = match, false = mismatch) into [_checksumResults], which allTasksFlow overlays.
     * Runs once per task; a restored task that already has a stored verdict is left alone.
     */
    private fun observeArchiveExtraction() {
        scope.launch {
            allTasksFlow.collect { tasks ->
                for (task in tasks) {
                    if (task.status == DownloadStatus.ERROR && task.scanResult == null && task.id !in scanResults.value &&
                        task.errorMessage?.contains(com.michelle.raouf.fetch_jet.feature.file_scan.ANTIVIRUS_BLOCKED_ERROR) == true
                    ) {
                        scanResults.update { it + (task.id to com.michelle.raouf.fetch_jet.feature.file_scan.ScanOutcome.THREAT.code) }
                        _scanEvents.tryEmit(
                            com.michelle.raouf.fetch_jet.feature.file_scan.ScanEvent(
                                task.fileName, com.michelle.raouf.fetch_jet.feature.file_scan.ScanOutcome.THREAT, "blocked while downloading"
                            )
                        )
                    }
                    if (task.status != DownloadStatus.COMPLETED) {
                        unfinishedSeen.add(task.id)
                        continue
                    }
                    if (!unfinishedSeen.remove(task.id)) continue
                    if (task.engineType == EngineType.BITTORRENT || task.fileName.isBlank()) continue
                    runCatching {
                        com.michelle.raouf.fetch_jet.feature.file_scan.FileScanner.markFromInternet(
                            task.destinationPath.trimEnd('/', '\\') + "/" + task.fileName,
                            if (task.hidden) "" else task.url,
                            if (task.hidden) null else task.originalUrl ?: task.requestHeaders.entries.firstOrNull { it.key.equals("Referer", true) }?.value
                        )
                    }
                    val scan = com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings.scanFiles.value &&
                            com.michelle.raouf.fetch_jet.feature.file_scan.FileScanner.supported
                    val target = extractTargetFor(task, tasks)
                    val extract = com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings.extractArchives.value && target != null
                    if (!scan && !extract) continue
                    scope.launch {
                        val outcome = if (scan) scanFinished(task) else null
                        val unsafe = outcome == com.michelle.raouf.fetch_jet.feature.file_scan.ScanOutcome.THREAT ||
                                outcome == com.michelle.raouf.fetch_jet.feature.file_scan.ScanOutcome.BLOCKED
                        if (extract && !unsafe && target != null) {
                            extractFinished(
                                target,
                                quietIfIncomplete = com.michelle.raouf.fetch_jet.feature.archive_extract.ArchiveExtractor.isVolume(target.fileName)
                            )
                        }
                    }
                }
            }
        }
    }

    private suspend fun scanFinished(task: DownloadTask): com.michelle.raouf.fetch_jet.feature.file_scan.ScanOutcome? {
        if (task.id in scanState.value) return null
        scanState.update { it + (task.id to com.michelle.raouf.fetch_jet.core.util.currentEpochMs()) }
        try {
            val path = task.destinationPath.trimEnd('/', '\\') + "/" + task.fileName
            val result = try {
                com.michelle.raouf.fetch_jet.feature.file_scan.FileScanner.scan(
                    path,
                    task.url,
                    com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings.scanCommand.value
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                com.michelle.raouf.fetch_jet.feature.file_scan.ScanResult(
                    com.michelle.raouf.fetch_jet.feature.file_scan.ScanOutcome.FAILED, e.message ?: "error"
                )
            }
            com.michelle.raouf.fetch_jet.core.log.AppLog.d { "Scan ${task.logName()}: ${result.outcome.code} ${if (task.hidden) "" else result.detail}" }
            scanResults.update { it + (task.id to result.outcome.code) }
            _scanEvents.emit(
                com.michelle.raouf.fetch_jet.feature.file_scan.ScanEvent(task.shownName(), result.outcome, if (task.hidden) "" else result.detail)
            )
            return result.outcome
        } finally {
            scanState.update { it - task.id }
        }
    }

    private fun extractTargetFor(task: DownloadTask, tasks: List<DownloadTask>): DownloadTask? {
        val set = com.michelle.raouf.fetch_jet.feature.archive_extract.ArchiveExtractor.volumeSet(task.fileName)
        if (set == null) return task.takeIf { com.michelle.raouf.fetch_jet.feature.archive_extract.ArchiveTasks.isArchive(it) }
        val folder = task.destinationPath.trimEnd('/', '\\')
        val parts = tasks.filter {
            it.destinationPath.trimEnd('/', '\\') == folder &&
                    com.michelle.raouf.fetch_jet.feature.archive_extract.ArchiveExtractor.volumeSet(it.fileName) == set
        }
        if (parts.any { it.status != DownloadStatus.COMPLETED }) return null
        val numbers = parts.mapNotNull { com.michelle.raouf.fetch_jet.feature.archive_extract.ArchiveExtractor.volumeNumber(it.fileName) }.toSet()
        if (numbers.isEmpty() || (1..numbers.max()).any { it !in numbers }) return null
        return parts.firstOrNull { com.michelle.raouf.fetch_jet.feature.archive_extract.ArchiveExtractor.volumeNumber(it.fileName) == 1 }
            ?.takeIf { com.michelle.raouf.fetch_jet.feature.archive_extract.ArchiveTasks.isArchive(it) }
    }

    private suspend fun extractFinished(
        task: DownloadTask,
        openWhenDone: Boolean = false,
        password: String? = null,
        quietIfIncomplete: Boolean = false,
    ) {
        if (task.id in extractingIds.value) return
        extractingIds.update { it + task.id }
        val startedAt = com.michelle.raouf.fetch_jet.core.util.currentEpochMs()
        extractState.update { it + (task.id to ExtractState(0f, startedAt)) }
        try {
            val path = (task.destinationPath.trimEnd('/', '\\') + "/" + task.fileName).toPath()
            if (!quietIfIncomplete) {
                _archiveEvents.emit(com.michelle.raouf.fetch_jet.feature.archive_extract.ArchiveEvent(task.shownName(), 0, null, started = true))
            }
            val event = try {
                val result = com.michelle.raouf.fetch_jet.feature.archive_extract.ArchiveExtractor.extract(
                    path, password = password, place = com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings.extractPlace.value
                ) { fraction ->
                    val shown = extractState.value[task.id]?.fraction ?: 0f
                    if (fraction - shown >= 0.01f || fraction >= 1f) {
                        extractState.update { it + (task.id to ExtractState(fraction, startedAt)) }
                    }
                }
                result.items.forEach { markExtracted(task, it) }
                if (!task.hidden && com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings.trashArchiveAfterExtract.value &&
                    com.michelle.raouf.fetch_jet.core.filesystem.SystemTrash.isSupported
                ) {
                    com.michelle.raouf.fetch_jet.core.filesystem.SystemTrash.moveToTrash(path.toString())
                }
                com.michelle.raouf.fetch_jet.feature.archive_extract.ArchiveEvent(task.shownName(), result.files, null, destination = result.destination)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                com.michelle.raouf.fetch_jet.core.log.AppLog.d { "Extract failed for ${task.logName()}: ${if (task.hidden) e::class.simpleName else e.message}" }
                com.michelle.raouf.fetch_jet.feature.archive_extract.ArchiveEvent(
                    task.shownName(), 0,
                    (e.message ?: "error").let {
                        if (task.hidden && it != com.michelle.raouf.fetch_jet.feature.archive_extract.ArchiveExtractor.MISSING_PART) "error" else it
                    },
                    taskId = task.id,
                    needsPassword = e is com.michelle.raouf.fetch_jet.feature.archive_extract.ArchivePasswordException,
                    wrongPassword = (e as? com.michelle.raouf.fetch_jet.feature.archive_extract.ArchivePasswordException)?.wrong == true,
                )
            }
            if (quietIfIncomplete && event.error == com.michelle.raouf.fetch_jet.feature.archive_extract.ArchiveExtractor.MISSING_PART) return
            _archiveEvents.emit(event)
            if (openWhenDone && event.error == null && event.destination.isNotBlank()) {
                try {
                    pathResolver.openFileLocation(event.destination)
                } catch (_: Throwable) {
                }
            }
        } finally {
            extractingIds.update { it - task.id }
            extractState.update { it - task.id }
        }
    }

    private fun markExtracted(task: DownloadTask, destination: String) {
        val page = if (task.hidden) null else task.originalUrl ?: task.requestHeaders.entries.firstOrNull { it.key.equals("Referer", true) }?.value
        val source = if (task.hidden) "" else task.url
        val top = destination.toPath()
        runCatching { com.michelle.raouf.fetch_jet.feature.file_scan.FileScanner.markFromInternet(top.toString(), source, page) }
        val isFolder = runCatching {
            com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem.metadataOrNull(top)?.isDirectory == true
        }.getOrDefault(false)
        if (!isFolder) return
        runCatching {
            com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem.listRecursively(top).forEach { path ->
                runCatching { com.michelle.raouf.fetch_jet.feature.file_scan.FileScanner.markFromInternet(path.toString(), source, page) }
            }
        }
    }

    /** The Extract button: opens a finished archive now, whatever the "extract when they finish" setting says. */
    fun extractNow(taskId: String, password: String? = null) {
        val task = allTasksFlow.value.firstOrNull { it.id == taskId } ?: return
        if (!com.michelle.raouf.fetch_jet.feature.archive_extract.ArchiveTasks.isArchive(task)) return
        scope.launch { extractFinished(task, openWhenDone = true, password = password) }
    }

    private fun observeChecksumVerification() {
        scope.launch {
            allTasksFlow.collect { tasks ->
                tasks.forEach { task ->
                    val needsCheck = task.status == DownloadStatus.COMPLETED &&
                            !task.expectedChecksum.isNullOrBlank() &&
                            task.checksumVerified == null &&
                            task.id !in _checksumResults.value &&
                            task.id !in checksumVerifyingIds
                    if (needsCheck) {
                        checksumVerifyingIds.add(task.id)
                        val path = task.destinationPath.trimEnd('/', '\\') + "/" + task.fileName
                        scope.launch {
                            val ok = verifyFileChecksum(path, task.expectedChecksum)
                            if (ok != null) _checksumResults.update { it + (task.id to ok) }
                        }
                    }
                }
            }
        }
    }

    suspend fun inspectMediaQualities(
        url: String,
        requestHeaders: Map<String, String> = emptyMap()
    ): List<com.michelle.raouf.fetch_jet.domain.model.MediaQualityEntry> {
        val started = kotlin.time.TimeSource.Monotonic.markNow()
        com.michelle.raouf.fetch_jet.core.log.AppLog.d { "Inspect: begin $url" }
        return mediaEngine.inspectMediaQualities(url, requestHeaders).also { list ->
            com.michelle.raouf.fetch_jet.core.log.AppLog.d {
                "Inspect: end in ${started.elapsedNow().inWholeMilliseconds}ms, ${list.size} qualities"
            }
            if (!com.michelle.raouf.fetch_jet.feature.media_extractor.isPublicCccEvent(url) && list.isNotEmpty() && list.any { it.directUrl != url.trim() }) LearnedMediaHosts.learn(url)
        }
    }

    suspend fun measuredStreamSize(
        quality: com.michelle.raouf.fetch_jet.domain.model.MediaQualityEntry,
        pageUrl: String,
        requestHeaders: Map<String, String>
    ): Long = mediaEngine.measuredStreamSize(quality, pageUrl, requestHeaders)

    /** The last [inspectMediaQualities] gave nothing because the video is DRM-protected. */
    val lastInspectDrm: Boolean
        get() = mediaEngine.lastInspectDrm ||
                com.michelle.raouf.fetch_jet.feature.media_extractor.MediaDrm.errorSaysDrm(
                    com.michelle.raouf.fetch_jet.feature.media_extractor.lastMediaInspectionError()
                )

    /** The last [inspectMediaQualities] gave nothing because the extractor refuses this site for good. */
    val lastInspectRefused: Boolean
        get() = mediaEngine.lastInspectRefused

    /** Subtitle tracks the last [inspectMediaQualities] found (for the Add dialog). */
    val lastMediaSubtitles: List<com.michelle.raouf.fetch_jet.domain.model.SubtitleTrack>
        get() = mediaEngine.lastSubtitles

    /** The subtitle tracks the page of a finished video offers now (fresh links). */
    suspend fun inspectSubtitlesOf(task: DownloadTask): List<com.michelle.raouf.fetch_jet.domain.model.SubtitleTrack> {
        val page = task.originalUrl?.takeIf { it.isNotBlank() } ?: task.url
        if (page.startsWith("fjenc1:")) throw IllegalStateException("The link of this download cannot be read on this device")
        inspectMediaQualities(page, task.requestHeaders)
        return mediaEngine.lastSubtitles
    }

    suspend fun addSubtitles(
        taskId: String,
        tracks: List<com.michelle.raouf.fetch_jet.domain.model.SubtitleTrack>,
        onTrackDone: (Int) -> Unit = {}
    ): com.michelle.raouf.fetch_jet.feature.media_extractor.SubtitleAddResult? {
        val task = allTasksFlow.value.firstOrNull { it.id == taskId } ?: return null
        val result = mediaEngine.addSubtitlesToFinished(task, tracks, onTrackDone)
        if (result.added.isNotEmpty()) {
            val current = allTasksFlow.value.firstOrNull { it.id == taskId } ?: task
            val addedKeys = result.added.map { it.langCode to it.isAuto }.toSet()
            val merged = current.subtitleTracks.filter { (it.langCode to it.isAuto) !in addedKeys } +
                    result.added.map { it.copy(isSelected = true) }
            val changed = current.copy(subtitleTracks = merged)
            when (current.engineType) {
                EngineType.HTTP_DIRECT -> httpEngine.enqueueTask(changed)
                EngineType.BITTORRENT -> Unit
                EngineType.MEDIA_STREAM -> mediaEngine.enqueueTask(changed)
            }
        }
        return result
    }

    /** Mutate the waiting task only while the pump cannot hand it to an engine. */
    private fun editQueuedTask(taskId: String, transform: (DownloadTask) -> DownloadTask): Boolean {
        val pending = pendingTasks.value[taskId] ?: return false
        pendingTasks.update { it + (taskId to transform(pending)) }
        return true
    }

    /** Subtitle languages a media task picks up when it downloads (playlist "Add language"). */
    fun setSubtitleLanguages(taskId: String, languages: String) {
        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            pumpLock.withLock {
                if (!editQueuedTask(taskId) { it.copy(subtitleLanguages = languages) })
                    mediaEngine.updateTaskState(taskId) { it.copy(subtitleLanguages = languages) }
            }
        }
    }

    /** The videos of a playlist / channel link (null = not a playlist). */
    suspend fun inspectPlaylist(
        url: String,
        headers: Map<String, String> = emptyMap()
    ): com.michelle.raouf.fetch_jet.feature.media_extractor.MediaPlaylist? =
        com.michelle.raouf.fetch_jet.feature.media_extractor.routeImageAlbum(
            url,
            external = { com.michelle.raouf.fetch_jet.feature.media_extractor.inspectExternalGalleryAlbum(it) },
            legacy = { com.michelle.raouf.fetch_jet.feature.media_extractor.inspectPlatformPlaylist(url, headers) },
        )

    private fun trashInsteadOfDelete(task: DownloadTask, path: String): Boolean =
        !task.hidden && task.status == DownloadStatus.COMPLETED &&
                com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings.deleteToTrash.value &&
                com.michelle.raouf.fetch_jet.core.filesystem.SystemTrash.isSupported &&
                com.michelle.raouf.fetch_jet.core.filesystem.SystemTrash.moveToTrash(path)

    private fun putOnEngine(task: DownloadTask) {
        when (task.engineType) {
            EngineType.HTTP_DIRECT -> httpEngine.enqueueTask(task)
            EngineType.BITTORRENT -> Unit
            EngineType.MEDIA_STREAM -> mediaEngine.enqueueTask(task)
        }
    }

    /** Removes the tasks with their clips and compressed copies (the list's Remove). */
    suspend fun removeTasksWithDerived(taskIds: List<String>, deleteFile: Boolean) {
        val copies = com.michelle.raouf.fetch_jet.feature.audio_compress.AudioCopiesStore.let { it.load(); it.counts.value }
        val plan = com.michelle.raouf.fetch_jet.feature.derived.DerivedItems.removalPlan(taskIds, allTasksFlow.value, copies)
        (taskIds.distinct() + plan.clipIds).forEach { removeTask(it, deleteFile) }
        plan.copies.forEach { (owner, paths) ->
            paths.forEach { path ->
                if (deleteFile) {
                    val gone = com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings.deleteToTrash.value &&
                            com.michelle.raouf.fetch_jet.core.filesystem.SystemTrash.isSupported &&
                            com.michelle.raouf.fetch_jet.core.filesystem.SystemTrash.moveToTrash(path)
                    if (!gone) runCatching { AppFileSystem.delete(path.toPath()) }
                }
                com.michelle.raouf.fetch_jet.feature.audio_compress.AudioCopiesStore.remove(owner, path)
            }
        }
    }

    /** A clip that replaces the file it was cut from: it takes the source's link and the source goes. */
    suspend fun promoteClip(clip: DownloadTask, sourceId: String): DownloadTask? {
        val source = allTasksFlow.value.firstOrNull { it.id == sourceId } ?: return null
        val promoted = com.michelle.raouf.fetch_jet.feature.derived.DerivedItems.promotedClip(clip, source)
        if (promoted.engineType != clip.engineType) {
            when (clip.engineType) {
                EngineType.HTTP_DIRECT -> httpEngine.cancel(clip.id)
                EngineType.BITTORRENT -> Unit
                EngineType.MEDIA_STREAM -> mediaEngine.cancel(clip.id)
            }
        }
        putOnEngine(promoted)
        removeTask(source.id, deleteFile = true)
        return promoted
    }

    /** The compressed copy takes the original's place in the same task; the original file goes. */
    fun replaceWithCompressed(taskId: String, copyPath: String): DownloadTask? {
        val task = allTasksFlow.value.firstOrNull { it.id == taskId } ?: return null
        val copy = copyPath.toPath()
        val bytes = AppFileSystem.metadataOrNull(copy)?.size ?: return null
        val old = "${task.destinationPath.trimEnd('/', '\\')}/${task.fileName}"
        if (old.toPath() != copy && AppFileSystem.exists(old.toPath())) {
            if (!trashInsteadOfDelete(task, old)) runCatching { AppFileSystem.delete(old.toPath()) }
        }
        val changed = com.michelle.raouf.fetch_jet.feature.derived.DerivedItems.compressedSource(task, copy.name, bytes)
        putOnEngine(changed)
        com.michelle.raouf.fetch_jet.feature.audio_compress.AudioCopiesStore.remove(taskId, copyPath)
        return changed
    }

    internal fun freeNameAmongTasks(destDir: String, fileName: String, exceptId: String = ""): String {
        val dir = destDir.trimEnd('/', '\\')
        val others = (getAllCurrentTasks() + pendingTasks.value.values + allTasksFlow.value)
            .filter { it.id != exceptId && it.engineType != EngineType.BITTORRENT && it.destinationPath.trimEnd('/', '\\') == dir }
        return firstFreeFileName(fileName) { name -> others.any { it.fileName.equals(name, ignoreCase = true) } }
    }

    internal fun freeNameIn(destDir: String, fileName: String): String {
        val dir = destDir.trimEnd('/', '\\')
        val others = (getAllCurrentTasks() + pendingTasks.value.values + allTasksFlow.value)
            .filter { it.destinationPath.trimEnd('/', '\\') == dir }
        return firstFreeFileName(fileName) { name ->
            AppFileSystem.exists("$dir/$name".toPath()) || others.any { it.fileName.equals(name, ignoreCase = true) }
        }
    }

    suspend fun enqueueTask(
        url: String,
        customDestinationPath: String? = null,
        customFileName: String? = null,
        disableUpload: Boolean = false,
        torrentFiles: List<com.michelle.raouf.fetch_jet.domain.model.TorrentFileEntry> = emptyList(),
        mediaQualities: List<com.michelle.raouf.fetch_jet.domain.model.MediaQualityEntry> = emptyList(),
        torrentName: String? = null,
        webSeedUrls: List<String> = emptyList(),
        maxDownloadSpeedBytesPerSec: Long = 0L,
        maxUploadSpeedBytesPerSec: Long = 0L,
        forcedEngineType: EngineType? = null,
        clipStart: String? = null,
        clipEnd: String? = null,
        /** Clip: whole video at full speed, then a local cut (see MediaClipCut.kt). Off = only the
         *  clip is fetched (--download-sections), which YouTube throttles to about playback rate. */
        clipByCutting: Boolean = false,
        requestHeaders: Map<String, String> = emptyMap(),
        sortByType: Boolean = true,
        /** Start at this time (epoch ms); 0 = now (or as soon as a slot is free). */
        scheduledAtMs: Long = 0L,
        /** Connections for a direct download; 0 = app setting / automatic. */
        maxConnections: Int = 0,
        pairedAudioUrl: String? = null,
        expectedChecksum: String? = null,
        subtitleTracks: List<com.michelle.raouf.fetch_jet.domain.model.SubtitleTrack> = emptyList(),
        embedSubtitles: Boolean = false,
        subtitleFormat: String = "srt",
        playlistId: String = "",
        playlistTitle: String = "",
        subtitleLanguages: String = "",
        initialStepText: String? = null,
        displayTotalBytes: Long = 0L,
        displayDownloadedBytes: Long = 0L,
        /** Never reuse the name of a file already in the folder or of another task there. */
        keepExistingFiles: Boolean = false,
        /** A finished video taken from another device as a plain file: [pageUrl] still offers its subtitles. */
        subtitlesFromPage: Boolean = false,
        pageUrl: String = "",
        hidden: Boolean = false
    ): Result<DownloadTask> {
        // A quoted / file:// .torrent path is stored as a plain path.
        val trimmedUrl = url.trim().let {
            if (com.michelle.raouf.fetch_jet.feature.torrent_engine.isLocalTorrentPath(it))
                com.michelle.raouf.fetch_jet.feature.torrent_engine.normalizeLocalTorrentPath(it)
            else if (forcedEngineType == EngineType.MEDIA_STREAM) it
            else codeHostRawUrl(it)
        }
        if (trimmedUrl.isBlank()) return Result.failure(Exception("URL cannot be empty"))
        if (com.michelle.raouf.fetch_jet.presentation.dashboard.publicModelId(trimmedUrl) != null) {
            val labels = com.michelle.raouf.fetch_jet.presentation.dashboard.modelLabels(LocalizationManager.Strings.localeCode)
            return Result.failure(IllegalArgumentException(labels.select))
        }

        var targetUrl = trimmedUrl
        var formatId: String? = null
        var originalMediaUrl: String? = null
        var initialTotalBytes = 0L
        var initialApproximateBytes = 0L
        var selectedAudioUrl: String? = null
        var selectedContainer = ""
        var neededReferer: String? = null
        if (mediaQualities.isNotEmpty()) {
            val selected =
                mediaQualities.firstOrNull { it.isSelected } ?: mediaQualities.firstOrNull()
            if (selected != null) {
                targetUrl = selected.directUrl
                selectedAudioUrl = selected.audioUrl
                selectedContainer = selected.format.lowercase()
                neededReferer = selected.referer
                formatId = selected.formatId
                originalMediaUrl = selected.originalUrl ?: trimmedUrl
                if (selected.size > 0L) {
                    val isClippingRequest = !clipStart.isNullOrBlank() || !clipEnd.isNullOrBlank()
                    // Fast mode downloads the whole file: its real size is the total.
                    if (isClippingRequest && !clipByCutting) {
                        initialApproximateBytes = sectionSizeSeed(
                            selected.size, selected.durationSeconds.toDouble(), clipStart, clipEnd
                        )
                        initialTotalBytes = initialApproximateBytes
                    } else {
                        initialTotalBytes = selected.size
                    }
                }
            }
        }

        val engineType = forcedEngineType
            ?.takeUnless { com.michelle.raouf.fetch_jet.feature.http_downloader.isFtpLink(targetUrl) }
            ?: if (mediaQualities.isNotEmpty()) EngineType.MEDIA_STREAM else detectLinkTypeUseCase(
                targetUrl
            )

        if (engineType == EngineType.MEDIA_STREAM && originalMediaUrl.isNullOrBlank()) {
            originalMediaUrl = trimmedUrl
        }
        // Clip mode is the user's choice in the Add dialog (default: only the clip is downloaded).
        val cutAfterDownload =
            clipByCutting && (!clipStart.isNullOrBlank() || !clipEnd.isNullOrBlank())
        val section = engineType == EngineType.MEDIA_STREAM && !cutAfterDownload &&
            (!clipStart.isNullOrBlank() || !clipEnd.isNullOrBlank())
        val container = selectedContainer.takeIf { it in com.michelle.raouf.fetch_jet.feature.media_extractor.clipVideoFormats }
        if (section && (container == "webm" || container == null && listOfNotNull(customFileName, targetUrl, trimmedUrl).any {
                it.substringBefore('?').substringBefore('#').endsWith(".webm", true)
            })) return Result.failure(IllegalArgumentException(LocalizationManager.Strings.webmClipBlocked))
        val taskId = generateUniqueTaskId()
        val safeFileName = customFileName?.let { name ->
            val it = if (engineType == EngineType.MEDIA_STREAM && container != null &&
                name.substringAfterLast('.', "").lowercase() in com.michelle.raouf.fetch_jet.feature.media_extractor.clipVideoFormats
            ) name.substringBeforeLast('.') + "." + container else name
            if (engineType == EngineType.BITTORRENT) it else pathResolver.sanitizeFileName(it).ifBlank { null }
        }
        val siteRule = com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings.siteFolderFor(
            targetUrl, originalMediaUrl, requestHeaders.entries.firstOrNull { it.key.equals("Referer", true) }?.value
        )
        val fromSiteRule = siteRule != null && (customDestinationPath.isNullOrBlank() ||
                com.michelle.raouf.fetch_jet.core.settings.SiteFolderRules.samePath(customDestinationPath, siteRule.folder))
        val baseDir = when {
            !customDestinationPath.isNullOrBlank() -> customDestinationPath
            siteRule != null -> siteRule.folder
            else -> pathResolver.getDownloadsDirectory()
        }
        // "Sort into folders": Video / Music / Archives / ... under the chosen folder, by file type.
        val destDir =
            if (!fromSiteRule && sortByType && com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings.sortIntoFolders.value) {
                val nameForType = (safeFileName ?: torrentName ?: targetUrl.substringBefore('?')
                    .substringAfterLast('/'))
                com.michelle.raouf.fetch_jet.core.settings.FileCategory.folderFor(
                    nameForType,
                    isMedia = engineType == EngineType.MEDIA_STREAM,
                    isTorrent = engineType == EngineType.BITTORRENT
                )?.let { sub ->
                    val trimmed = baseDir.trimEnd('/', '\\')
                    val remembered = com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings.categoryFolder(sub)
                    if (remembered != null && remembered.trimEnd('/', '\\') == trimmed) return@let baseDir
                    // Already points at a type folder (the Add dialog shows the real target) → use as is.
                    val known = com.michelle.raouf.fetch_jet.core.settings.FileCategory.allFolders
                    if (known.any { trimmed.endsWith("/$it") || trimmed.endsWith("\\$it") }) baseDir
                    else trimmed + "/" + sub
                } ?: baseDir
            } else baseDir

        val shownTotal = if (section || initialTotalBytes > 0L) initialTotalBytes else displayTotalBytes.coerceAtLeast(0L)
        val shownDownloaded = if (shownTotal > 0L) displayDownloadedBytes.coerceIn(0L, shownTotal) else 0L
        val sameFolderList = if (playlistId.isBlank() && engineType != EngineType.BITTORRENT)
            com.michelle.raouf.fetch_jet.feature.playlist_group.PlaylistStore.inFolder(destDir) else null
        val source = if (engineType == EngineType.HTTP_DIRECT)
            com.michelle.raouf.fetch_jet.core.network.LinkSources.of(url) else null
        val plainTask = DownloadTask(
            id = taskId,
            url = targetUrl,
            sourceUrl = source?.url,
            sourceCookie = source?.cookie?.ifBlank { null },
            fileName = safeFileName?.let {
                when {
                    engineType == EngineType.BITTORRENT -> it
                    keepExistingFiles -> freeNameIn(destDir, it)
                    else -> freeNameAmongTasks(destDir, it, taskId)
                }
            }
                ?: torrentName ?: "",
            destinationPath = destDir,
            engineType = engineType,
            disableUpload = disableUpload,
            totalBytes = shownTotal,
            downloadedBytes = shownDownloaded,
            progress = if (shownTotal > 0L) shownDownloaded.toFloat() / shownTotal.toFloat() else 0f,
            currentStepText = initialStepText,
            torrentFiles = torrentFiles,
            webSeedUrls = webSeedUrls,
            maxDownloadSpeedBytesPerSec = maxDownloadSpeedBytesPerSec,
            maxUploadSpeedBytesPerSec = maxUploadSpeedBytesPerSec,
            formatId = formatId,
            originalUrl = originalMediaUrl ?: pageUrl.takeIf { subtitlesFromPage && it.isNotBlank() },
            subtitlesFromPage = subtitlesFromPage && pageUrl.isNotBlank(),
            selectedClipFormat = if (engineType == EngineType.MEDIA_STREAM && formatId != HlsDownloader.FORMAT_ID) container.orEmpty() else "",
            pairedAudioUrl = pairedAudioUrl?.takeIf { it.isNotBlank() } ?: selectedAudioUrl,
            clipStart = clipStart,
            clipEnd = clipEnd,
            clipByCutting = cutAfterDownload,
            approximateTotalBytes = initialApproximateBytes,
            createdAtEpochMs = clockMs(),
            requestHeaders = requestHeaders.filterKeys { it.isNotBlank() }
                .filterValues { it.isNotBlank() }
                .let { sent ->
                    val referer = neededReferer
                    if (referer == null || sent.keys.any { it.equals("Referer", true) }) sent
                    else sent + ("Referer" to referer)
                }.let { sent ->
                    if (formatId == HlsDownloader.FORMAT_ID) HlsDownloader.headersFor(trimmedUrl, targetUrl, sent) else sent
                },
            scheduledAtMs = scheduledAtMs.takeIf { it > clockMs() } ?: 0L,
            maxConnections = maxConnections.coerceIn(0, 32),
            expectedChecksum = expectedChecksum?.takeIf { it.isNotBlank() },
            subtitleTracks = if (engineType == EngineType.MEDIA_STREAM || (subtitlesFromPage && pageUrl.isNotBlank())) subtitleTracks.filter { it.isSelected } else emptyList(),
            embedSubtitles = embedSubtitles,
            subtitleFormat = subtitleFormat,
            playlistId = sameFolderList?.id ?: playlistId,
            playlistTitle = sameFolderList?.title ?: playlistTitle,
            subtitleLanguages = if (engineType == EngineType.MEDIA_STREAM) subtitleLanguages else ""
        )
        val wantsHidden = shouldStartHidden(plainTask, destDir, hidden)
        val task = if (wantsHidden) startHidden(plainTask, destDir) else plainTask
        val goHidden = task !== plainTask

        // Later (scheduled), others already waiting, or no free slot: join the queue. The check
        // and the start happen under the pump's lock, and a started task is in its engine (counted
        // as running) before the lock opens, so adds made in a tight loop never exceed the limit.
        val result = pumpLock.withLock {
            if (desktopExiting || !foregroundSchedulingAllowed.value || !isNetworkTransferAllowed() ||
                task.scheduledAtMs > 0L || pendingTasks.value.isNotEmpty() || !hasFreeSlot()
            ) {
                pendingTasks.update { it + (task.id to task.copy(status = DownloadStatus.QUEUED)) }
                pumpQueue()
                return@withLock Result.success(task)
            }
            try {
                // An engine that refuses (e.g. BitTorrent not available on this build) must not be
                // reported as "Started download".
                // QUEUED (= starting) right away, so the next add already counts this one as running.
                val starting = task.copy(status = DownloadStatus.QUEUED)
                when (engineType) {
                    EngineType.HTTP_DIRECT -> httpEngine.start(starting)
                    EngineType.BITTORRENT -> torrentEngine.start(starting)
                    EngineType.MEDIA_STREAM -> mediaEngine.start(starting)
                }.getOrThrow()
                Result.success(task)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
        if (goHidden && result.isFailure) forgetHidden(taskId)
        if (result.isSuccess) withContext(Dispatchers.IO) { flushTaskCache() }
        return result
    }

    private val linkProbe by lazy { (httpEngine as? HttpChunkDownloader) ?: HttpChunkDownloader(pathResolver) }

    internal suspend fun prepareHttpLinkReplacement(taskId: String, url: String, original: DownloadTask? = null): HttpLinkReplacement? {
        val task = httpEngine.getAllTasksFlow().value[taskId] ?: return null
        if (original != null && (task.url != original.url || task.fileName != original.fileName ||
                task.destinationPath != original.destinationPath || task.status != original.status)) return null
        return withTimeoutOrNull(12_000) { linkProbe.probeLinkReplacement(task, url.trim()) }
    }

    internal suspend fun replaceHttpLink(replacement: HttpLinkReplacement, restart: Boolean): Boolean {
        if (!replacement.keepParts && !restart) return false
        val id = replacement.original.id
        val updated = pumpLock.withLock {
            val task = httpEngine.getAllTasksFlow().value[id] ?: return@withLock false
            if (task != replacement.original || !task.canReplaceHttpLink()) return@withLock false
            resumeQueue.update { it - id }
            httpEngine.enqueueTask(
                task.copy(
                    url = replacement.url,
                    sourceUrl = task.sourceUrl ?: task.replacementSourcePage(),
                    requestHeaders = emptyMap(),
                    status = DownloadStatus.PAUSED,
                    errorMessage = null,
                    httpLinkUnavailable = false,
                    checksumVerified = null,
                    totalBytes = replacement.size,
                    downloadedBytes = if (replacement.keepParts) task.downloadedBytes else 0L,
                    progress = if (replacement.keepParts) task.progress else 0f,
                    chunks = if (replacement.keepParts) task.chunks else emptyList(),
                    restartHttpFromZero = !replacement.keepParts
                )
            )
            true
        }
        if (updated) withContext(Dispatchers.IO) { flushTaskCache() }
        return updated
    }

    suspend fun pauseTask(taskId: String): Result<Unit> = actions.withLock {
        val waiting = pumpLock.withLock {
            manualPauses.update { it + taskId }
            policyPausedTasks.update { it - taskId }
            pauseWaiting(taskId)
        }
        if (waiting) Result.success(Unit)
        else pauseEngine(taskId).onFailure { manualPauses.update { ids -> ids - taskId } }
    }

    private fun pauseWaiting(taskId: String): Boolean {
        // In line after "Resume all": it is still paused in its engine, just leave the line.
        if (taskId in resumeQueue.getAndUpdate { it - taskId }) return true
        // A waiting download leaves the queue and stays paused until Resume.
        pendingTasks.getAndUpdate { it - taskId }[taskId]?.let { waiting ->
            val paused = waiting.copy(status = DownloadStatus.PAUSED, scheduledAtMs = 0L)
            when (paused.engineType) {
                EngineType.HTTP_DIRECT -> httpEngine.enqueueTask(paused)
                EngineType.BITTORRENT -> torrentEngine.enqueueTask(paused)
                EngineType.MEDIA_STREAM -> mediaEngine.enqueueTask(paused)
            }
            return true
        }
        return false
    }

    private suspend fun pauseEngine(taskId: String): Result<Unit> {
        val task = getAllCurrentTasks().find { it.id == taskId }
            ?: return Result.failure(Exception("Task not found"))
        return when (task.engineType) {
            EngineType.HTTP_DIRECT -> httpEngine.pause(taskId)
            EngineType.BITTORRENT -> torrentEngine.pause(taskId)
            EngineType.MEDIA_STREAM -> mediaEngine.pause(taskId)
        }
    }

    suspend fun resumeTask(taskId: String): Result<Unit> {
        var shouldFlush = false
        val result = actions.withLock {
            resumeOne(taskId) { shouldFlush = true }
        }
        if (shouldFlush) withContext(Dispatchers.IO) { flushTaskCache() }
        return result
    }

    private suspend fun resumeOne(taskId: String, onDeferredForWifi: () -> Unit = {}): Result<Unit> = pumpLock.withLock {
        manualPauses.update { it - taskId }
        val waiting = pendingTasks.value[taskId]
        if (waiting != null) {
            pendingTasks.update { tasks ->
                tasks[taskId]?.let { tasks + (taskId to it.copy(scheduledAtMs = 0L)) } ?: tasks
            }
            if (!isNetworkTransferAllowed()) {
                onDeferredForWifi()
                return@withLock Result.success(Unit)
            }
        } else {
            val task = getAllCurrentTasks().find { it.id == taskId }
                ?: return@withLock Result.failure(Exception("Task not found"))
            if (task.status != DownloadStatus.PAUSED && task.status != DownloadStatus.ERROR)
                return@withLock Result.success(Unit)
            if (!isNetworkTransferAllowed()) {
                policyPausedTasks.update { it + taskId }
                resumeQueue.update { it - taskId }
                onDeferredForWifi()
                return@withLock Result.success(Unit)
            }
            policyPausedTasks.update { it - taskId }
            if (hasFreeSlot() && resumeQueue.value.isEmpty() && pendingTasks.value.isEmpty()) {
                val resumed = resumeOnEngine(task)
                if (resumed.exceptionOrNull() !is ResumeDeferredException)
                    return@withLock resumed
            }
            resumeQueue.update { it + taskId }
        }
        pumpQueue()
        Result.success(Unit)
    }

    suspend fun removeTask(taskId: String, deleteFile: Boolean): Result<Unit> {
        val removed = actions.withLock { removeOne(taskId, deleteFile) }
        if (removed.isSuccess) withContext(Dispatchers.IO) { flushTaskCache() }
        return removed
    }

    private suspend fun removeOne(taskId: String, deleteFile: Boolean): Result<Unit> {
        val waiting = pumpLock.withLock {
            manualPauses.update { it - taskId }
            policyPausedTasks.update { it - taskId }
            lockedTaskHeaders.update { it - taskId }
            resumeQueue.update { it - taskId }
            pendingTasks.getAndUpdate { it - taskId }.containsKey(taskId)
        }
        if (waiting) {
            forgetHidden(taskId)
            return Result.success(Unit)
        }
        val task = latestTask(taskId)
            ?.let { if (!it.hidden && HiddenStore.state.value.hides(it)) it.copy(hidden = true) else it }
            ?: return Result.failure(Exception("Task not found"))
        when (task.engineType) {
            EngineType.HTTP_DIRECT -> httpEngine.cancel(taskId)
            EngineType.BITTORRENT -> {
                val cancelled = torrentEngine.cancel(taskId, deleteFiles = deleteFile)
                if (cancelled.isFailure) return cancelled
            }
            EngineType.MEDIA_STREAM -> mediaEngine.cancel(taskId)
        }

        if (deleteFile) {
            try {
                when (task.engineType) {
                    EngineType.HTTP_DIRECT, EngineType.MEDIA_STREAM -> {
                        if (task.destinationPath.isNotBlank() && task.fileName.isNotBlank() &&
                            task.fileName !in setOf(".", "..") && task.fileName.none { it == '/' || it == '\\' }
                        ) {
                            val finalFile = task.destinationPath.toPath() / task.fileName
                            val meta = AppFileSystem.metadataOrNull(finalFile)
                            if (meta?.isRegularFile == true && ownsDestinationFile(task, meta.size)) {
                                if (!trashInsteadOfDelete(task, finalFile.toString())) AppFileSystem.delete(finalFile)
                            }
                        }
                    }

                    EngineType.BITTORRENT -> {
                        val hash = magnetHexInfoHash(task.url)
                        val partFile = if (hash != null && task.destinationPath.isNotBlank()) "${task.destinationPath}/.$hash.parts".toPath() else null
                        val wroteFiles = torrentWroteFiles(task, partFile != null && AppFileSystem.exists(partFile))
                        if (wroteFiles && task.destinationPath.isNotBlank() && task.fileName.isNotBlank()) {
                            val dirPath = "${task.destinationPath}/${task.fileName}".toPath()
                            if (AppFileSystem.exists(dirPath)) {
                                try {
                                    if (!trashInsteadOfDelete(task, dirPath.toString())) AppFileSystem.deleteRecursively(dirPath)
                                } catch (_: Exception) {
                                }
                            }
                        }
                        if (wroteFiles) for (fileEntry in task.torrentFiles) {
                            val filePathStr =
                                "${task.destinationPath}/${if (fileEntry.path.startsWith("${task.fileName}/")) fileEntry.path else "${task.fileName}/${fileEntry.path}"}"
                            val filePathObj = filePathStr.toPath()
                            if (AppFileSystem.exists(filePathObj)) {
                                try {
                                    AppFileSystem.delete(filePathObj)
                                } catch (_: Exception) {
                                }
                            }
                        }
                        if (partFile != null) {
                            try {
                                if (AppFileSystem.exists(partFile)) AppFileSystem.delete(partFile)
                            } catch (_: Exception) {
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                // Ignore file deletion errors
            }
        }

        if (task.hidden) finishHiddenRemoval(task, deleteFile)
        else finishWatch.update { it - taskId }
        return Result.success(Unit)
    }

    internal fun magnetHexInfoHash(url: String): String? {
        if (!url.contains("xt=urn:btih:", ignoreCase = true)) return null
        val raw = url.substringAfter("xt=urn:btih:").substringBefore('&').trim()
        if (raw.length == 40 && raw.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return raw.lowercase()
        if (raw.length != 32) return null
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        val out = StringBuilder()
        var buffer = 0L
        var bits = 0
        for (c in raw.uppercase()) {
            val v = alphabet.indexOf(c)
            if (v < 0) return null
            buffer = (buffer shl 5) or v.toLong()
            bits += 5
            while (bits >= 8) {
                bits -= 8
                out.append(((buffer shr bits) and 0xFF).toInt().toString(16).padStart(2, '0'))
            }
        }
        return out.toString().takeIf { it.length == 40 }
    }

    private fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0) return "0 Kbps (0 KB/s)"
        val bits = bytesPerSec * 8.0
        val kbps = bits / 1024.0
        val mbps = kbps / 1024.0
        val mbpsStr = if (mbps >= 1.0) {
            val formatted = kotlin.math.round(mbps * 10) / 10.0
            "$formatted Mbps"
        } else {
            val formatted = kotlin.math.round(kbps * 10) / 10.0
            "$formatted Kbps"
        }

        val kb = bytesPerSec / 1024.0
        val mb = kb / 1024.0
        val byteStr = if (mb >= 1.0) {
            val formatted = kotlin.math.round(mb * 10) / 10.0
            "$formatted MB/s"
        } else {
            val formatted = kotlin.math.round(kb * 10) / 10.0
            "$formatted KB/s"
        }

        return "$mbpsStr ($byteStr)"
    }

    fun updateTorrentFileSelection(taskId: String, fileIndex: Int, isSelected: Boolean) {
        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            pumpLock.withLock {
                if (!editQueuedTask(taskId) { task ->
                    val files = task.torrentFiles.map { file ->
                        if (file.index == fileIndex) file.copy(isSelected = isSelected) else file
                    }
                    task.copy(torrentFiles = files, totalBytes = files.filter { it.isSelected }.sumOf { it.size })
                }) torrentEngine.updateFileSelection(taskId, fileIndex, isSelected)
            }
        }
    }

    fun updateTorrentFilePriority(taskId: String, fileIndex: Int, priority: Int) {
        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            pumpLock.withLock {
                if (!editQueuedTask(taskId) { task ->
                    task.copy(torrentFiles = task.torrentFiles.map { file ->
                        if (file.index == fileIndex) file.copy(priority = priority) else file
                    })
                }) torrentEngine.updateFilePriority(taskId, fileIndex, priority)
            }
        }
    }

    fun addFinishedFile(task: DownloadTask): DownloadTask {
        val done = task.copy(status = DownloadStatus.COMPLETED, engineType = EngineType.HTTP_DIRECT)
        return httpEngine.enqueueTask(done)
    }

    /** Makes a saved download one of a playlist's videos. */
    fun setPlaylist(taskId: String, playlistId: String, playlistTitle: String) {
        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            pumpLock.withLock {
                if (editQueuedTask(taskId) { it.copy(playlistId = playlistId, playlistTitle = playlistTitle) })
                    return@withLock
                val task = getAllCurrentTasks().firstOrNull { it.id == taskId } ?: return@withLock
                when (task.engineType) {
                    EngineType.HTTP_DIRECT -> httpEngine.enqueueTask(task.copy(playlistId = playlistId, playlistTitle = playlistTitle))
                    EngineType.BITTORRENT -> Unit
                    EngineType.MEDIA_STREAM -> mediaEngine.updateTaskState(taskId) { it.copy(playlistId = playlistId, playlistTitle = playlistTitle) }
                }
            }
        }
    }

    /** Task-level queue priority (1 High / 0 Normal / -1 Low): decides which waiting task starts next. */
    fun setTaskPriority(taskId: String, priority: Int) {
        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            pumpLock.withLock {
                if (!editQueuedTask(taskId) { it.copy(priority = priority) }) {
                    val task = getAllCurrentTasks().firstOrNull { it.id == taskId } ?: return@withLock
                    when (task.engineType) {
                        EngineType.HTTP_DIRECT -> httpEngine.enqueueTask(task.copy(priority = priority))
                        EngineType.BITTORRENT -> torrentEngine.enqueueTask(task.copy(priority = priority))
                        EngineType.MEDIA_STREAM -> mediaEngine.updateTaskState(taskId) { it.copy(priority = priority) }
                    }
                }
            }
            pumpQueue()
        }
    }

    private fun loadAndRestoreTasks() {
        try {
            if (!AppFileSystem.exists(persistencePath)) return
            val text = AppFileSystem.read(persistencePath) { readUtf8() }
            var restored = 0
            var broken = 0
            val entries = TaskCache.decode(text) { e ->
                broken++
                println("QueueManager: skipped one unreadable task entry: ${e::class.simpleName}: ${e.message}")
            }
            for (entry in entries) try {
                entry.lockedHeaders()?.let { headers -> lockedTaskHeaders.update { it + (entry.id to headers) } }
                if (entry.manualPause) manualPauses.update { it + entry.id }
                else if (entry.policyPause) policyPausedTasks.update { it + entry.id }
                val task = entry.toTask(pathResolver.getDownloadsDirectory())
                if (task.status == DownloadStatus.QUEUED) {
                    pendingTasks.update { it + (task.id to task) }
                } else when (task.engineType) {
                    EngineType.HTTP_DIRECT -> httpEngine.enqueueTask(task)
                    EngineType.BITTORRENT -> torrentEngine.enqueueTask(task)
                    EngineType.MEDIA_STREAM -> mediaEngine.enqueueTask(task)
                }
                restored++
            } catch (e: Throwable) {
                broken++
                println("QueueManager: skipped one unreadable task entry: ${e::class.simpleName}: ${e.message}")
            }
            if (broken > 0) println("QueueManager: restored $restored tasks, skipped $broken broken entries")
            if (restored > 0) hasSeenTasks = true
            if (restored == 0 && broken > 0) restoreFromBackup()
        } catch (e: Throwable) {
            e.printStackTrace()
            try {
                AppFileSystem.atomicMove(persistencePath, "$persistencePath.corrupt".toPath())
            } catch (_: Throwable) {
            }
            restoreFromBackup()
        }
    }

    private val backupPath get() = "$persistencePath.bak".toPath()

    /** Second attempt with the previous successfully written cache (if any). */
    private fun restoreFromBackup() {
        try {
            if (!AppFileSystem.exists(backupPath)) return
            println("QueueManager: restoring tasks from backup")
            AppFileSystem.copy(backupPath, persistencePath)
            val text = AppFileSystem.read(persistencePath) { readUtf8() }
            for (entry in TaskCache.decode(text)) try {
                if (allTasksFlow.value.any { it.id == entry.id }) continue
                entry.lockedHeaders()?.let { headers -> lockedTaskHeaders.update { it + (entry.id to headers) } }
                if (entry.manualPause) manualPauses.update { it + entry.id }
                else if (entry.policyPause) policyPausedTasks.update { it + entry.id }
                val task = entry.toTask(pathResolver.getDownloadsDirectory(), DownloadStatus.PAUSED)
                when (task.engineType) {
                    EngineType.HTTP_DIRECT -> httpEngine.enqueueTask(task)
                    EngineType.BITTORRENT -> torrentEngine.enqueueTask(task)
                    EngineType.MEDIA_STREAM -> mediaEngine.enqueueTask(task)
                }
            } catch (_: Throwable) {
            }
        } catch (e: Throwable) {
            e.printStackTrace()
        }
    }

    private fun observeTasksForPersistence() {
        scope.launch {
            // Persist only what is worth persisting, and not on every 200 ms progress tick:
            // speed/progress changes are collapsed; bytes are written at most once per second.
            allTasksFlow
                .map { tasks ->
                    tasks.map {
                        it.copy(
                            downloadSpeedBytesPerSec = 0L,
                            uploadSpeedBytesPerSec = 0L,
                            chunks = emptyList(),
                            // the merge/save progress line is not worth a disk write every 0.5 s
                            postProcessLabel = null,
                            postProcessProgress = -1f,
                            postProcessStartedAtMs = 0L,
                            queuePosition = 0,
                            waitingForWifi = false
                        )
                    }
                }
                .distinctUntilChanged()
                .conflate()
                .collect {
                    delay(1000)
                    flushTaskCache()
                }
        }
    }

    /** Stop dispatching, pause active writers without discarding parts, then persist. */
    suspend fun prepareForDesktopExit() {
        actions.withLock { pumpLock.withLock { desktopExiting = true } }
        scope.cancel()
        withTimeoutOrNull(3_000L) { scope.coroutineContext[Job]?.join() }
        val writers = getAllCurrentTasks().filter {
            (it.engineType == EngineType.HTTP_DIRECT || it.engineType == EngineType.MEDIA_STREAM) &&
                it.status in setOf(DownloadStatus.QUEUED, DownloadStatus.CONNECTING, DownloadStatus.DOWNLOADING)
        }
        coroutineScope {
            writers.forEach { task ->
                launch {
                    val paused = withTimeoutOrNull(10_000L) { pauseEngine(task.id) }
                    if (paused?.isSuccess != true) println("QueueManager: transfer did not pause cleanly during exit")
                }
            }
        }
        flushTaskCache()
    }

    suspend fun flushTaskCache(): Unit = persistenceLock.withLock { saveSnapshot(emptyMap()) }

    // A batch becomes visible in one state change only after the complete cache is durable.
    internal suspend fun enqueueModel(plan: com.michelle.raouf.fetch_jet.presentation.dashboard.ModelJobPlan, folder: String) =
        pumpLock.withLock {
            check(!desktopExiting && foregroundSchedulingAllowed.value && httpEngine.supportsModelTransfers) {
                "Model transfers are unavailable on this platform or while suspended."
            }
            persistenceLock.withLock {
                val batch = prepareModelTasks(plan, folder)
                try {
                    saveSnapshot(batch)
                } catch (failure: Exception) {
                    // Only this newly reserved, still empty directory belongs to this attempt.
                    runCatching { AppFileSystem.delete(batch.values.first().modelRoot.toPath()) }
                    throw failure
                }
                pendingTasks.update { it + batch }
                pumpQueue()
                batch.values.first()
            }
        }

    private fun saveSnapshot(batch: Map<String, DownloadTask>) {
        var committed = false
        val waiting = pendingTasks.value + batch
        val resumeIds = resumeQueue.value
        val checksums = _checksumResults.value
        val scans = scanResults.value
        val leaving = HiddenWork.leaving.value
        val tasks = (waiting.values + getAllCurrentTasks()).associateBy { it.id }.values
            .map { task ->
                val queued = task.id in waiting || (task.id in resumeIds &&
                    (task.status == DownloadStatus.PAUSED || task.status == DownloadStatus.ERROR))
                val origin = if (task.id in leaving && HiddenFiles.isPrivate(pathResolver, task.destinationPath)) {
                    HiddenStore.originOf(task.id)
                } else null
                task.copy(
                    status = if (queued) DownloadStatus.QUEUED else task.status,
                    errorMessage = if (queued) null else task.errorMessage,
                    checksumVerified = checksums[task.id] ?: task.checksumVerified,
                    scanResult = scans[task.id] ?: task.scanResult,
                    destinationPath = origin ?: task.destinationPath
                )
            }.sortedByDescending { it.createdAtEpochMs }
        try {
            if (tasks.isEmpty()) {
                // Only delete once we have seen real tasks in this run: the very first
                // emission can be the empty initial state before the restore lands.
                if (hasSeenTasks && AppFileSystem.exists(persistencePath)) {
                    AppFileSystem.delete(persistencePath)
                    AppFileSystem.delete(backupPath, mustExist = false)
                }
                if (hasSeenTasks) protectionWarning.record(false)
            } else {
                hasSeenTasks = true
                var protectionFailed = false
                val lockedSnapshot = lockedTaskHeaders.value
                val retainedLocked = mutableMapOf<String, PersistedTask>()
                val jsonArray = TaskCache.encode(tasks, manualPauses.value, previous = {
                    if (AppFileSystem.exists(persistencePath))
                        TaskCache.decode(AppFileSystem.read(persistencePath) { readUtf8() }).associateBy { it.id }
                    else emptyMap()
                }, locked = lockedSnapshot, onProtectionFailure = {
                    protectionFailed = true
                    protectionWarning.record(true)
                }, onLockedHeadersRetained = { retainedLocked[it.id] = it },
                    policyPaused = policyPausedTasks.value)
                if (batch.isNotEmpty()) check(!protectionFailed) { "Secure storage unavailable" }
                // Atomic: a crash mid-write used to leave a half file and lose every task.
                val tmp = "$persistencePath.tmp".toPath()
                AppFileSystem.write(tmp) {
                    writeUtf8(jsonArray)
                }
                // The file being replaced was readable (we loaded it): keep it as the backup.
                if (AppFileSystem.exists(persistencePath)) {
                    try {
                        val old = AppFileSystem.read(persistencePath) { readUtf8() }
                        val safeBackup = TaskCache.backupContent(old, jsonArray)
                        AppFileSystem.write(backupPath) { writeUtf8(safeBackup) }
                    } catch (_: Exception) {
                    }
                }
                AppFileSystem.atomicMove(tmp, persistencePath)
                committed = true
                if (!protectionFailed) {
                    // Only drop the snapshot's old locked headers after a successful save.
                    // A changed link or replacement credentials must not leave a stale warning.
                    lockedTaskHeaders.update { current ->
                        current.mapNotNull { (id, record) ->
                            if (lockedSnapshot[id] != record) id to record
                            else retainedLocked[id]?.let { id to it }
                        }.toMap()
                    }
                }
                val inaccessible = tasks.any {
                    listOfNotNull(it.url, it.originalUrl, it.pairedAudioUrl, it.sourceUrl).any(
                        com.michelle.raouf.fetch_jet.core.security.Secrets::isProtected
                    ) || it.webSeedUrls.any(com.michelle.raouf.fetch_jet.core.security.Secrets::isProtected) ||
                        it.subtitleTracks.any { track ->
                        com.michelle.raouf.fetch_jet.core.security.Secrets.isProtected(track.url)
                    } || it.errorMessage == "Secure storage unavailable"
                }
                protectionWarning.record(protectionFailed || inaccessible || lockedTaskHeaders.value.isNotEmpty())
            }
        } catch (e: Exception) {
            if (batch.isNotEmpty() && !committed) throw e
            e.printStackTrace()
        }
    }
}

/** Real wall-clock time; the old `taskSequence*1000+random` made "sort by date" random. */
@OptIn(kotlin.time.ExperimentalTime::class)
internal fun nowEpochMs(): Long = kotlin.time.Clock.System.now().toEpochMilliseconds()

internal fun codeHostRawUrl(url: String): String {
    com.michelle.raouf.fetch_jet.feature.http_downloader.googleDriveDownloadUrl(url)?.let { return it }
    val github = Regex(
        """^(https?://(?:www\.)?github\.com/[^/]+/[^/]+)/blob/(.+)$""",
        RegexOption.IGNORE_CASE
    )
    github.matchEntire(url)?.let { return "${it.groupValues[1]}/raw/${it.groupValues[2]}" }
    val gitlab =
        Regex("""^(https?://(?:www\.)?gitlab\.com/.+?/-)/blob/(.+)$""", RegexOption.IGNORE_CASE)
    gitlab.matchEntire(url)?.let { return "${it.groupValues[1]}/raw/${it.groupValues[2]}" }
    return url
}

internal fun ownsTempItem(itemName: String, fileName: String, baseName: String, engine: EngineType): Boolean {
    if (fileName.isBlank()) return false
    if (itemName == fileName || itemName.startsWith("$fileName.")) return true
    return engine == EngineType.MEDIA_STREAM && baseName.isNotBlank() && itemName.startsWith("$baseName.")
}
