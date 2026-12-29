package com.michelle.raouf.fetch_jet.presentation.dashboard

import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.michelle.raouf.fetch_jet.feature.site_grabber.LinkKind
import com.michelle.raouf.fetch_jet.feature.media_extractor.selectableByAll
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext

internal fun DashboardViewModel.handleAddDialogEvent(event: DashboardUiEvent) {
    when (event) {
        is DashboardUiEvent.OnEngineSelected -> {
            val before = _uiState.value
            val chosen = if (com.michelle.raouf.fetch_jet.feature.http_downloader.isFtpLink(before.inputUrl)) EngineType.HTTP_DIRECT else event.engine
            val changed = chosen != before.detectedEngine
            if (changed) {
                inspectMediaJob?.cancel()
                inspectTorrentJob?.cancel()
            }
            _uiState.update {
                it.copy(
                    detectedEngine = chosen,
                    isInspectingMedia = if (changed) false else it.isInspectingMedia,
                    isInspectingTorrent = if (changed) false else it.isInspectingTorrent,
                    inspectedMediaQualities = emptyList(),
                    inspectedMediaTitle = null,
                    inspectedPlaylist = null,
                    inspectedTorrentFiles = emptyList(),
                    inspectError = null,
                    inspectMediaError = null
                )
            }
            refreshSuggestedFileName()
        }

        is DashboardUiEvent.OnClipboardLink -> {
            val s = _uiState.value
            // Not while a dialog is up, and never twice for the same text or a link already queued.
            // Already queued, or a dialog is up: say nothing. (The watcher itself only reports a
            // text once, so copying the same link again later asks again.)
            if (s.isAddDialogVisible || s.clipboardOfferUrl != null) return
            if (queueRepository.visibleTasksFlow.value.any { it.url == event.url || it.originalUrl == event.url }) return
            _uiState.update { it.copy(clipboardOfferUrl = event.url) }
        }

        DashboardUiEvent.OnClipboardOfferAccepted -> {
            val url = _uiState.value.clipboardOfferUrl ?: return
            _uiState.update { it.copy(clipboardOfferUrl = null) }
            onEvent(DashboardUiEvent.OnUrlChanged(url))
            onEvent(DashboardUiEvent.OnToggleAddDialog(true))
        }

        DashboardUiEvent.OnClipboardOfferDismissed -> _uiState.update {
            it.copy(
                clipboardOfferUrl = null
            )
        }

        is DashboardUiEvent.OnFileNameChanged -> {
            _uiState.update { it.copy(fileNameOverride = event.name) }
        }

        is DashboardUiEvent.OnChecksumChanged -> {
            _uiState.update { it.copy(checksumInput = event.value) }
        }

        is DashboardUiEvent.OnModelChoice -> if (event.key == ":download") {
            submitModel(event.scope)
        } else _uiState.update { state ->
            if (state.isLoading) return@update state
            val test = state.testLink ?: return@update state
            val picker = test.modelPicker ?: return@update state
            if (!state.isAddDialogVisible || state.linkList.isNotEmpty() || state.inputUrl != test.url ||
                publicModelId(state.inputUrl) != picker.repository) return@update state
            state.copy(errorMessage = null, testLink = test.copy(modelPicker = picker.change(event.scope, event.key)))
        }
        DashboardUiEvent.OnTestLinkClicked -> testLink()

        is DashboardUiEvent.OnUrlChanged -> {
            val links = extractLinks(event.url)
            val inputUrl = links.singleOrNull()
                ?.takeIf {
                    event.url.trim().any { c -> c.isWhitespace() } &&
                            event.url.length - _uiState.value.inputUrl.length > 1
                }
                ?: event.url

            // App Store edition: media and torrent engines are not shipped.
            val engine = if (publicModelId(inputUrl) != null) EngineType.HTTP_DIRECT else when (val detected = detectLinkTypeUseCase(inputUrl)) {
                EngineType.MEDIA_STREAM -> if (com.michelle.raouf.fetch_jet.core.edition.AppFeatures.mediaExtractor) detected else EngineType.HTTP_DIRECT
                EngineType.BITTORRENT -> if (com.michelle.raouf.fetch_jet.core.edition.AppFeatures.torrent) detected else EngineType.HTTP_DIRECT
                else -> detected
            }

            val defaultQualities =

                emptyList<com.michelle.raouf.fetch_jet.domain.model.MediaQualityEntry>()
            val linkList =
                if (links.size >= 2) links.map {
                    LinkListEntry(
                        it,
                        engineForListedLink(it)
                    )
                } else emptyList()

            val urlChanged = _uiState.value.inputUrl != inputUrl
            if (urlChanged) {
                urlSettleMs = if (kotlin.math.abs(inputUrl.length - _uiState.value.inputUrl.length) > URL_PASTE_JUMP) URL_SETTLE_PASTE_MS else URL_SETTLE_TYPED_MS
                urlChangedAtMs = com.michelle.raouf.fetch_jet.core.util.currentEpochMs()
                cancelPageGrab()
                inspectMediaJob?.cancel()
                inspectTorrentJob?.cancel()
            }
            _uiState.update {

                it.copy(

                    inputUrl = inputUrl,
                    testLink = if (it.inputUrl == inputUrl) it.testLink else null,

                    detectedEngine = if (linkList.isNotEmpty()) EngineType.HTTP_DIRECT else engine,
                    linkList = if (it.inputUrl == inputUrl && it.linkList.any { e -> e.folder.isNotBlank() }) it.linkList else linkList,
                    siteGrab = if (it.inputUrl == inputUrl) it.siteGrab else SiteGrabUi(depth = it.siteGrab.depth),

                    errorMessage = null,

                    inspectedTorrentFiles = emptyList(),
                    isInspectingMedia = if (urlChanged) false else it.isInspectingMedia,
                    isInspectingTorrent = if (urlChanged) false else it.isInspectingTorrent,

                    inspectedTorrentName = null,

                    inspectedMediaQualities = defaultQualities,
                    inspectedPlaylist = null,
                    inspectedSubtitles = emptyList(),

                    inspectedMediaTitle = null,
                    inspectMediaError = null,
                    inspectError = null,
                    clipStartTime = "",
                    clipEndTime = "",
                    isClipRangeEnabled = false,
                    clipFastMode = false,
                    audioConvertFormat = null,
                    scheduleStartMs = 0L,
                    selectedConnections = 0,
                    mediaDurationSeconds = 0L,
                    fileNameOverride = "",
                    checksumInput = "",
                    suggestedFileName = ""
                )
            }
            if (_uiState.value.testLink == null) testLinkJob?.cancel()
            refreshSuggestedFileName()
            if (linkList.any { it.engine == EngineType.BITTORRENT }) inspectListedTorrents()
            if (linkList.any { it.engine == EngineType.MEDIA_STREAM }) inspectListedVideos()
            scheduleLinkProbe()
        }

        is DashboardUiEvent.OnDestinationPathChanged -> setDestinationFolder(event.path)

        is DashboardUiEvent.OnDisableTorrentUploadToggled -> {

            _uiState.update { it.copy(disableTorrentUpload = event.disable) }

            persistCurrentSettings()

        }

        is DashboardUiEvent.OnToggleAddDialog -> {
            val active = _uiState.value
            if (!event.show && active.isLoading && active.testLink?.modelPicker != null) return

            val back = browserReviewPage.takeUnless { event.show }
            if (back != null) {
                if (_uiState.value.isLoading) return
                browserReviewPage = null
                pendingExternalUrl = null
                pendingExternalFileName = null
            }
            if (!event.show) cancelPageGrab()
            if (!event.show) cancelLinkProbe()
            if (!event.show) {
                inspectMediaJob?.cancel()
                inspectTorrentJob?.cancel()
                _uiState.update { it.copy(isInspectingMedia = false, isInspectingTorrent = false) }
            }
            if (!event.show) _uiState.update { it.copy(linkListFolder = "", checkingPlaylistId = null, siteGrab = SiteGrabUi(depth = it.siteGrab.depth)) }
            if (!event.show) clearTestLink()
            if (!event.show) {
                pendingExternalPlaylist = null
                pendingExternalHeaders = emptyMap()
                pendingBatchHeaders = emptyMap()
            }
            if (!event.show && pendingExternalUrl != null) {
                val urlToFallback = pendingExternalUrl!!
                pendingExternalUrl = null
                // The extension cancelled the browser's own download when it handed us this
                // link. Offer to give it back to the browser ONLY when the browser could
                // actually download it (a plain file over http/https) - never for magnets,
                // .torrent files or video pages, where opening the browser is pointless.
                val isPlainFile = urlToFallback.startsWith("http", ignoreCase = true) &&
                        detectLinkTypeUseCase(urlToFallback) == EngineType.HTTP_DIRECT
                if (isPlainFile) {
                    _uiState.update { it.copy(browserFallbackUrl = urlToFallback) }
                }
            }

            val installed =

                com.michelle.raouf.fetch_jet.feature.media_extractor.isMediaExtractorToolInstalled()

            val status =

                com.michelle.raouf.fetch_jet.feature.media_extractor.getMediaExtractorToolStatus()

            val url = if (event.show) _uiState.value.inputUrl else ""

            val defaultQualities =

                emptyList<com.michelle.raouf.fetch_jet.domain.model.MediaQualityEntry>()

            _uiState.update { state ->

                state.copy(

                    isAddDialogVisible = event.show,
                    addHidden = if (event.show) state.addHidden else false,

                    errorMessage = null,

                    inputUrl = if (event.show) state.inputUrl else "",
                    detectedEngine = if (event.show) state.detectedEngine else EngineType.HTTP_DIRECT,
                    fileNameOverride = if (event.show) state.fileNameOverride else "",
                    suggestedFileName = if (event.show) state.suggestedFileName else "",
                    checksumInput = if (event.show) state.checksumInput else "",
                    inspectedSubtitles = if (event.show) state.inspectedSubtitles else emptyList(),
                    embedSubtitles = if (event.show) state.embedSubtitles else false,
                    clipStartTime = if (event.show) state.clipStartTime else "",
                    clipEndTime = if (event.show) state.clipEndTime else "",
                    isClipRangeEnabled = if (event.show) state.isClipRangeEnabled else false,
                    clipFastMode = if (event.show) state.clipFastMode else false,
                    linkKind = if (event.show) state.linkKind else LinkKind.UNKNOWN,
                    linkProbeUrl = if (event.show) state.linkProbeUrl else "",
                    testLink = if (event.show) state.testLink else null,

                    inspectedTorrentFiles = emptyList(),

                    inspectedTorrentName = null,

                    inspectedMediaQualities = defaultQualities,
                    inspectedPlaylist = null,
                    linkList = if (event.show) state.linkList else emptyList(),
                    audioConvertFormat = null,
                    scheduleStartMs = 0L,

                    selectedConnections = 0,

                    inspectedMediaTitle = null,

                    inspectMediaError = null,

                    inspectError = null,

                    ytDlpStatus = status,

                    isYtDlpInstalled = installed,

                    selectedDownloadSpeedLimitBytes = if (event.show) 0L else state.selectedDownloadSpeedLimitBytes,

                    selectedUploadSpeedLimitBytes = if (event.show) 0L else state.selectedUploadSpeedLimitBytes

                )

            }
            if (event.show && !installed) pollToolStatusWhileNotReady()
            if (event.show) scheduleLinkProbe()
            returnToBrowser(back)

        }

        DashboardUiEvent.OnAddDownloadClicked -> {
            val current = _uiState.value
            if (!current.isAddDialogVisible || current.isLoading) return
            if (current.linkList.isEmpty() && publicModelId(current.inputUrl) != null) {
                if (current.testLink?.modelPicker == null) testLink()
                return
            }
            if (!destinationAllowed()) return
            rememberAddFolder()
            addDownload()
        }
        DashboardUiEvent.OnInspectTorrentClicked -> inspectTorrent()
        DashboardUiEvent.OnInspectMediaClicked -> inspectMedia()
        is DashboardUiEvent.OnMediaQualitySelectionToggled -> {
            _uiState.update { state ->
                val updated = state.inspectedMediaQualities.map { q ->
                    if (q.index == event.qualityIndex) q.copy(isSelected = event.isSelected) else q
                }
                state.copy(inspectedMediaQualities = updated)
            }
            refreshSuggestedFileName()
        }

        is DashboardUiEvent.OnSubtitleToggled -> {
            _uiState.update { state ->
                state.copy(inspectedSubtitles = state.inspectedSubtitles.map { s ->
                    if (s.langCode == event.langCode) s.copy(isSelected = event.isSelected) else s
                })
            }
        }

        is DashboardUiEvent.OnToggleEmbedSubtitles -> {
            _uiState.update { it.copy(embedSubtitles = event.embed) }
        }

        is DashboardUiEvent.OnSubtitleFormatSelected -> {
            _uiState.update { it.copy(embedSubtitles = false, subtitleFormat = if (event.format == "vtt") "vtt" else "srt") }
        }

        is DashboardUiEvent.OnClipStartTimeChanged -> {
            _uiState.update { it.copy(clipStartTime = event.time) }
        }

        is DashboardUiEvent.OnClipEndTimeChanged -> {
            _uiState.update { it.copy(clipEndTime = event.time) }
        }

        is DashboardUiEvent.OnToggleClipFastMode -> {
            _uiState.update { it.copy(clipFastMode = event.enabled) }
        }

        is DashboardUiEvent.OnAudioConvertFormatSelected -> {
            _uiState.update { it.copy(audioConvertFormat = event.format) }
            refreshSuggestedFileName()
        }

        is DashboardUiEvent.OnLinkListEntryToggled -> _uiState.update { it.withLinkChecked(event.index, event.selected) }

        is DashboardUiEvent.OnLinkListSelectAll -> _uiState.update { it.withAllLinksChecked(event.selected) }

        is DashboardUiEvent.OnLinkListFolderChanged -> _uiState.update { it.copy(linkListFolder = event.name) }

        is DashboardUiEvent.OnLinkListQualitySelected -> _uiState.update { st ->
            st.copy(linkList = st.linkList.mapIndexed { i, entry ->
                if (i != event.linkIndex) entry
                else entry.copy(mediaQualities = entry.mediaQualities.map { it.copy(isSelected = it.index == event.qualityIndex) })
            })
        }

        is DashboardUiEvent.OnLinkListRetryInspect -> inspectListedVideos()

        is DashboardUiEvent.OnLinkListTorrentFileToggled -> updateListedTorrentFiles(event.linkIndex) { files ->
            files.map { if (it.index == event.fileIndex) it.copy(isSelected = event.selected) else it }
        }

        is DashboardUiEvent.OnLinkListTorrentFilePriority -> updateListedTorrentFiles(event.linkIndex) { files ->
            files.map { if (it.index == event.fileIndex) it.copy(priority = event.priority) else it }
        }

        is DashboardUiEvent.OnLinkListTorrentSelectAll -> updateListedTorrentFiles(event.linkIndex) { files ->
            files.map { it.copy(isSelected = event.selected) }
        }

        is DashboardUiEvent.OnPlaylistEntryToggled -> _uiState.update { st ->
            val pl = st.inspectedPlaylist ?: return@update st
            st.copy(inspectedPlaylist = pl.copy(entries = pl.entries.map {
                if (it.index == event.index && !it.locked) it.copy(isSelected = event.selected) else it
            }))
        }

        is DashboardUiEvent.OnPlaylistSelectAll -> _uiState.update { st ->
            val pl = st.inspectedPlaylist ?: return@update st
            st.copy(inspectedPlaylist = pl.copy(entries = pl.entries.map {
                it.copy(isSelected = event.selected && (it.isSelected || it.selectableByAll))
            }))
        }

        is DashboardUiEvent.OnPlaylistFolderChanged -> _uiState.update {
            it.copy(inspectedPlaylist = it.inspectedPlaylist?.copy(folderName = event.name))
        }

        is DashboardUiEvent.OnPlaylistQualityChanged -> {
            _uiState.update { it.copy(playlistQuality = event.quality) }
            refreshPlaylistSizes()
        }

        is DashboardUiEvent.OnPlaylistOldestFirst -> _uiState.update { st ->
            val pl = st.inspectedPlaylist
            if (pl == null || st.playlistOldestFirst == event.on) st.copy(playlistOldestFirst = event.on)
            else st.copy(playlistOldestFirst = event.on, inspectedPlaylist = pl.copy(entries = pl.entries.reversed()))
        }

        DashboardUiEvent.OnPlaylistUseSingleVideo -> {
            singleVideoUrl = _uiState.value.inputUrl
            _uiState.update { it.copy(inspectedPlaylist = null) }
            inspectMedia()
        }

        is DashboardUiEvent.OnScheduleChanged -> _uiState.update { it.copy(scheduleStartMs = event.epochMs) }
        is DashboardUiEvent.OnConnectionsChanged -> _uiState.update {
            it.copy(
                selectedConnections = event.connections
            )
        }

        is DashboardUiEvent.OnToggleClipRange -> {
            val hasMediaData = _uiState.value.inspectedMediaQualities.isNotEmpty()
            val durationSec = _uiState.value.mediaDurationSeconds
            if ((!hasMediaData || durationSec <= 0L) && event.enabled) {
                return
            }
            val fullEndTime =
                if (durationSec > 0) formatSecondsToHhMm(durationSec) else "00:10:00"
            _uiState.update {
                it.copy(
                    isClipRangeEnabled = event.enabled,
                    clipStartTime = if (event.enabled && (it.clipStartTime.isBlank() || it.clipStartTime == "00:00")) "00:00" else it.clipStartTime,
                    clipEndTime = if (event.enabled && (it.clipEndTime.isBlank() || it.clipEndTime == "00:00")) fullEndTime else it.clipEndTime
                )
            }
        }

        is DashboardUiEvent.OnSelectAllMediaQualitiesToggled -> {

            _uiState.update { state ->

                val updated = state.inspectedMediaQualities.map { q ->

                    q.copy(isSelected = event.selectAll)

                }

                state.copy(inspectedMediaQualities = updated)

            }

        }

        is DashboardUiEvent.OnTorrentFileSelectionToggled -> {

            _uiState.update { state ->

                val updatedFiles = state.inspectedTorrentFiles.map { file ->

                    if (file.index == event.fileIndex) file.copy(isSelected = event.isSelected) else file

                }

                state.copy(inspectedTorrentFiles = updatedFiles)

            }

        }

        is DashboardUiEvent.OnTorrentFilePriorityChanged -> {

            _uiState.update { state ->

                val updatedFiles = state.inspectedTorrentFiles.map { file ->

                    if (file.index == event.fileIndex) file.copy(priority = event.priority) else file

                }

                state.copy(inspectedTorrentFiles = updatedFiles)

            }

        }

        is DashboardUiEvent.OnSelectAllTorrentFilesToggled -> {

            _uiState.update { state ->

                val updatedFiles =

                    state.inspectedTorrentFiles.map { it.copy(isSelected = event.selectAll) }

                state.copy(inspectedTorrentFiles = updatedFiles)

            }

        }

        else -> Unit
    }
}

private fun DashboardViewModel.submitModel(expectedScope: String) {
    val state = _uiState.value
    val test = state.testLink ?: return
    val picker = test.modelPicker ?: return
    val plan = picker.plan ?: return
    if (!state.isAddDialogVisible || state.isLoading || !picker.reviewing || picker.confirmed ||
        state.linkList.isNotEmpty() || state.inputUrl != test.url ||
        (picker.scope != expectedScope && picker.downloadScope != expectedScope) ||
        publicModelId(state.inputUrl) != plan.repository ||
        pinnedRevision(state.inputUrl)?.let { it != plan.revision } == true) return
    val labels = picker.labels(com.tbib.kmp_localization.LocalizationManager.Strings.localeCode)
    if (plan.files.any { it.sha256 == null && it.gitBlob == null }) {
        _uiState.update { it.copy(errorMessage = labels.integrity) }
        return
    }
    if (state.addHidden || !destinationAllowed()) {
        _uiState.update { it.copy(errorMessage = labels.folder) }
        return
    }
    fun DashboardUiState.canClaim() = testLink === test && !isLoading && isAddDialogVisible && !addHidden &&
        inputUrl == test.url && linkList.isEmpty() && destinationPath == state.destinationPath
    val claimed = _uiState.getAndUpdate {
        if (it.canClaim()) it.copy(isLoading = true, errorMessage = null) else it
    }
    if (!claimed.canClaim()) return
    scope.launch {
        val task = try {
            withContext(Dispatchers.IO) { queueRepository.enqueueModel(plan, state.destinationPath) }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            _uiState.update {
                it.copy(isLoading = false, errorMessage = if (it.testLink === test) {
                    when (failure) {
                        is com.michelle.raouf.fetch_jet.feature.queue_manager.DuplicateModelFile ->
                            com.tbib.kmp_localization.LocalizationManager.Strings.duplicateDialogTitle
                        is IllegalArgumentException -> labels.folder
                        else -> labels.save
                    }
                } else it.errorMessage)
            }
            return@launch
        }
        val previous = _uiState.getAndUpdate {
            if (it.testLink === test) it.copy(isLoading = false, testLink = null)
            else it.copy(isLoading = false)
        }
        if (previous.testLink === test) {
            pendingExternalUrl = null
            pendingExternalFileName = null
            onEvent(DashboardUiEvent.OnToggleAddDialog(false))
            showGroupOf(task)
            revealTask(task.id)
        }
    }
}
