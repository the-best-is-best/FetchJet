package com.michelle.raouf.fetch_jet.presentation.dashboard

import com.michelle.raouf.fetch_jet.domain.model.DownloadErrorClassifier
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.michelle.raouf.fetch_jet.getClipboardText
import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings
import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.michelle.raouf.fetch_jet.feature.hidden.HiddenStore
import com.michelle.raouf.fetch_jet.feature.http_downloader.HttpLinkReplacement
import com.michelle.raouf.fetch_jet.feature.http_downloader.canReplaceHttpLink
import com.michelle.raouf.fetch_jet.feature.http_downloader.recapturePage
import com.michelle.raouf.fetch_jet.feature.http_downloader.needsLinkRefresh
import com.michelle.raouf.fetch_jet.core.network.BrowserRecapture
import com.michelle.raouf.fetch_jet.core.network.BrowserRequests
import com.michelle.raouf.fetch_jet.feature.queue_manager.HiddenWork
import com.michelle.raouf.fetch_jet.feature.queue_manager.QueueManagerRepository
import com.tbib.kmp_localization.LocalizationManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import okio.Path.Companion.toPath

class DashboardViewModel(

    internal val queueRepository: QueueManagerRepository = QueueManagerRepository.getInstance()

) : ViewModel() {

    internal val settingsRepository =
        com.michelle.raouf.fetch_jet.core.settings.AppSettingsRepository(queueRepository.pathResolver)

    /** Background work; cancelled with the ViewModel ([onCleared]). */
    internal val scope = CoroutineScope(
        viewModelScope.coroutineContext + Dispatchers.IO + SupervisorJob(viewModelScope.coroutineContext[Job])
    )

    private val boundRequestHandler: (com.michelle.raouf.fetch_jet.core.network.ExternalDownloadRequest) -> Unit =
        { request -> handleExternalRequest(request) }
    private val boundBatchHandler: (List<com.michelle.raouf.fetch_jet.core.network.ExternalDownloadRequest>, Boolean) -> Unit =
        { requests, review -> handleExternalBatch(requests, review) }

    internal var pendingHide: DashboardUiEvent.OnHideTargets? = null
    internal var reauthRunning = false
    internal val accessAskedFor = HashSet<String>()
    internal var pendingAddDialog = false
    private var linkReplacementJob: Job? = null
    private val pendingLinkReplacement = MutableStateFlow<HttpLinkReplacement?>(null)

    private fun refreshTaskLink(taskId: String, inApp: Boolean) {
        val task = queueRepository.allTasksFlow.value.firstOrNull { it.id == taskId && it.canReplaceHttpLink() } ?: return
        _uiState.update { if (it.linkRefreshNeeded?.id == taskId) it.copy(linkRefreshNeeded = null) else it }
        val page = task.recapturePage()
        BrowserRecapture.arm(task.id, page, task.url, inApp) { session, url ->
            val candidate = try {
                queueRepository.prepareHttpLinkReplacement(task.id, url, original = task)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            val sameResource = candidate != null &&
                com.michelle.raouf.fetch_jet.feature.http_downloader.httpResourceKey(candidate.url) ==
                com.michelle.raouf.fetch_jet.feature.http_downloader.httpResourceKey(task.url)
            if (candidate == null || (!candidate.keepParts && !sameResource) || !BrowserRecapture.claim(session)) {
                _uiEffect.emit(DashboardUiEffect.ShowToast(LocalizationManager.Strings.refreshLinkMismatch))
                false
            } else if (!candidate.keepParts) {
                promptForLinkReplacementRestart(candidate)
                true
            } else if (!queueRepository.replaceHttpLink(candidate, restart = false)) {
                _uiEffect.emit(DashboardUiEffect.ShowToast(LocalizationManager.Strings.refreshLinkMismatch))
                false
            } else {
                val resumed = queueRepository.resumeTask(task.id).isSuccess
                if (!resumed) _uiEffect.emit(DashboardUiEffect.ShowToast(LocalizationManager.Strings.replaceLinkInvalid))
                resumed
            }
        }
        _uiEffect.tryEmit(DashboardUiEffect.ShowToast(LocalizationManager.Strings.refreshLinkWaiting))
        if (inApp) BrowserRequests.open(page)
        else {
            val bridge = com.michelle.raouf.fetch_jet.core.network.ExternalDownloadBridge
            val agent = task.requestHeaders.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value
            val pairing = com.michelle.raouf.fetch_jet.core.network.BridgePairing
            val browser = pairing.browserIdFromUserAgent(agent)
                ?: pairing.seenBrowsers.value.maxByOrNull { it.value }?.key
            val openPage = bridge.openRefreshPage
            if (openPage != null) openPage(page, browser)
            else bridge.openInBrowserFallback?.invoke(page)
        }
    }

    private fun replaceTaskLink(taskId: String, pastedUrl: String?) {
        linkReplacementJob?.cancel()
        pendingLinkReplacement.value = null
        _uiState.update { it.copy(linkReplacementRestartName = null) }
        linkReplacementJob = scope.launch {
            val strings = LocalizationManager.Strings
            val replacement = try {
                val url = pastedUrl ?: withContext(Dispatchers.Main) { getClipboardText() }.orEmpty()
                _uiEffect.emit(DashboardUiEffect.ShowToast(strings.replaceLinkChecking))
                queueRepository.prepareHttpLinkReplacement(taskId, url)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            ensureActive()
            when {
                replacement == null -> _uiEffect.emit(DashboardUiEffect.ShowToast(strings.replaceLinkInvalid))
                replacement.keepParts -> applyTaskLinkReplacement(replacement, restart = false)
                else -> promptForLinkReplacementRestart(replacement)
            }
        }
    }

    private fun promptForLinkReplacementRestart(replacement: HttpLinkReplacement) {
        pendingLinkReplacement.value = replacement
        _uiState.update { it.copy(linkReplacementRestartName = replacement.original.fileName) }
    }

    private suspend fun applyTaskLinkReplacement(replacement: HttpLinkReplacement, restart: Boolean) {
        if (queueRepository.replaceHttpLink(replacement, restart)) {
            queueRepository.resumeTask(replacement.original.id)
        } else {
            _uiEffect.emit(DashboardUiEffect.ShowToast(LocalizationManager.Strings.replaceLinkInvalid))
        }
    }

    internal val _uiState = MutableStateFlow(

        DashboardUiState(

            destinationPath = queueRepository.pathResolver.getDownloadsDirectory()

        )

    )

    val uiState: StateFlow<DashboardUiState> = _uiState.asStateFlow()

    internal val _uiEffect = MutableSharedFlow<DashboardUiEffect>(extraBufferCapacity = 8)

    val uiEffect: SharedFlow<DashboardUiEffect> = _uiEffect.asSharedFlow()

    @kotlin.concurrent.Volatile
    internal var defaultDestinationPath: String = queueRepository.pathResolver.getDownloadsDirectory()

    @kotlin.concurrent.Volatile
    internal var addFolderPickedFor = ""

    internal var pendingBatchHeaders: Map<String, Map<String, String>> = emptyMap()
    internal var browserReviewPage: String? = null

    internal fun returnToBrowser(page: String?) {
        if (page != null && BrowserRequests.lastPage() == page && BrowserRequests.url.value == null) {
            BrowserRequests.open(page)
        }
    }

    internal var pendingExternalUrl: String? = null
    internal var pendingExternalHeaders: Map<String, String> = emptyMap()
    internal var pendingExternalFileName: String? = null
    internal var pendingExternalPlaylist: com.michelle.raouf.fetch_jet.feature.media_extractor.MediaPlaylist? =
        null

    /** Quality the extension chose for a clip: re-applied when the dialog's own inspection finishes. */
    internal var pendingSelectedFormatId: String? = null
    private var pendingSelectedVariant = ""

    /** An extension download whose file already exists: waits for Overwrite / Save as copy. */
    internal var pendingExternalConflict: com.michelle.raouf.fetch_jet.core.network.ExternalDownloadRequest? =
        null

    /** The playlist link for which the user chose "download only this video". */
    internal var singleVideoUrl: String? = null

    internal val toolsMutex =
        com.michelle.raouf.fetch_jet.feature.media_extractor.MediaToolsLock.mutex

    internal fun reportToolProgress(p: com.michelle.raouf.fetch_jet.feature.media_extractor.ToolDownloadProgress) {
        _uiState.update {
            it.copy(
                isDownloadingYtDlp = true,
                toolDownloadName = p.tool,
                toolDownloadFraction = p.fraction
            )
        }
    }

    internal val detectLinkTypeUseCase =
        com.michelle.raouf.fetch_jet.feature.queue_manager.DetectLinkTypeUseCase()
    internal var toolStatusPollJob: Job? = null
    internal var testLinkJob: Job? = null
    internal var siteGrabJob: Job? = null
    internal var linkProbeJob: Job? = null
    internal val linkProbeCache = HashMap<String, com.michelle.raouf.fetch_jet.feature.http_downloader.LinkProbeResult>()
    internal val linkProbeFlights = HashMap<String, kotlinx.coroutines.CompletableDeferred<com.michelle.raouf.fetch_jet.feature.http_downloader.LinkProbeResult>>()
    internal var nameProbeJob: Job? = null
    internal var probedNameUrl: String = ""
    internal var probedName: String = ""
    internal var inspectMediaJob: Job? = null
    internal var playlistSizeJob: Job? = null
    internal val playlistQualities = mutableMapOf<String, List<com.michelle.raouf.fetch_jet.domain.model.MediaQualityEntry>>()
    internal val playlistQualitiesLock = kotlinx.coroutines.sync.Mutex()
    internal var inspectTorrentJob: Job? = null
    internal var urlChangedAtMs: Long = 0L
    internal var urlSettleMs: Long = URL_SETTLE_TYPED_MS

    internal suspend fun awaitUrlSettled() {
        val wait = urlSettleMs - (com.michelle.raouf.fetch_jet.core.util.currentEpochMs() - urlChangedAtMs)
        if (wait > 0) kotlinx.coroutines.delay(wait)
    }

    /** A send waiting for a first-time pairing to finish (set by OnSendToDeviceClicked). */
    internal var pendingDeviceSend: com.michelle.raouf.fetch_jet.feature.device_sync.SendRequest? =
        null

    /** LAN "send to another device" engine (ROADMAP-1.3.0 item 4). Lazy: started from [init]. */
    internal val deviceSync: com.michelle.raouf.fetch_jet.feature.device_sync.DeviceSync by lazy {
        com.michelle.raouf.fetch_jet.feature.device_sync.createDeviceSync(
            settingsDir = queueRepository.pathResolver.getSettingsDirectory(),
            scratchDirFor = { id -> "${queueRepository.pathResolver.getDownloadTempDirectory(id, queueRepository.allTasksFlow.value.firstOrNull { it.id == id }?.destinationPath)}/task_$id" },
            onReceive = { payload, partialFiles -> onDeviceReceive(payload, partialFiles) }
        )
    }

    init {

        observeQueue()
        attachHiddenPlayback()
        scope.launch {
            HiddenWork.state.collect { w ->
                _uiState.update { it.copy(hidden = it.hidden.copy(workDone = w.done, workTotal = w.total, workFraction = w.fraction)) }
            }
        }
        observeBehaviorSettings()
        watchPlaylists()
        scope.launch { com.michelle.raouf.fetch_jet.core.telemetry.UsagePing.sendIfDue() }

        val savedSettings = settingsRepository.loadSettings()
        applyLoadedSettings(savedSettings, force = false)

        // Probing the tools spawns `ffmpeg -version` (up to 2 s each, twice) and touches the
        // disk. Doing that here, inside composition, froze the first frame of the app.
        refreshToolStatus()
        autoUpdateTools()
        observeAudioCopies()
        observeMissingFiles()
        observeStreamSizes()
        observeVideoClips()
        observeAddFolder()

        // Time-of-day speed schedule: flip the global limit at window boundaries. The ticker
        // owns its own process-lived scope, so it survives view-model recreation.
        com.michelle.raouf.fetch_jet.core.power.SpeedSchedule.start { limit ->
            queueRepository.setGlobalDownloadSpeedLimit(limit)
        }
        scope.launch {
            queueRepository.secureStorageWarning.collect { warning ->
                _uiState.update { it.copy(secureStorageWarning = warning) }
            }
        }
        // Mirror any applied limit (manual or scheduled) into the UI so the header reflects it.
        scope.launch {
            queueRepository.globalDownloadSpeedLimit.collect { limit ->
                _uiState.update {
                    if (it.globalDownloadSpeedLimitBytes == limit) it
                    else it.copy(globalDownloadSpeedLimitBytes = limit)
                }
            }
        }

        com.michelle.raouf.fetch_jet.core.network.ExternalDownloadBridge.onExternalRequest = boundRequestHandler
        com.michelle.raouf.fetch_jet.core.network.ExternalDownloadBridge.onExternalBatch = boundBatchHandler

        initDeviceSync()

    }

    override fun onCleared() {
        val bridge = com.michelle.raouf.fetch_jet.core.network.ExternalDownloadBridge
        if (bridge.onExternalRequest === boundRequestHandler) bridge.onExternalRequest = null
        if (bridge.onExternalBatch === boundBatchHandler) bridge.onExternalBatch = null
        super.onCleared()
    }

    internal fun applyLoadedSettings(savedSettings: com.michelle.raouf.fetch_jet.core.settings.AppSettings, force: Boolean) {
        com.michelle.raouf.fetch_jet.core.i18n.start.AppLanguage.change(savedSettings.language)
        defaultDestinationPath = savedSettings.destinationPath

        _uiState.update {
            it.copy(
                destinationPath = savedSettings.destinationPath,
                disableTorrentUpload = savedSettings.disableTorrentUpload,
                isDarkMode = savedSettings.isDarkMode,
                themeMode = savedSettings.themeMode,
                globalDownloadSpeedLimitBytes = savedSettings.globalDownloadSpeedLimitBytes,
                globalUploadSpeedLimitBytes = savedSettings.globalUploadSpeedLimitBytes,
                speedDisplayUnit = savedSettings.speedDisplayUnit,
                speedPresetLowBytes = savedSettings.speedPresetLowBytes,
                speedPresetLowUnit = savedSettings.speedPresetLowUnit,
                speedPresetMediumBytes = savedSettings.speedPresetMediumBytes,
                speedPresetMediumUnit = savedSettings.speedPresetMediumUnit,
                speedPresetFastBytes = savedSettings.speedPresetFastBytes,
                speedPresetFastUnit = savedSettings.speedPresetFastUnit,
                speedPresetHighBytes = savedSettings.speedPresetHighBytes,
                speedPresetHighUnit = savedSettings.speedPresetHighUnit
            )
        }

        if (force || savedSettings.globalDownloadSpeedLimitBytes > 0L) queueRepository.setGlobalDownloadSpeedLimit(savedSettings.globalDownloadSpeedLimitBytes)
        if (force || savedSettings.globalUploadSpeedLimitBytes > 0L) queueRepository.setGlobalUploadSpeedLimit(savedSettings.globalUploadSpeedLimitBytes)
    }

    internal fun persistCurrentSettings() {

        val s = _uiState.value

        settingsRepository.saveSettings(

            com.michelle.raouf.fetch_jet.core.settings.AppSettings(

                destinationPath = defaultDestinationPath,

                disableTorrentUpload = s.disableTorrentUpload,

                isDarkMode = s.isDarkMode,

                themeMode = s.themeMode,

                globalDownloadSpeedLimitBytes = s.globalDownloadSpeedLimitBytes,

                globalUploadSpeedLimitBytes = s.globalUploadSpeedLimitBytes,

                speedDisplayUnit = s.speedDisplayUnit,

                language = com.michelle.raouf.fetch_jet.core.i18n.start.AppLanguage.choice,

                speedPresetLowBytes = s.speedPresetLowBytes,
                speedPresetLowUnit = s.speedPresetLowUnit,
                speedPresetMediumBytes = s.speedPresetMediumBytes,
                speedPresetMediumUnit = s.speedPresetMediumUnit,
                speedPresetFastBytes = s.speedPresetFastBytes,
                speedPresetFastUnit = s.speedPresetFastUnit,
                speedPresetHighBytes = s.speedPresetHighBytes,
                speedPresetHighUnit = s.speedPresetHighUnit

            )

        )

    }

    /** One link from the browser: open the Add dialog pre-filled, remember its headers. */
    fun handleExternalRequest(request: com.michelle.raouf.fetch_jet.core.network.ExternalDownloadRequest) {
        if (BrowserRecapture.blocksUnboundRequest(request.url)) return
        if (publicModelId(request.url) != null) {
            browserReviewPage = request.browserPage
            pendingExternalUrl = null
            pendingExternalFileName = null
            pendingExternalPlaylist = null
            pendingExternalHeaders = emptyMap()
            pendingBatchHeaders = emptyMap()
            onEvent(DashboardUiEvent.OnUrlChanged(request.url))
            onEvent(DashboardUiEvent.OnToggleAddDialog(true))
            return
        }
        com.michelle.raouf.fetch_jet.core.network.LinkSources.remember(request)
        if ((request.openClip || request.review) && request.mediaQualities.isNotEmpty()) {
            openClipDialog(request)
            return
        }
        val driveId = com.michelle.raouf.fetch_jet.feature.http_downloader.googleDriveFileId(request.url)
        if (driveId != null && request.mediaQualities.isEmpty() && request.playlist == null && !request.driveChecked) {
            scope.launch {
                val direct = com.michelle.raouf.fetch_jet.feature.http_downloader.googleDriveDownloadUrl(request.url) ?: request.url
                val probe = com.michelle.raouf.fetch_jet.feature.http_downloader.probeLink(direct, request.toRequestHeaders())
                val refused = probe is com.michelle.raouf.fetch_jet.feature.http_downloader.LinkProbeResult.Failed &&
                        (probe.code == com.michelle.raouf.fetch_jet.feature.http_downloader.LinkProbeCode.WEB_PAGE ||
                                probe.code == com.michelle.raouf.fetch_jet.feature.http_downloader.LinkProbeCode.ROBOT)
                if (refused) openDriveVideoPage(driveId, request)
                else handleExternalRequest(request.copy(driveChecked = true))
            }
            return
        }
        if (request.mediaQualities.isNotEmpty() || request.direct) {
            startExternalDirectly(request)
            return
        }
        if (request.reading != null || request.readingFailed.isNotBlank()) {
            showCourseReading(request)
            return
        }
        if (request.playlist == null) {
            val tasks = queueRepository.currentVisibleTasks().filter { it.engineType != EngineType.MEDIA_STREAM }
            val existing = unfinishedTaskFor(tasks, request.url)
            if (existing != null) {
                showExistingTask(existing)
                return
            }
            val finished = finishedTaskFor(tasks, request.url)
            if (finished != null) {
                showFileConflict(request, finished)
                return
            }
        }
        if (pendingExternalConflict == null) {
            _uiState.update { it.copy(fileConflictAlert = null, duplicateTaskAlert = null) }
        }
        browserReviewPage = request.browserPage
        pendingExternalUrl = request.url
        pendingExternalHeaders = request.toRequestHeaders()
        pendingExternalFileName = request.fileName.ifBlank { null }
        pendingExternalPlaylist = request.playlist
        onEvent(DashboardUiEvent.OnUrlChanged(request.url))
        onEvent(DashboardUiEvent.OnToggleAddDialog(true))
        request.playlist?.let { playlist ->
            _uiState.update {
                it.copy(
                    detectedEngine = EngineType.MEDIA_STREAM,
                    isInspectingMedia = false,
                    inspectedPlaylist = markPlaylist(playlist),
                    playlistOldestFirst = false,
                    inspectedMediaQualities = emptyList(),
                    inspectedMediaTitle = playlist.title,
                    inspectMediaError = null,
                    isClipRangeEnabled = false,
                    courseReading = null
                )
            }
        }
    }

    /**
     * The extension is reading a course in the browser (a few seconds per 10 lectures): the Add
     * dialog opens on the course at once and counts the lectures, then the list replaces it.
     */
    internal fun showCourseReading(request: com.michelle.raouf.fetch_jet.core.network.ExternalDownloadRequest) {
        val s = _uiState.value
        if (request.reading != null && (!s.isAddDialogVisible || s.inputUrl != request.url)) {
            pendingExternalUrl = request.url
            pendingExternalHeaders = request.toRequestHeaders()
            pendingExternalFileName = null
            pendingExternalPlaylist = null
            _uiState.update { it.copy(courseReading = request.reading) }
            onEvent(DashboardUiEvent.OnUrlChanged(request.url))
            onEvent(DashboardUiEvent.OnToggleAddDialog(true))
        }
        if (_uiState.value.inputUrl != request.url) return
        _uiState.update {
            if (request.reading != null) it.copy(
                detectedEngine = EngineType.MEDIA_STREAM,
                isInspectingMedia = true,
                courseReading = request.reading,
                inspectedPlaylist = null,
                inspectedMediaQualities = emptyList(),
                inspectMediaError = null
            ) else it.copy(
                isInspectingMedia = false,
                courseReading = null,
                inspectMediaError = request.readingFailed
            )
        }
    }

    /**
     * The scissors button in the extension: the Add dialog opens on this link with the chosen
     * quality selected and the clip range switched on, so the user sets From / To and downloads.
     */
    internal fun openClipDialog(request: com.michelle.raouf.fetch_jet.core.network.ExternalDownloadRequest) {
        val qualities = request.mediaQualities
        val selected = qualities.firstOrNull { it.isSelected } ?: qualities.first()
        pendingExternalUrl = request.url
        pendingExternalHeaders = request.toRequestHeaders()
        pendingExternalFileName = request.fileName.ifBlank { null }
        pendingSelectedFormatId = selected.formatId
        // Every stream quality has the same format id: its own link tells them apart.
        pendingSelectedVariant = if (selected.formatId == com.michelle.raouf.fetch_jet.feature.media_extractor.HlsDownloader.FORMAT_ID) selected.directUrl else ""
        onEvent(DashboardUiEvent.OnUrlChanged(request.url))
        onEvent(DashboardUiEvent.OnToggleAddDialog(true))
        val duration = qualities.maxOfOrNull { it.durationSeconds }?.coerceAtLeast(0L) ?: 0L
        _uiState.update {
            it.copy(
                detectedEngine = EngineType.MEDIA_STREAM,
                inspectedMediaQualities = qualities.map { q -> q.copy(isSelected = q === selected) },
                inspectedMediaTitle = selected.videoTitle,
                mediaDurationSeconds = duration,
                isInspectingMedia = false,
                inspectMediaError = null,
                isClipRangeEnabled = request.openClip,
                clipStartTime = if (request.openClip) "00:00:00" else "",
                clipEndTime = if (!request.openClip) "" else if (duration > 0) formatSecondsToHhMm(duration) else "00:10:00"
            )
        }
        refreshSuggestedFileName()
    }

    /**
     * A Drive file its owner keeps from being downloaded still plays in the page: its video
     * page goes to the media engine (with the browser's cookies), like any video site.
     */
    private fun openDriveVideoPage(id: String, request: com.michelle.raouf.fetch_jet.core.network.ExternalDownloadRequest) {
        val page = "https://drive.google.com/file/d/$id/view"
        pendingExternalUrl = page
        pendingExternalHeaders = request.toRequestHeaders()
        pendingExternalFileName = request.fileName.ifBlank { null }
        pendingExternalPlaylist = null
        onEvent(DashboardUiEvent.OnUrlChanged(page))
        onEvent(DashboardUiEvent.OnToggleAddDialog(true))
        onEvent(DashboardUiEvent.OnEngineSelected(EngineType.MEDIA_STREAM))
        onEvent(DashboardUiEvent.OnInspectMediaClicked)
        com.michelle.raouf.fetch_jet.core.network.ExternalDownloadBridge.showAndFocus()
    }

    /**
     * The browser already chose everything (quality picked in the extension popup, or a
     * "download now" click): queue it without showing the Add dialog.
     */
    internal fun startExternalDirectly(
        request: com.michelle.raouf.fetch_jet.core.network.ExternalDownloadRequest,
        forceOverwrite: Boolean = false,
        overrideFileName: String? = null
    ) {
        scope.launch {
            val state = _uiState.value
            val ownList = com.michelle.raouf.fetch_jet.feature.playlist_group.PlaylistStore.forLink(request.url, request.referer)
                ?.takeIf { it.folder.isNotBlank() }
            val destDir = ownList?.folder
                ?: com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings.siteFolderFor(request.url, request.referer)?.folder
                ?: state.destinationPath.ifBlank { queueRepository.pathResolver.getDownloadsDirectory() }
            val qualities = request.mediaQualities
            val selected = qualities.firstOrNull { it.isSelected } ?: qualities.firstOrNull()
            val rawName = request.fileName.ifBlank {
                val title = selected?.videoTitle
                if (!title.isNullOrBlank()) "$title.${selected.format.ifBlank { "mp4" }}" else ""
            }
            val readable = if (overrideFileName == null)
                com.michelle.raouf.fetch_jet.feature.media_extractor.facebookFileName(request.url, request.referer, rawName)
            else null
            val fileName = (overrideFileName ?: readable?.let { getUniqueFileName(destDir, it) } ?: rawName).ifBlank { null }
                ?.let { queueRepository.pathResolver.sanitizeFileName(it) }
            // The file is already in the folder: ask, like the Add dialog does, instead of
            // quietly saving "name (1).mp4".
            if (fileName != null && !forceOverwrite && overrideFileName == null &&
                AppFileSystem.exists("$destDir/$fileName".toPath())
            ) {
                pendingExternalConflict = request
                _uiState.update {
                    it.copy(
                        fileConflictAlert = FileConflictData(
                            fileName = fileName,
                            destinationPath = destDir,
                            suggestedNewName = getUniqueFileName(destDir, fileName)
                        )
                    )
                }
                com.michelle.raouf.fetch_jet.core.network.ExternalDownloadBridge.showAndFocus()
                return@launch
            }
            val paired = request.audioUrl.isNotBlank()
            val engine =
                if (qualities.isNotEmpty() || paired) EngineType.MEDIA_STREAM else engineForDirectFile(
                    request.url
                )
            // The same video + quality already downloading or queued (a double click in the
            // popup, the page sending twice): do not start it a second time.
            val wantedFormat = selected?.formatId
            val sameLink = queueRepository.currentVisibleTasks().filter { t ->
                (sameFileLink(t.url, request.url) || sameFileLink(t.originalUrl.orEmpty(), request.url)) &&
                        (wantedFormat == null || t.formatId == wantedFormat)
            }
            val finished = finishedTaskFor(sameLink, request.url)
            if (finished != null && !forceOverwrite && overrideFileName == null) {
                showFileConflict(request, finished)
                return@launch
            }
            val same = unfinishedTaskFor(sameLink, request.url)
            if (same != null) {
                // Paused → continue it; running / queued → just show it. Never a silent no-op.
                if (same.status == DownloadStatus.PAUSED) {
                    queueRepository.resumeTask(same.id)
                    _uiState.update { it.copy(selectedTab = DashboardTab.ALL) }
                    revealTask(same.id)
                    com.michelle.raouf.fetch_jet.core.network.ExternalDownloadBridge.showAndFocus()
                } else showExistingTask(same)
                return@launch
            }
            if (engine == EngineType.MEDIA_STREAM && qualities.isEmpty() && !paired) {
                // A video page without a chosen quality still needs the inspector. The name the
                // extension chose (the page title for an HLS playlist) is kept for the file.
                pendingExternalUrl = request.url
                pendingExternalHeaders = request.toRequestHeaders()
                pendingExternalFileName = request.fileName.ifBlank { null }
                pendingExternalPlaylist = null
                onEvent(DashboardUiEvent.OnUrlChanged(request.url))
                onEvent(DashboardUiEvent.OnToggleAddDialog(true))
                return@launch
            }
            queueRepository.enqueueTask(
                url = request.url,
                customDestinationPath = destDir,
                customFileName = fileName,
                disableUpload = state.disableTorrentUpload,
                mediaQualities = qualities,
                maxDownloadSpeedBytesPerSec = state.selectedDownloadSpeedLimitBytes,
                maxUploadSpeedBytesPerSec = state.selectedUploadSpeedLimitBytes,
                forcedEngineType = engine,
                requestHeaders = request.toRequestHeaders(),
                pairedAudioUrl = request.audioUrl.ifBlank { null },
                sortByType = ownList == null,
                playlistId = ownList?.id.orEmpty(),
                playlistTitle = ownList?.title.orEmpty()
            ).onSuccess { task ->
                _uiEffect.emit(
                    DashboardUiEffect.ShowToast(
                        LocalizationManager.Strings.sysStartedDownload(startedName(task.fileName, task.url))
                    )
                )
                showGroupOf(task)
                revealTask(task.id)
            }.onFailure { error ->
                _uiEffect.emit(
                    DashboardUiEffect.ShowToast(
                        LocalizationManager.Strings.sysCouldNotStartDownload(
                            DownloadErrorClassifier.inspectionMessage(error.message, LocalizationManager.Strings.sysUnknownError)
                        )
                    )
                )
            }
        }
    }

    private fun unfinishedTaskFor(tasks: List<DownloadTask>, url: String): DownloadTask? {
        val unfinished = tasks.filter { t ->
            t.status != DownloadStatus.COMPLETED && t.status != DownloadStatus.ERROR &&
                    (sameFileLink(t.url, url) || sameFileLink(t.originalUrl.orEmpty(), url))
        }
        return unfinished.firstOrNull { it.status != DownloadStatus.PAUSED && it.status != DownloadStatus.IDLE }
            ?: unfinished.firstOrNull()
    }

    private fun finishedTaskFor(tasks: List<DownloadTask>, url: String): DownloadTask? =
        tasks.filter { t ->
            t.status == DownloadStatus.COMPLETED && t.fileName.isNotBlank() &&
                    (sameFileLink(t.url, url) || sameFileLink(t.originalUrl.orEmpty(), url)) &&
                    AppFileSystem.exists("${t.destinationPath}/${t.fileName}".toPath())
        }.maxByOrNull { it.createdAtEpochMs }

    private fun showFileConflict(request: com.michelle.raouf.fetch_jet.core.network.ExternalDownloadRequest, task: DownloadTask) {
        pendingExternalConflict = request
        _uiState.update {
            it.copy(
                isAddDialogVisible = false,
                duplicateTaskAlert = null,
                fileConflictAlert = FileConflictData(
                    fileName = task.fileName,
                    destinationPath = task.destinationPath,
                    suggestedNewName = getUniqueFileName(task.destinationPath, task.fileName)
                )
            )
        }
        com.michelle.raouf.fetch_jet.core.network.ExternalDownloadBridge.showAndFocus()
    }

    private fun showExistingTask(task: DownloadTask) {
        _uiState.update { it.copy(selectedTab = DashboardTab.ALL) }
        scope.launch {
            com.michelle.raouf.fetch_jet.core.network.ExternalDownloadBridge.showAndFocus()
            _uiEffect.subscriptionCount.first { it > 0 }
            _uiState.update { it.copy(selectedTab = DashboardTab.ALL) }
            showGroupOf(task)
            revealTask(task.id)
            val strings = LocalizationManager.Strings
            val message =
                if (task.status == DownloadStatus.PAUSED || task.status == DownloadStatus.IDLE) strings.duplicateDialogSubtitle
                else strings.sysAlreadyDownloading
            _uiEffect.emit(DashboardUiEffect.ShowToast(message))
        }
    }

    /**
     * "Download all links" from the browser: every link is queued straight away as a plain
     * HTTP download into the default folder (a dialog per link would be unusable). Links the
     * app already has are skipped. [review]: nothing starts, every link opens in the Add
     * dialog's list (links a web page could have sent).
     */
    fun handleExternalBatch(
        requests: List<com.michelle.raouf.fetch_jet.core.network.ExternalDownloadRequest>,
        review: Boolean = false
    ) {
        if (requests.size == 1 && publicModelId(requests.first().url) != null) {
            handleExternalRequest(requests.first())
            return
        }
        scope.launch {
            val existing = queueRepository.visibleTasksFlow.value
            var added = 0
            var skipped = 0
            val mediaPages =
                mutableListOf<com.michelle.raouf.fetch_jet.core.network.ExternalDownloadRequest>()
            val chosenDir =
                _uiState.value.destinationPath.ifBlank { queueRepository.pathResolver.getDownloadsDirectory() }
            // Like a playlist: several files from one page go into a folder named after the page,
            // so they do not mix with everything else in the downloads folder.
            val files = if (review) 0 else requests.count {
                (it.url.startsWith(
                    "http",
                    true
                ) || com.michelle.raouf.fetch_jet.feature.http_downloader.isFtpLink(it.url)) && engineForDirectFile(it.url) != EngineType.MEDIA_STREAM
            }
            val group = requests.firstNotNullOfOrNull { it.group.ifBlank { null } }
                ?: requests.firstNotNullOfOrNull { r ->
                    val address = r.referer.substringAfter("://", "").substringBefore('?')
                        .substringBefore('#')
                    address.split('/').drop(1).lastOrNull { it.isNotBlank() }
                        ?: address.substringBefore('/').removePrefix("www.").ifBlank { null }
                }
            val folder = group?.let {
                queueRepository.pathResolver.sanitizeFileName(it).trim().trimEnd('.')
            }.orEmpty().takeIf { files >= 2 }.orEmpty()
            val destDir =
                if (folder.isBlank()) chosenDir else "${chosenDir.trimEnd('/', '\\')}/$folder"
            if (folder.isNotBlank()) try {
                AppFileSystem.createDirectories(destDir.toPath())
            } catch (_: Exception) {
            }
            var firstAdded = ""
            for (req in requests) {
                if (!(req.url.startsWith("http://", true) || req.url.startsWith(
                        "https://",
                        true
                    ) || req.url.startsWith("magnet:", true) ||
                            com.michelle.raouf.fetch_jet.feature.http_downloader.isFtpLink(req.url))
                ) {
                    skipped++; continue
                }
                if (existing.any { isSameDownload(it, req.url) }) {
                    skipped++; continue
                }
                val engine = engineForDirectFile(req.url)
                if (review || engine == EngineType.MEDIA_STREAM) {
                    mediaPages += req; continue
                } // a video page: needs the inspector (the Add dialog's link list below)
                val reqDir = (if (folder.isBlank()) com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings
                    .siteFolderFor(req.url, req.referer)?.folder else null) ?: destDir
                val name = req.fileName.ifBlank { null }
                    ?.let { queueRepository.pathResolver.sanitizeFileName(it) }
                    ?.let { freeFileName(reqDir, it) }
                queueRepository.enqueueTask(
                    url = req.url,
                    customDestinationPath = reqDir,
                    customFileName = name,
                    keepExistingFiles = true,
                    disableUpload = _uiState.value.disableTorrentUpload,
                    maxDownloadSpeedBytesPerSec = _uiState.value.selectedDownloadSpeedLimitBytes,
                    maxUploadSpeedBytesPerSec = _uiState.value.selectedUploadSpeedLimitBytes,
                    forcedEngineType = engine,
                    requestHeaders = req.toRequestHeaders(),
                    sortByType = folder.isBlank()
                ).onSuccess { added++; if (firstAdded.isEmpty()) firstAdded = it.id }.onFailure { skipped++ }
            }
            if (firstAdded.isNotEmpty()) revealTask(firstAdded)
            if (mediaPages.isNotEmpty()) {
                pendingBatchHeaders = mediaPages.associate { it.url to it.toRequestHeaders() }
                onEvent(DashboardUiEvent.OnUrlChanged(mediaPages.joinToString("\n") { it.url }))
                onEvent(DashboardUiEvent.OnToggleAddDialog(true))
                if (mediaPages.size >= 2) group?.let { name ->
                    _uiState.update {
                        it.copy(
                            linkListFolder = queueRepository.pathResolver.sanitizeFileName(name)
                                .trim().trimEnd('.')
                        )
                    }
                }
                com.michelle.raouf.fetch_jet.core.network.ExternalDownloadBridge.showAndFocus()
            }
            if (added > 0 || skipped > 0 || mediaPages.isEmpty()) {
                _uiEffect.emit(
                    DashboardUiEffect.ShowToast(
                        LocalizationManager.Strings.sysQueuedFromBrowser(added, skipped)
                    )
                )
            }
        }
    }

    /** Mirrors BehaviorSettings into the UI state so screens read state and send events only. */
    internal fun observeBehaviorSettings() {
        scope.launch {
            BehaviorSettings.connections.collect { n ->
                _uiState.update {
                    it.copy(
                        defaultConnections = n
                    )
                }
            }
        }
        scope.launch {
            BehaviorSettings.monitorClipboard.collect { on ->
                _uiState.update {
                    it.copy(
                        monitorClipboard = on
                    )
                }
            }
        }
        scope.launch {
            BehaviorSettings.clipboardVideoPages.collect { on ->
                _uiState.update {
                    it.copy(
                        clipboardVideoPages = on
                    )
                }
            }
        }
        scope.launch {
            BehaviorSettings.sortIntoFolders.collect { on ->
                _uiState.update {
                    it.copy(
                        sortIntoFolders = on
                    )
                }
            }
        }
        scope.launch {
            BehaviorSettings.videoPreference.collect { mode -> _uiState.update { it.copy(videoPreference = mode.name) } }
        }
        scope.launch {
            BehaviorSettings.groupByFolder.collect { on ->
                _uiState.update { if (on) it.copy(groupByFolder = true) else it.copy(groupByFolder = false, openFolder = null) }
            }
        }
        scope.launch {
            BehaviorSettings.taskSort.collect { name ->
                val sort = TaskSortOption.entries.firstOrNull { it.name == name } ?: TaskSortOption.DATE_DESC
                _uiState.update { state ->
                    state.copy(sortOption = sort, filteredTasks = filterTasks(state.allTasks, state.selectedTab, sort))
                }
            }
        }
        scope.launch {
            BehaviorSettings.extractArchives.collect { on ->
                _uiState.update { it.copy(extractArchives = on) }
            }
        }
        scope.launch {
            queueRepository.scanEvents.collect { event ->
                val strings = LocalizationManager.Strings
                val text = when (event.outcome) {
                    com.michelle.raouf.fetch_jet.feature.file_scan.ScanOutcome.THREAT -> strings.scanThreat(event.name, event.detail)
                    com.michelle.raouf.fetch_jet.feature.file_scan.ScanOutcome.BLOCKED -> strings.scanBlockedToast(event.name)
                    com.michelle.raouf.fetch_jet.feature.file_scan.ScanOutcome.FAILED -> strings.scanFailed(event.name, event.detail)
                    com.michelle.raouf.fetch_jet.feature.file_scan.ScanOutcome.NO_SCANNER -> strings.scanNoScanner
                    else -> null
                }
                if (text != null) _uiEffect.emit(DashboardUiEffect.ShowToast(text))
            }
        }
        scope.launch {
            queueRepository.archiveEvents.collect { event ->
                val strings = LocalizationManager.Strings
                val failure = event.error
                if (event.needsPassword && event.taskId.isNotEmpty()) {
                    _uiState.update {
                        it.copy(archivePassword = ArchivePasswordAsk(event.taskId, event.name, event.wrongPassword))
                    }
                    return@collect
                }
                _uiEffect.emit(
                    DashboardUiEffect.ShowToast(
                        if (event.started) strings.extractStarted(event.name)
                        else if (failure == null) strings.extractedDone(event.name, event.files)
                        else strings.extractFailed(event.name, failure)
                    )
                )
            }
        }
    }

    internal fun observeQueue() {

        scope.launch {
            queueRepository.allTasksFlow.collect { everything ->

                com.michelle.raouf.fetch_jet.core.power.WhenDone.onTasks(everything, scope)

                askFileAccessForFailedWrites(everything)

                val tasks = everything.filter { !it.hidden }
                BrowserRecapture.active()?.let { session ->
                    if (tasks.none { it.id == session.taskId && it.url == session.originalUrl && it.canReplaceHttpLink() }) {
                        BrowserRecapture.cancel(session.taskId)
                    }
                }

                _uiState.update { state ->
                    val waiting = state.linkRefreshNeeded
                        ?.let { prompt -> tasks.firstOrNull { it.id == prompt.id && it.url == prompt.url && it.canReplaceHttpLink() } }
                    val refresh = waiting ?: tasks.firstOrNull { task ->
                        task.needsLinkRefresh() && BrowserRecapture.active()?.taskId != task.id &&
                            state.allTasks.any { previous ->
                                previous.id == task.id && previous.url == task.url &&
                                    (previous.status == DownloadStatus.CONNECTING || previous.status == DownloadStatus.DOWNLOADING)
                            }
                    }

                    val filtered = filterTasks(tasks, state.selectedTab, state.sortOption)

                    val activeTasks = tasks.filter { it.status == DownloadStatus.DOWNLOADING }

                    val totalDlSpeed = activeTasks.sumOf { it.downloadSpeedBytesPerSec }

                    val totalUlSpeed = activeTasks.sumOf { it.uploadSpeedBytesPerSec }

                    state.copy(
                        linkRefreshNeeded = refresh,

                        allTasks = tasks,

                        filteredTasks = filtered,

                        totalDownloadSpeedBytesPerSec = totalDlSpeed,

                        totalUploadSpeedBytesPerSec = totalUlSpeed,

                        hidden = state.hidden.copy(
                            lockType = HiddenStore.state.value.lockType,
                            tasks = hiddenTasksFor(everything, state.hidden.unlocked)
                        )

                    ).withoutEmptyHiddenGroup()

                }

            }

        }

    }

    fun onEvent(event: DashboardUiEvent) {

        when (event) {
            DashboardUiEvent.OnGrabPageClicked, DashboardUiEvent.OnGrabCancelClicked, is DashboardUiEvent.OnGrabDepthChanged, is DashboardUiEvent.OnGrabGroupToggled -> handleSiteGrabEvent(event)

            is DashboardUiEvent.OnEngineSelected, is DashboardUiEvent.OnClipboardLink, DashboardUiEvent.OnClipboardOfferAccepted, DashboardUiEvent.OnClipboardOfferDismissed, is DashboardUiEvent.OnFileNameChanged, is DashboardUiEvent.OnChecksumChanged, is DashboardUiEvent.OnModelChoice, DashboardUiEvent.OnTestLinkClicked, is DashboardUiEvent.OnUrlChanged, is DashboardUiEvent.OnDestinationPathChanged, is DashboardUiEvent.OnDisableTorrentUploadToggled, is DashboardUiEvent.OnToggleAddDialog, DashboardUiEvent.OnAddDownloadClicked, DashboardUiEvent.OnInspectTorrentClicked, DashboardUiEvent.OnInspectMediaClicked, is DashboardUiEvent.OnMediaQualitySelectionToggled, is DashboardUiEvent.OnClipStartTimeChanged, is DashboardUiEvent.OnClipEndTimeChanged, is DashboardUiEvent.OnToggleClipFastMode, is DashboardUiEvent.OnAudioConvertFormatSelected, is DashboardUiEvent.OnPlaylistEntryToggled, is DashboardUiEvent.OnLinkListEntryToggled, is DashboardUiEvent.OnLinkListSelectAll, is DashboardUiEvent.OnLinkListFolderChanged, is DashboardUiEvent.OnLinkListTorrentFileToggled, is DashboardUiEvent.OnLinkListTorrentFilePriority, is DashboardUiEvent.OnLinkListTorrentSelectAll, is DashboardUiEvent.OnLinkListQualitySelected, is DashboardUiEvent.OnLinkListRetryInspect, is DashboardUiEvent.OnPlaylistSelectAll, is DashboardUiEvent.OnPlaylistFolderChanged, is DashboardUiEvent.OnPlaylistQualityChanged, DashboardUiEvent.OnPlaylistUseSingleVideo, is DashboardUiEvent.OnPlaylistOldestFirst, is DashboardUiEvent.OnScheduleChanged, is DashboardUiEvent.OnConnectionsChanged, is DashboardUiEvent.OnToggleClipRange, is DashboardUiEvent.OnSelectAllMediaQualitiesToggled, is DashboardUiEvent.OnSubtitleToggled, is DashboardUiEvent.OnToggleEmbedSubtitles, is DashboardUiEvent.OnSubtitleFormatSelected, is DashboardUiEvent.OnTorrentFileSelectionToggled, is DashboardUiEvent.OnTorrentFilePriorityChanged, is DashboardUiEvent.OnSelectAllTorrentFilesToggled -> handleAddDialogEvent(
                event
            )

            is DashboardUiEvent.OnPauseClicked, is DashboardUiEvent.OnResumeClicked, is DashboardUiEvent.OnRecoverSectionClicked, is DashboardUiEvent.OnCancelClicked, is DashboardUiEvent.OnRemoveClicked, is DashboardUiEvent.OnRemoveSelectedClicked, is DashboardUiEvent.OnExportLinksClicked, is DashboardUiEvent.OnConfirmRemoveClicked, DashboardUiEvent.OnConfirmBrowserFallback, DashboardUiEvent.OnDismissBrowserFallback, DashboardUiEvent.OnConfirmCancelClicked, DashboardUiEvent.OnResumeExistingDuplicateClicked, DashboardUiEvent.OnRestartDuplicateClicked, DashboardUiEvent.OnDismissDuplicateDialog, DashboardUiEvent.OnConfirmOverwriteClicked, is DashboardUiEvent.OnSaveAsCopyClicked, DashboardUiEvent.OnDismissFileConflictDialog, DashboardUiEvent.OnDismissCancelDialog, DashboardUiEvent.OnDismissRemoveDialog, is DashboardUiEvent.OnDownloadSpeedLimitChanged, is DashboardUiEvent.OnUploadSpeedLimitChanged, DashboardUiEvent.OnPauseAllClicked, DashboardUiEvent.OnResumeAllClicked, is DashboardUiEvent.OnTaskTorrentFileSelectionToggled, is DashboardUiEvent.OnTaskTorrentFilePriorityChanged, is DashboardUiEvent.OnTaskPriorityChanged -> handleTaskEvent(
                event
            )

            is DashboardUiEvent.OnMonitorClipboardChanged, is DashboardUiEvent.OnClipboardVideoPagesChanged, is DashboardUiEvent.OnSortIntoFoldersChanged, is DashboardUiEvent.OnGroupByFolderChanged, is DashboardUiEvent.OnVideoPreferenceChanged, is DashboardUiEvent.OnExtractArchivesChanged, is DashboardUiEvent.OnGlobalDownloadSpeedLimitChanged, is DashboardUiEvent.OnGlobalUploadSpeedLimitChanged, is DashboardUiEvent.OnSpeedDisplayUnitChanged, is DashboardUiEvent.OnSpeedPresetChanged, DashboardUiEvent.OnApplySettingsClicked, DashboardUiEvent.OnThemeToggled, is DashboardUiEvent.OnThemeModeChanged, is DashboardUiEvent.OnLanguageChanged, is DashboardUiEvent.OnTabSelected, is DashboardUiEvent.OnSortChanged, is DashboardUiEvent.OnDefaultConnectionsChanged, DashboardUiEvent.OnDownloadYtDlpClicked -> handleSettingsEvent(
                event
            )

            is DashboardUiEvent.OnShareTaskClicked,
            DashboardUiEvent.OnDismissShareSheet,
            is DashboardUiEvent.OnSendToDeviceClicked,
            DashboardUiEvent.OnConfirmPairingClicked,
            DashboardUiEvent.OnCancelPairingClicked,
            is DashboardUiEvent.OnUnpairDeviceClicked,
            DashboardUiEvent.OnBlockPairingClicked,
            DashboardUiEvent.OnDismissReceiveClicked,
            is DashboardUiEvent.OnUnblockDeviceClicked,
            is DashboardUiEvent.OnManualConnectClicked -> handleDeviceSyncEvent(event)

            is DashboardUiEvent.OnHideTargets, DashboardUiEvent.OnHiddenNoticeShown, is DashboardUiEvent.OnAddHiddenToggled, DashboardUiEvent.OnHiddenAddDownload, is DashboardUiEvent.OnUnhideTasks,
            DashboardUiEvent.OnUnhideAll, is DashboardUiEvent.OnHiddenSetPin, is DashboardUiEvent.OnHiddenUnlock,
            DashboardUiEvent.OnHiddenLock, DashboardUiEvent.OnHiddenCover, DashboardUiEvent.OnHiddenReauth, is DashboardUiEvent.OnHiddenChangePin, is DashboardUiEvent.OnHiddenRemoveLock,
            is DashboardUiEvent.OnHiddenOpenFile, is DashboardUiEvent.OnHiddenPlayClicked, DashboardUiEvent.OnHiddenGroupPlayClicked, DashboardUiEvent.OnHiddenClosePlayer, DashboardUiEvent.OnHiddenEncryptNoticeAccepted,
            DashboardUiEvent.OnHiddenEncryptNoticeDismissed, DashboardUiEvent.OnHiddenShowRecoveryCode,
            DashboardUiEvent.OnHiddenRecoveryCodeShown, is DashboardUiEvent.OnHiddenRestoreWithCode,
            DashboardUiEvent.OnHiddenForgotPin, is DashboardUiEvent.OnHiddenResetPin, DashboardUiEvent.OnHiddenResetCancel -> handleHiddenEvent(event)

            DashboardUiEvent.OnBackupExportRequested, DashboardUiEvent.OnBackupWritten,
            is DashboardUiEvent.OnBackupRestoreText, DashboardUiEvent.OnBackupNoticeShown -> handleBackupEvent(event)

            is DashboardUiEvent.OnHiddenOpenPlaylist, is DashboardUiEvent.OnHiddenOpenFolder, DashboardUiEvent.OnHiddenCloseGroup,
            is DashboardUiEvent.OnUnhideGroup, is DashboardUiEvent.OnHiddenGroupPause, is DashboardUiEvent.OnHiddenGroupResume -> handleHiddenGroupEvent(event)

            is DashboardUiEvent.OnExtractTaskClicked -> queueRepository.extractNow(event.taskId)
            is DashboardUiEvent.OnArchivePasswordEntered -> {
                _uiState.update { it.copy(archivePassword = null) }
                if (event.password.isNotEmpty()) queueRepository.extractNow(event.taskId, event.password)
            }
            DashboardUiEvent.OnArchivePasswordDismissed -> _uiState.update { it.copy(archivePassword = null) }
            is DashboardUiEvent.OnCopyTaskLink -> scope.launch {
                val link = queueRepository.allTasksFlow.value.firstOrNull { it.id == event.taskId }?.url?.trim().orEmpty()
                if (link.isNotBlank()) {
                    _uiEffect.emit(DashboardUiEffect.CopyText(link))
                    _uiEffect.emit(DashboardUiEffect.ShowToast(LocalizationManager.Strings.copied))
                }
            }
            is DashboardUiEvent.OnReplaceTaskLink -> replaceTaskLink(event.taskId, event.pastedUrl)
            is DashboardUiEvent.OnRefreshTaskLink -> refreshTaskLink(event.taskId, event.inApp)
            is DashboardUiEvent.OnRequestLinkRefresh -> {
                val task = queueRepository.allTasksFlow.value.firstOrNull {
                    it.id == event.taskId && !it.hidden && it.canReplaceHttpLink()
                }
                if (task != null) _uiState.update { it.copy(linkRefreshNeeded = task) }
            }
            is DashboardUiEvent.OnCancelTaskLinkRefresh -> BrowserRecapture.cancel(event.taskId)
            is DashboardUiEvent.OnConfirmLinkRefreshNeeded -> {
                val task = _uiState.getAndUpdate { it.copy(linkRefreshNeeded = null) }.linkRefreshNeeded
                if (task != null) refreshTaskLink(task.id, event.inApp)
            }
            DashboardUiEvent.OnDismissLinkRefreshNeeded -> _uiState.update { it.copy(linkRefreshNeeded = null) }
            DashboardUiEvent.OnConfirmLinkReplacementRestart -> {
                val replacement = pendingLinkReplacement.getAndUpdate { null }
                _uiState.update { it.copy(linkReplacementRestartName = null) }
                if (replacement != null) scope.launch { applyTaskLinkReplacement(replacement, restart = true) }
            }
            DashboardUiEvent.OnDismissLinkReplacementRestart -> {
                pendingLinkReplacement.value = null
                _uiState.update { it.copy(linkReplacementRestartName = null) }
            }

            is DashboardUiEvent.OnAudioCompressClicked,
            is DashboardUiEvent.OnAudioCompressSettingsChanged,
            DashboardUiEvent.OnAudioCompressStartClicked,
            is DashboardUiEvent.OnAudioCompressDeleteCopy,
            is DashboardUiEvent.OnAudioCompressDeleteOriginalChanged,
            DashboardUiEvent.OnDismissAudioCompress -> handleAudioCompressEvent(event)

            is DashboardUiEvent.OnVideoCutClicked,
            is DashboardUiEvent.OnVideoCutModeChosen,
            is DashboardUiEvent.OnVideoCutRangeChanged,
            DashboardUiEvent.OnVideoCutStartClicked,
            DashboardUiEvent.OnVideoCutCancelClicked,
            DashboardUiEvent.OnDismissVideoCut,
            is DashboardUiEvent.OnVideoCutDeleteClip,
            is DashboardUiEvent.OnVideoCutDeleteOriginalChanged,
            is DashboardUiEvent.OnVideoCutShowClips -> handleVideoCutEvent(event)

            is DashboardUiEvent.OnMergeVideosClicked,
            is DashboardUiEvent.OnMergeMoveClicked,
            is DashboardUiEvent.OnMergeMoveTo,
            is DashboardUiEvent.OnMergeNameChanged,
            DashboardUiEvent.OnMergeStartClicked,
            DashboardUiEvent.OnMergeSaveAsCopyClicked,
            DashboardUiEvent.OnMergeOverwriteClicked,
            DashboardUiEvent.OnMergeConflictDismissed,
            DashboardUiEvent.OnMergeCancelClicked,
            DashboardUiEvent.OnDismissMerge -> handleVideoMergeEvent(event)

            is DashboardUiEvent.OnExtractAudioClicked -> extractAudio(event.taskId)

            is DashboardUiEvent.OnSubtitlesClicked,
            is DashboardUiEvent.OnSubtitleTrackToggled,
            DashboardUiEvent.OnSubtitlesAddClicked,
            DashboardUiEvent.OnDismissSubtitles -> handleSubtitlesEvent(event)

            is DashboardUiEvent.OnOpenPlaylist,
            DashboardUiEvent.OnClosePlaylist,
            is DashboardUiEvent.OnPlaylistGroupPause,
            is DashboardUiEvent.OnPlaylistGroupResume,
            is DashboardUiEvent.OnPlaylistGroupRemove,
            is DashboardUiEvent.OnPlaylistCheck,
            is DashboardUiEvent.OnPlaylistReadLanguages,
            is DashboardUiEvent.OnPlaylistAddLanguage,
            DashboardUiEvent.OnPlaylistLanguagesDismiss,
            is DashboardUiEvent.OnOpenFolderGroup, DashboardUiEvent.OnCloseFolderGroup,
            is DashboardUiEvent.OnFolderGroupPause, is DashboardUiEvent.OnFolderGroupResume,
            is DashboardUiEvent.OnFolderGroupRemove -> handlePlaylistGroupEvent(event)

            is DashboardUiEvent.OnTorrentDetailsOpened,
            DashboardUiEvent.OnTorrentDetailsClosed,
            is DashboardUiEvent.OnTorrentAddTracker,
            is DashboardUiEvent.OnTorrentRecheck,
            is DashboardUiEvent.OnTorrentFirstLastChanged,
            is DashboardUiEvent.OnTorrentCopyMagnet -> handleTorrentDetailsEvent(event)
        }

    }

    internal fun inspectTorrent() {

        val url = _uiState.value.inputUrl
        if (com.michelle.raouf.fetch_jet.feature.http_downloader.isFtpLink(url)) return

        if (url.isBlank()) {

            _uiState.update { it.copy(inspectError = LocalizationManager.Strings.sysEnterTorrentOrMagnetFirst) }

            return

        }

        inspectTorrentJob?.cancel()
        inspectTorrentJob = scope.launch {

            _uiState.update { it.copy(isInspectingTorrent = true, inspectError = null, inspectSignInSite = null, testLink = it.testLink?.takeIf { t -> t.testing }) }
            awaitUrlSettled()

            val parsedResult = queueRepository.torrentEngine.fetchAndParseTorrent(url)
            ensureActive()
            parsedResult

                .onSuccess { parsed ->

                    _uiState.update {

                        it.copy(

                            isInspectingTorrent = false,

                            inspectedTorrentName = parsed.name,

                            inspectedTorrentFiles = parsed.files,

                            inspectedTorrentWebSeeds = parsed.webSeeds

                        )

                    }
                    refreshSuggestedFileName()

                }

                .onFailure { err ->
                    val raw = err.message
                    val info = raw?.let {
                        DownloadErrorClassifier.classify(
                            errorMessage = it, url = url, supportsCredentials = true
                        )
                    }
                    val known = info != null &&
                        info.category != com.michelle.raouf.fetch_jet.domain.model.DownloadErrorCategory.UNKNOWN
                    val signIn = known &&
                        info?.category == com.michelle.raouf.fetch_jet.domain.model.DownloadErrorCategory.SIGN_IN_REQUIRED &&
                        url.trim().startsWith("http", ignoreCase = true)

                    _uiState.update {

                        it.copy(

                            isInspectingTorrent = false,

                            inspectSignInSite = if (signIn) signInSiteOf(url).ifBlank { null } else null,

                            // A page or a text that is not a .torrent file reads as bencode noise: say so plainly.
                            inspectError = if (known) info?.summary else LocalizationManager.Strings.errorTorrentFile

                        )

                    }

                }

        }

    }

    private fun showInspectedPlaylist(playlist: com.michelle.raouf.fetch_jet.feature.media_extractor.MediaPlaylist) {
        _uiState.update {
            it.copy(
                isInspectingMedia = false,
                inspectedPlaylist = markPlaylist(playlist),
                playlistOldestFirst = false,
                inspectedMediaQualities = emptyList(),
                inspectedSubtitles = emptyList(),
                inspectedMediaTitle = playlist.title,
                inspectMediaError = null,
                inspectMediaSignInSite = null,
                isClipRangeEnabled = false
            )
        }
        startPlaylistSizes()
    }

    private suspend fun tikTokPhotoLink(url: String): String? {
        if (com.michelle.raouf.fetch_jet.feature.media_extractor.galleryAlbumSource(url) != null) return url
        com.michelle.raouf.fetch_jet.feature.media_extractor.youtubeCommunityPostUrl(url)?.let { return it }
        com.michelle.raouf.fetch_jet.feature.media_extractor.redditPostUrl(url)?.let {
            return queueRepository.mediaEngine.resolveEffectiveMediaUrl(it)
        }
        val link = if (com.michelle.raouf.fetch_jet.feature.media_extractor.isTikTokShortUrl(url))
            queueRepository.mediaEngine.resolveEffectiveMediaUrl(url) else url
        return link.takeIf {
            com.michelle.raouf.fetch_jet.feature.media_extractor.isTikTokPhotoUrl(it) ||
                com.michelle.raouf.fetch_jet.feature.media_extractor.isInstagramPostUrl(it) ||
                com.michelle.raouf.fetch_jet.feature.media_extractor.isXPostUrl(it) ||
                com.michelle.raouf.fetch_jet.feature.media_extractor.isPinterestPostUrl(it)
        }
    }

    internal fun inspectMedia() {

        val url = _uiState.value.inputUrl
        if (com.michelle.raouf.fetch_jet.feature.http_downloader.isFtpLink(url)) return
        com.michelle.raouf.fetch_jet.feature.media_extractor.RefusedSites.reasonFor(url)?.let { reason ->
            inspectMediaJob?.cancel()
            _uiState.update {
                it.copy(
                    isInspectingMedia = false,
                    inspectedMediaQualities = emptyList(),
                    inspectedSubtitles = emptyList(),
                    inspectedPlaylist = null,
                    inspectMediaSignInSite = null,
                    inspectMediaError = refusedSiteText(reason)
                )
            }
            return
        }

        if (url.isBlank()) {

            _uiState.update { it.copy(inspectMediaError = LocalizationManager.Strings.sysEnterMediaUrlFirst) }

            return

        }

        inspectMediaJob?.cancel()
        inspectMediaJob = scope.launch {
            _uiState.update { it.copy(isInspectingMedia = true, inspectMediaError = null, inspectMediaSignInSite = null, testLink = it.testLink?.takeIf { t -> t.testing }) }
            awaitUrlSettled()
            // A playlist / channel link: list its videos (unless the user chose "only this video").
            if (_uiState.value.courseReading != null && pendingExternalUrl == url) return@launch
            val readByBrowser = pendingExternalPlaylist?.takeIf { pendingExternalUrl == url }
            val photoPost = tikTokPhotoLink(url)
            if (url != singleVideoUrl && (readByBrowser != null || photoPost != null || com.michelle.raouf.fetch_jet.feature.media_extractor.looksLikePlaylistUrl(
                    url
                ))
            ) {
                val playlist = readByBrowser ?: try {
                    withTimeoutOrNull(90_000L) {
                        queueRepository.inspectPlaylist(
                            photoPost ?: url,
                            headersForLink(url)
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (playlist != null && playlist !== readByBrowser && playlist.entries.size >= 2 &&
                    playlist.entries.count { !it.titled } * 2 > playlist.entries.size && _uiState.value.inputUrl == url
                ) {
                    // Only ids, no names (SoundCloud's personal lists): each link is read in the
                    // link list instead, with its name and quality, into the list's folder.
                    _uiState.update { it.copy(isInspectingMedia = false) }
                    onEvent(DashboardUiEvent.OnUrlChanged(playlist.entries.joinToString("\n") { it.url }))
                    _uiState.update {
                        it.copy(
                            linkListFolder = queueRepository.pathResolver.sanitizeFileName(
                                playlist.title
                            ).trim().trimEnd('.')
                        )
                    }
                    return@launch
                }
                if (playlist != null && (playlist.entries.size >= 2 || playlist.fromBrowser) && _uiState.value.inputUrl == url) {
                    showInspectedPlaylist(playlist)
                    return@launch
                }
                if (_uiState.value.inputUrl == url &&
                    com.michelle.raouf.fetch_jet.feature.media_extractor.galleryAlbumSource(url)?.sourceKind == "flickr"
                ) {
                    _uiState.update { it.copy(isInspectingMedia = false, inspectMediaError = LocalizationManager.Strings.galleryAlbumUnavailable) }
                    return@launch
                }
                // The link was changed meanwhile: its own inspection takes over.
                if (_uiState.value.inputUrl != url) {
                    _uiState.update { it.copy(isInspectingMedia = false) }
                    return@launch
                }
            }
            try {
                val qualities = withTimeoutOrNull(120_000L) {
                    queueRepository.inspectMediaQualities(
                        photoPost?.takeIf {
                            com.michelle.raouf.fetch_jet.feature.media_extractor.redditPostUrl(url) != null
                        } ?: url,
                        headersForLink(url)
                    )
                } ?: emptyList()
                if (_uiState.value.courseReading != null && pendingExternalUrl == url) return@launch
                if (_uiState.value.inputUrl != url) {
                    // Results of a link that is no longer in the box.
                    _uiState.update { it.copy(isInspectingMedia = false) }
                    return@launch
                }
                if (qualities.isEmpty()) {
                    val reason = com.michelle.raouf.fetch_jet.feature.media_extractor.lastMediaInspectionError()
                    if (photoPost != null &&
                        com.michelle.raouf.fetch_jet.feature.media_extractor.redditPostUrl(url) != null &&
                        reason?.contains("unable to access the Reddit API", ignoreCase = true) == true
                    ) {
                        val browserPost = com.michelle.raouf.fetch_jet.feature.media_extractor.inspectRedditPostWithSession(photoPost)
                        if (_uiState.value.inputUrl != url) return@launch
                        if (browserPost != null) {
                            showInspectedPlaylist(browserPost)
                            return@launch
                        }
                    }
                    // Instagram shows a logged-out visitor an empty page, so "no formats" there
                    // means "sign in".
                    val signIn = !queueRepository.lastInspectDrm && (
                        DownloadErrorClassifier.mediaNeedsSignIn(reason) ||
                            (url.contains("instagram.com", ignoreCase = true) &&
                                reason?.contains("no video formats", ignoreCase = true) == true)
                        )
                    _uiState.update {
                        it.copy(
                            isInspectingMedia = false,
                            inspectedMediaQualities = emptyList(),
                            inspectedSubtitles = emptyList(),
                            inspectedPlaylist = null,
                            inspectMediaSignInSite = if (signIn) signInSiteOf(
                                com.michelle.raouf.fetch_jet.feature.media_extractor.redditPostUrl(url) ?: url
                            ) else null,
                            inspectMediaError = if (queueRepository.lastInspectDrm) LocalizationManager.Strings.sysDrmProtected
                            else if (queueRepository.lastInspectRefused) LocalizationManager.Strings.sysSiteRefused
                            else if (signIn) LocalizationManager.Strings.errorSignInSummary
                            else DownloadErrorClassifier.inspectionMessage(reason, LocalizationManager.Strings.sysUnableToFetchFormats)
                        )
                    }
                } else {
                    val mediaTitle =
                        qualities.firstOrNull { !it.videoTitle.isNullOrBlank() }?.videoTitle
                    val duration =
                        qualities.map { it.durationSeconds }.maxOrNull()?.coerceAtLeast(0L) ?: 0L
                    val fullEnd = if (duration > 0) formatSecondsToHhMm(duration) else "00:10:00"

                    val wanted = pendingSelectedFormatId
                    val match = wanted?.let { com.michelle.raouf.fetch_jet.feature.media_extractor.askedQuality(qualities, it, pendingSelectedVariant) }
                    val picked = when {
                        match != null -> qualities.map { q -> q.copy(isSelected = q === match) }
                        wanted != null && com.michelle.raouf.fetch_jet.feature.media_extractor.isPublicCccEvent(url) ->
                            qualities.map { it.copy(isSelected = false) }
                        else -> qualities
                    }
                    pendingSelectedFormatId = null
                    pendingSelectedVariant = ""
                    _uiState.update {
                        it.copy(
                            isInspectingMedia = false,
                            inspectedMediaQualities = picked,
                            inspectedSubtitles = queueRepository.lastMediaSubtitles,
                            inspectedMediaTitle = mediaTitle,
                            mediaDurationSeconds = duration,
                            inspectMediaError = null,
                            clipStartTime = if (it.isClipRangeEnabled && (it.clipStartTime.isBlank() || it.clipStartTime == "00:00")) "00:00" else it.clipStartTime,
                            clipEndTime = if (it.isClipRangeEnabled && (it.clipEndTime.isBlank() || it.clipEndTime == "00:00")) fullEnd else it.clipEndTime
                        )
                    }
                    refreshSuggestedFileName()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (_uiState.value.courseReading != null && pendingExternalUrl == url) return@launch
                _uiState.update {
                    it.copy(
                        isInspectingMedia = false,
                        inspectedMediaQualities = emptyList(),
                        inspectedPlaylist = null,
                        inspectMediaSignInSite = null,
                        inspectMediaError = DownloadErrorClassifier.inspectionMessage(
                            e.message, LocalizationManager.Strings.sysFailedToInspectMediaQualities
                        )
                    )
                }
            }
        }

    }

    internal fun isSameDownload(task: DownloadTask, newUrl: String): Boolean {
        val trimmed = newUrl.trim()
        if (sameAddress(task.url, trimmed)) return true
        if (!task.originalUrl.isNullOrBlank() && sameAddress(task.originalUrl.orEmpty(), trimmed)) return true

        if (trimmed.contains("xt=urn:btih:", ignoreCase = true) && task.url.contains(
                "xt=urn:btih:",
                ignoreCase = true
            )
        ) {
            val hash1 = task.url.substringAfter("xt=urn:btih:").substringBefore("&")
            val hash2 = trimmed.substringAfter("xt=urn:btih:").substringBefore("&")
            if (hash1.isNotBlank() && hash1.equals(hash2, ignoreCase = true)) return true
        }
        return false
    }

    /**
     * Headers for a link in the Add dialog: the ones the extension sent with this very link,
     * else what the jar remembers for the link's site (a lesson pasted after another one came
     * from the browser), else nothing.
     */
    internal fun headersForLink(url: String): Map<String, String> {
        if (browserReviewPage != null) return emptyMap()
        val own = if (pendingExternalUrl == url) pendingExternalHeaders else pendingBatchHeaders[url].orEmpty()
        return com.michelle.raouf.fetch_jet.core.network.SiteCookieJar.headersFor(url, own)
    }

    /** Recomputes the name shown in the Add dialog from the current link / inspection. */
    internal fun refreshSuggestedFileName() {
        val s = _uiState.value
        val url = s.inputUrl.trim()
        if (url.isBlank()) {
            _uiState.update { it.copy(suggestedFileName = "") }; return
        }
        val name = try {
            val selected = s.inspectedMediaQualities.firstOrNull { it.isSelected }
            val title = s.inspectedMediaTitle ?: selected?.videoTitle
            val fromTitle = if (!title.isNullOrBlank()) {
                mediaQualityFileName(title, selected, s.audioConvertFormat)
            } else null
            resolveTargetFileName(s, url, fromTitle)
        } catch (_: Exception) {
            ""
        }
        _uiState.update { it.copy(suggestedFileName = name) }
        if (name.isBlank()) startNameProbe(url)
    }

    internal fun resolveTargetFileName(
        currentState: DashboardUiState,
        url: String,
        customFileName: String?
    ): String {
        if (!customFileName.isNullOrBlank()) return customFileName
        if (!currentState.inspectedTorrentName.isNullOrBlank()) return currentState.inspectedTorrentName
        // The browser already resolved the real name (Content-Disposition etc.) before the
        // extension cancelled its download; it beats anything we can guess from the URL.
        val browserName = pendingExternalFileName
        if (pendingExternalUrl == url && !browserName.isNullOrBlank() &&
            (currentState.detectedEngine == EngineType.HTTP_DIRECT ||
                    com.michelle.raouf.fetch_jet.feature.media_extractor.HlsDownloader.isHlsUrl(url))
        ) {
            return queueRepository.pathResolver.sanitizeFileName(browserName)
        }
        if (probedNameUrl == url && probedName.isNotBlank() && currentState.detectedEngine == EngineType.HTTP_DIRECT) {
            return probedName
        }
        val mediaTitle =
            currentState.inspectedMediaQualities.firstOrNull { !it.videoTitle.isNullOrBlank() }?.videoTitle
        if (!mediaTitle.isNullOrBlank()) {
            val selectedExt = mediaExt(
                currentState.inspectedMediaQualities.firstOrNull { it.isSelected },
                currentState.audioConvertFormat
            )
            return queueRepository.pathResolver.sanitizeFileName("$mediaTitle.$selectedExt")
        }
        val ftpName = com.michelle.raouf.fetch_jet.feature.http_downloader.ftpFileName(url)
        if (ftpName.isNotBlank()) return queueRepository.pathResolver.sanitizeFileName(ftpName)
        val nameFromUrl = com.michelle.raouf.fetch_jet.feature.http_downloader.urlFileName(url)
        if (isStreamPlaylistUrl(url)) return ""
        val isWebScript = nameFromUrl.matches(
            Regex(
                """.*\.(php|asp|aspx|jsp|html|htm|cgi|do|action)$""",
                RegexOption.IGNORE_CASE
            )
        )
        if (nameFromUrl.isNotBlank() && nameFromUrl.contains('.') && !isWebScript) return queueRepository.pathResolver.sanitizeFileName(
            nameFromUrl
        )
        return ""
    }

    /** The name itself when it is free, else "name (n).ext". */
    internal fun freeFileName(destDir: String, fileName: String): String =
        if (AppFileSystem.exists("$destDir/$fileName".toPath())) getUniqueFileName(
            destDir,
            fileName
        ) else fileName

    /**
     * Engine for a link the browser hands over as a *file* (one-click download, batch): a
     * direct media file (.mp4, .mp3, googlevideo stream...) is a plain HTTP download even though
     * the link detector would route it to the media inspector. Only real video *pages* (no file
     * extension) and HLS/DASH playlists still need yt-dlp.
     */
    internal fun engineForDirectFile(url: String): EngineType {
        val detected = detectLinkTypeUseCase(url)
        if (detected != EngineType.MEDIA_STREAM) return detected
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        val ext = path.substringAfterLast('/').substringAfterLast('.', "")
        val isPlaylist = ext == "m3u8" || ext == "mpd"
        val isFile =
            ext.isNotEmpty() && ext.length in 2..5 && ext.all { it.isLetterOrDigit() } && !isPlaylist &&
                    ext !in setOf("html", "htm", "php", "asp", "aspx", "jsp")
        val isGoogleVideo = path.contains("googlevideo.com/videoplayback")
        return if (isFile || isGoogleVideo) EngineType.HTTP_DIRECT else EngineType.MEDIA_STREAM
    }

    internal fun getUniqueFileName(destDir: String, originalFileName: String): String {
        val nameWithoutExt = originalFileName.substringBeforeLast('.')
        val ext =
            if (originalFileName.contains('.')) ".${originalFileName.substringAfterLast('.')}" else ""
        var counter = 1
        var candidate = "$nameWithoutExt ($counter)$ext"
        while (AppFileSystem.exists("$destDir/$candidate".toPath())) {
            counter++
            candidate = "$nameWithoutExt ($counter)$ext"
        }
        return candidate
    }

}
