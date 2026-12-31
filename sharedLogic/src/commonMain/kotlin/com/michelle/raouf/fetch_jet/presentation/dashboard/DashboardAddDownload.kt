package com.michelle.raouf.fetch_jet.presentation.dashboard

import com.michelle.raouf.fetch_jet.domain.model.DownloadErrorClassifier
import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.michelle.raouf.fetch_jet.domain.model.isAudioOnly
import com.michelle.raouf.fetch_jet.feature.media_extractor.ClipTime
import com.michelle.raouf.fetch_jet.feature.media_extractor.checkClipRange
import com.michelle.raouf.fetch_jet.feature.media_extractor.forLanguages
import com.michelle.raouf.fetch_jet.feature.media_extractor.isFile
import com.michelle.raouf.fetch_jet.feature.media_extractor.subtitlesFoundFor
import com.tbib.kmp_localization.LocalizationManager
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okio.Path.Companion.toPath

internal fun DashboardViewModel.addDownload(
    forceOverwrite: Boolean = false,
    overrideFileName: String? = null,
    skipDuplicateCheck: Boolean = false
) {
    val currentState = _uiState.value
    val url = currentState.inputUrl
    if (currentState.linkList.isEmpty() && publicModelId(url) != null) return
    if (url.isBlank()) {
        _uiState.update { it.copy(errorMessage = LocalizationManager.Strings.sysEnterValidUrlOrMagnet) }
        return
    }

    currentState.inspectedPlaylist?.let { playlist ->
        addPlaylist(currentState, playlist)
        return
    }

    if (currentState.linkList.isNotEmpty()) {
        addLinkList(currentState)
        return
    }

    if (currentState.detectedEngine == EngineType.MEDIA_STREAM) {
        if (currentState.inspectMediaError != null) {
            _uiState.update { it.copy(errorMessage = LocalizationManager.Strings.sysCannotStartVideoInspectionFailed) }
            return
        }
        if (com.michelle.raouf.fetch_jet.feature.media_extractor.isPublicCccEvent(url) &&
            currentState.inspectedMediaQualities.none { it.isSelected }) {
            _uiState.update { it.copy(errorMessage = LocalizationManager.Strings.inspectVideoQuality) }
            return
        }
    }

    if (currentState.fileNameHasExtension) return

    if (currentState.detectedEngine == EngineType.BITTORRENT) {
        if (currentState.inspectError != null || currentState.inspectedTorrentFiles.isEmpty() || !currentState.inspectedTorrentFiles.any { it.isSelected }) {
            _uiState.update { it.copy(errorMessage = LocalizationManager.Strings.sysCannotStartTorrentInspectionFailed) }
            return
        }
    }

    val isClippingActive =
        currentState.isClipRangeEnabled && currentState.detectedEngine == EngineType.MEDIA_STREAM
    val clipRange = checkClipRange(
        isClippingActive, currentState.clipStartTime, currentState.clipEndTime, currentState.mediaDurationSeconds
    )

    if (isClippingActive) {
        if (clipRange.startInvalid || clipRange.endInvalid) {
            _uiState.update { it.copy(errorMessage = LocalizationManager.Strings.invalidTimeRange) }
            return
        }
        if (clipRange.endExceeds) {
            _uiState.update { it.copy(errorMessage = LocalizationManager.Strings.sysClipEndExceedsDuration) }
            return
        }
        if (clipRange.startAfterEnd || clipRange.startExceeds) {
            _uiState.update { it.copy(errorMessage = LocalizationManager.Strings.sysClipStartAfterEnd) }
            return
        }
    }

    val isActualSubClip = clipRange.isSubClip
    if (currentState.webmClipBlocked) {
        _uiState.update { it.copy(errorMessage = LocalizationManager.Strings.webmClipBlocked) }
        return
    }
    val isClipEndAtEnd = clipRange.endAtEnd
    val clipStartArg = if (isActualSubClip && clipRange.startMs > 0L) ClipTime.formatMs(clipRange.startMs) else null
    val clipEndArg = if (isActualSubClip && !isClipEndAtEnd) ClipTime.formatMs(clipRange.endMs) else null

    val allTasks = queueRepository.visibleTasksFlow.value

    // The name typed in the dialog; the suggestion's format is added when the user left it out.
    // A video must end in one even with no suggestion (a bare playlist link has no title).
    val typedFileName = currentState.fileNameOverride.trim().takeIf { it.isNotBlank() }?.let { typed ->
        val ext = currentState.suggestedFileName.substringAfterLast('.', "")
        if (currentState.detectedEngine == EngineType.MEDIA_STREAM) {
            val quality = currentState.inspectedMediaQualities.firstOrNull { it.isSelected }
            com.michelle.raouf.fetch_jet.feature.media_extractor.withMediaExtension(
                typed, if (quality != null) mediaExt(quality, currentState.audioConvertFormat) else ext
            )
        } else if (!typed.contains('.') && ext.isNotBlank()) "$typed.$ext" else typed
    }

    // 1. Check for duplicate in queue. A name the user typed that differs from the existing
    // task's name means "download it again as a separate file", so it is not a duplicate.
    val selectedQualities = currentState.inspectedMediaQualities.filter { it.isSelected }
    val selectedQuality = selectedQualities.firstOrNull()
    if (!skipDuplicateCheck && !(currentState.detectedEngine == EngineType.MEDIA_STREAM && selectedQualities.size > 1)) {
        val suggestedExt = currentState.suggestedFileName.substringAfterLast('.', "")
        val typedFullName = typedFileName
        val duplicate = allTasks.find { task ->
            isSameDownload(task, url) &&
                (currentState.detectedEngine != EngineType.MEDIA_STREAM || selectedQuality == null ||
                    sameMediaVariant(task, selectedQuality, clipStartArg, clipEndArg)) && when {
                typedFullName != null -> task.fileName.trim().equals(typedFullName, ignoreCase = true)
                currentState.detectedEngine == EngineType.MEDIA_STREAM &&
                        suggestedExt.isNotBlank() && task.fileName.contains('.') ->
                    task.fileName.substringAfterLast('.').equals(suggestedExt, ignoreCase = true)
                else -> true
            }
        }
        if (duplicate != null) {
            _uiState.update { it.copy(duplicateTaskAlert = duplicate) }
            return
        }
    }

    // Several qualities ticked: each one is its own download ("Title (720p).mp4", ...).
    if (currentState.detectedEngine == EngineType.MEDIA_STREAM && selectedQualities.size > 1) {
        addSeveralQualities(
            state = currentState,
            url = url,
            qualities = selectedQualities,
            clipStart = clipStartArg,
            clipEnd = clipEndArg,
            clipByCutting = isActualSubClip && currentState.clipFastMode
        )
        return
    }

    val videoTitle = currentState.inspectedMediaTitle ?: selectedQuality?.videoTitle
    val customFileName = overrideFileName ?: typedFileName ?: if (!videoTitle.isNullOrBlank()) {
        mediaQualityFileName(videoTitle, selectedQuality, currentState.audioConvertFormat)
    } else null

    val destDir =
        currentState.destinationPath.ifBlank { queueRepository.pathResolver.getDownloadsDirectory() }
    val targetName = resolveTargetFileName(currentState, url, customFileName)

    // 2. Check if file already exists on disk
    if (!forceOverwrite && targetName.isNotBlank()) {
        val targetPath = "$destDir/$targetName".toPath()
        if (AppFileSystem.exists(targetPath)) {
            val suggested = getUniqueFileName(destDir, targetName)
            _uiState.update {
                it.copy(
                    fileConflictAlert = FileConflictData(
                        fileName = targetName,
                        destinationPath = destDir,
                        suggestedNewName = suggested
                    )
                )
            }
            return
        }
    }

    val back = browserReviewPage
    if (back != null) {
        if (currentState.isLoading || !currentState.isAddDialogVisible) return
        if (!_uiState.compareAndSet(currentState, currentState.copy(isLoading = true, errorMessage = null))) {
            if (!_uiState.value.isLoading && _uiState.value.isAddDialogVisible)
                _uiState.update { it.copy(errorMessage = LocalizationManager.Strings.retry) }
            return
        }
    }
    scope.launch {
        if (back == null) _uiState.update { it.copy(isLoading = true, errorMessage = null) }
        queueRepository.enqueueTask(
            url = url,
            hidden = currentState.addHidden,
            customDestinationPath = currentState.destinationPath,
            // A synthesized placeholder ("download_123456") must not be forced on the engine:
            // left null, the HTTP engine names the file from Content-Disposition / final URL.
            customFileName = customFileName
                ?: targetName.takeUnless {
                    it.isBlank() || currentState.detectedEngine == EngineType.HTTP_DIRECT && it.startsWith(
                        "download_"
                    ) && !it.contains('.')
                },
            disableUpload = currentState.disableTorrentUpload,
            torrentFiles = currentState.inspectedTorrentFiles,
            mediaQualities = currentState.inspectedMediaQualities,
            torrentName = currentState.inspectedTorrentName,
            webSeedUrls = currentState.inspectedTorrentWebSeeds,
            maxDownloadSpeedBytesPerSec = currentState.selectedDownloadSpeedLimitBytes,
            maxUploadSpeedBytesPerSec = currentState.selectedUploadSpeedLimitBytes,
            forcedEngineType = currentState.detectedEngine,
            clipStart = clipStartArg,
            clipEnd = clipEndArg,
            clipByCutting = isActualSubClip && currentState.clipFastMode,
            requestHeaders = headersForLink(url),
            scheduledAtMs = currentState.scheduleStartMs,
            maxConnections = currentState.selectedConnections,
            expectedChecksum = currentState.checksumInput,
            subtitleTracks = if (currentState.subtitlesOffered) currentState.inspectedSubtitles else emptyList(),
            embedSubtitles = currentState.embedSubtitles,
            subtitleFormat = currentState.subtitleFormat,
            keepExistingFiles = currentState.detectedEngine == EngineType.MEDIA_STREAM && !forceOverwrite
        ).onSuccess { task ->
            if (currentState.addHidden && startedHidden(task)) noteHiddenDone()
            if (!task.hidden && pendingExternalUrl == url) {
                com.michelle.raouf.fetch_jet.core.network.SiteCookieJar.remember(url, pendingExternalHeaders)
            }
            browserReviewPage = null
            pendingExternalUrl = null
            pendingExternalHeaders = emptyMap()
            pendingBatchHeaders = emptyMap()
            pendingExternalFileName = null
            pendingExternalPlaylist = null
            _uiState.update {
                it.copy(
                    inputUrl = "",
                    linkList = emptyList(),
                    siteGrab = SiteGrabUi(depth = it.siteGrab.depth),

                    fileNameOverride = "",
                    checksumInput = "",

                    suggestedFileName = "",
                    isLoading = false,
                    isAddDialogVisible = false,
                    addHidden = false,
                    inspectedTorrentFiles = emptyList(),
                    inspectedTorrentName = null,
                    inspectedMediaQualities = emptyList(),
                    inspectedSubtitles = emptyList(),
                    embedSubtitles = false,
                    inspectedPlaylist = null,
                    inspectedMediaTitle = null,
                    duplicateTaskAlert = null,
                    fileConflictAlert = null,
                    clipStartTime = "",
                    clipEndTime = "",
                    isClipRangeEnabled = false,
                    clipFastMode = false,
                    scheduleStartMs = 0L,
                    selectedConnections = 0,
                    mediaDurationSeconds = 0L
                )
            }
            returnToBrowser(back)
            if (!currentState.addHidden) _uiEffect.emit(
                DashboardUiEffect.ShowToast(
                    LocalizationManager.Strings.sysStartedDownload(startedName(task.fileName, task.url))
                )
            )
            showGroupOf(task)
            revealTask(task.id)
        }.onFailure { error ->
            _uiState.update {
                it.copy(
                    isLoading = false,
                    errorMessage = DownloadErrorClassifier.inspectionMessage(
                        error.message, LocalizationManager.Strings.sysFailedToQueueDownload
                    )
                )
            }
        }
    }
}

/** One download per ticked quality of the same video, each with its own file name. */
internal fun DashboardViewModel.addSeveralQualities(
    state: DashboardUiState,
    url: String,
    qualities: List<com.michelle.raouf.fetch_jet.domain.model.MediaQualityEntry>,
    clipStart: String?,
    clipEnd: String?,
    clipByCutting: Boolean
) {
    val destDir =
        state.destinationPath.ifBlank { queueRepository.pathResolver.getDownloadsDirectory() }
    val title =
        state.fileNameOverride.trim().ifBlank { null }
            ?: state.inspectedMediaTitle ?: qualities.firstNotNullOfOrNull { it.videoTitle } ?: "video"
    val baseName = queueRepository.pathResolver.sanitizeFileName(title)
    _uiState.update { it.copy(isLoading = true, errorMessage = null) }
    scope.launch {
        var added = 0
        var hiddenStarted = false
        var failed = 0
        val usedNames = mutableSetOf<String>()
        for (q in qualities) {
            // "1080p (Full HD - MP4)" -> "1080p"; "Audio Only (M4A)" -> "Audio"
            val tag = queueRepository.pathResolver.sanitizeFileName(
                q.qualityLabel.substringBefore(" (").replace("Audio Only", "Audio").trim()
                    .ifBlank { q.format }
            )
            val ext = mediaExt(q, state.audioConvertFormat)
            var fileName = "$baseName ($tag).$ext"
            if (fileName.lowercase() in usedNames || AppFileSystem.exists("$destDir/$fileName".toPath())) {
                var n = 2
                while ("$baseName ($tag) ($n).$ext".lowercase() in usedNames ||
                    AppFileSystem.exists("$destDir/$baseName ($tag) ($n).$ext".toPath())
                ) n++
                fileName = "$baseName ($tag) ($n).$ext"
            }
            usedNames.add(fileName.lowercase())
            queueRepository.enqueueTask(
                url = url,
                customDestinationPath = destDir,
                customFileName = fileName,
                hidden = state.addHidden,
                // only this quality selected for this download
                mediaQualities = state.inspectedMediaQualities.map { it.copy(isSelected = it.index == q.index && it.formatId == q.formatId) },
                maxDownloadSpeedBytesPerSec = state.selectedDownloadSpeedLimitBytes,
                forcedEngineType = EngineType.MEDIA_STREAM,
                clipStart = clipStart,
                clipEnd = clipEnd,
                clipByCutting = clipByCutting,
                requestHeaders = headersForLink(url),
                scheduledAtMs = state.scheduleStartMs,
                keepExistingFiles = true
            ).onSuccess { added++; if (state.addHidden && startedHidden(it)) hiddenStarted = true }.onFailure { failed++ }
        }
        if (hiddenStarted) noteHiddenDone()
        pendingExternalUrl = null
        pendingExternalHeaders = emptyMap()
        pendingBatchHeaders = emptyMap()
        pendingExternalFileName = null
        pendingExternalPlaylist = null
        _uiState.update {
            it.copy(
                inputUrl = "",
                linkList = emptyList(),
                siteGrab = SiteGrabUi(depth = it.siteGrab.depth),

                fileNameOverride = "",

                suggestedFileName = "",
                isLoading = false,
                isAddDialogVisible = false,
                addHidden = false,
                inspectedMediaQualities = emptyList(),
                inspectedPlaylist = null,
                inspectedMediaTitle = null,
                clipStartTime = "",
                clipEndTime = "",
                isClipRangeEnabled = false,
                clipFastMode = false,
                scheduleStartMs = 0L,
                selectedConnections = 0,
                mediaDurationSeconds = 0L,
                errorMessage = if (failed > 0) LocalizationManager.Strings.sysQualitiesNotAdded(
                    failed
                ) else null
            )
        }
        if (!state.addHidden) _uiEffect.emit(
            DashboardUiEffect.ShowToast(
                LocalizationManager.Strings.sysAddedQualityDownloads(
                    added,
                    title
                )
            )
        )
    }
}

/**
 * Queues every selected video of a playlist as its own download, all with the chosen
 * quality. The download queue (Settings -> downloads at the same time) runs them a few at a
 * time; a schedule applies to all of them.
 */
internal fun DashboardViewModel.addPlaylist(
    state: DashboardUiState,
    playlist: com.michelle.raouf.fetch_jet.feature.media_extractor.MediaPlaylist
) {
    val selected = playlist.entries.filter { it.isSelected }
    if (selected.isEmpty()) {
        _uiState.update { it.copy(errorMessage = LocalizationManager.Strings.sysSelectAtLeastOnePlaylistVideo) }
        return
    }
    val quality = if (playlist.fromBrowser)
        com.michelle.raouf.fetch_jet.feature.media_extractor.PlaylistQuality.BEST else state.playlistQuality
    val chosenDir =
        state.destinationPath.ifBlank { queueRepository.pathResolver.getDownloadsDirectory() }
    // Like a torrent: the videos get a folder of their own, named after the list, under the
    // chosen folder (and under its type folder when "Sort into folders" is on).
    val folder = queueRepository.pathResolver.sanitizeFileName(
        (playlist.folderName ?: playlist.title).trim()
    ).trim().trimEnd('.')
    val typeDir =
        if (com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings.sortIntoFolders.value)
            com.michelle.raouf.fetch_jet.core.settings.FileCategory.folderFor(
                "video.${quality.extension}", isMedia = true, isTorrent = false
            )?.let { sub ->
                val trimmed = chosenDir.trimEnd('/', '\\')
                val known = com.michelle.raouf.fetch_jet.core.settings.FileCategory.allFolders
                if (known.any { trimmed.endsWith("/$it") || trimmed.endsWith("\\$it") }) chosenDir else "$trimmed/$sub"
            } ?: chosenDir
        else chosenDir
    val joining = joiningPlaylist(state)
    val destDir = joining?.folder?.takeIf { it.isNotBlank() }
        ?: if (folder.isBlank()) chosenDir else "${typeDir.trimEnd('/', '\\')}/$folder"
    _uiState.update { it.copy(isLoading = true, errorMessage = null) }
    scope.launch {
        if (folder.isNotBlank() || joining != null) try {
            AppFileSystem.createDirectories(destDir.toPath())
        } catch (_: Exception) {
        }
        var added = 0
        var hiddenStarted = false
        var failed = 0
        val usedNames = mutableSetOf<String>()
        val playlistId = joining?.id ?: ("pl_" + com.michelle.raouf.fetch_jet.feature.queue_manager.nowEpochMs() + "_" + kotlin.random.Random.nextInt(1000, 9999))
        val grouped = joining != null || selected.size > 1
        val chosenLanguages = if (state.subtitlesOffered) state.inspectedSubtitles.filter { it.isSelected }.map { it.langCode } else emptyList()
        val subtitleLanguages = (joining?.subtitleLanguages.orEmpty() + chosenLanguages).distinct()
        val embed = if (chosenLanguages.isEmpty() && joining != null) joining.embedSubtitles else state.embedSubtitles
        val subtitleFormat = if (chosenLanguages.isEmpty() && joining != null) joining.subtitleFormat else state.subtitleFormat
        val playlistExt =
            if (quality == com.michelle.raouf.fetch_jet.feature.media_extractor.PlaylistQuality.AUDIO)
                state.audioConvertFormat ?: quality.extension
            else quality.extension
        if (grouped) {
            com.michelle.raouf.fetch_jet.feature.playlist_group.PlaylistStore.put(
                com.michelle.raouf.fetch_jet.feature.playlist_group.PlaylistRecord(
                    id = playlistId,
                    title = joining?.title ?: playlist.title,
                    url = joining?.url ?: state.inputUrl.trim(),
                    folder = destDir,
                    quality = quality.name,
                    subtitleLanguages = subtitleLanguages,
                    embedSubtitles = embed,
                    subtitleFormat = subtitleFormat,
                    audioFormat = state.audioConvertFormat.orEmpty(),
                    createdAtMs = joining?.createdAtMs ?: com.michelle.raouf.fetch_jet.feature.queue_manager.nowEpochMs(),
                )
            )
        }
        for (entry in selected) {
            val courseFile = playlist.fromBrowser && entry.isFile
            val name = queueRepository.pathResolver.sanitizeFileName(if (courseFile) entry.fileName else entry.title)
            var fileName = if (courseFile || name.endsWith(
                    ".$playlistExt",
                    ignoreCase = true
                )
            ) name else "$name.$playlistExt"
            // Two videos with the same title, or a file already in the folder: "Title (2).mp4".
            if (fileName.lowercase() in usedNames || AppFileSystem.exists("$destDir/$fileName".toPath())) {
                val base = fileName.substringBeforeLast('.')
                val ext = fileName.substringAfterLast('.')
                var n = 2
                while ("$base ($n).$ext".lowercase() in usedNames || AppFileSystem.exists("$destDir/$base ($n).$ext".toPath())) n++
                fileName = "$base ($n).$ext"
            }
            usedNames.add(fileName.lowercase())
            // A course the extension read (Udemy) lists the lectures' own streams: an HLS
            // playlist goes to the own HLS engine (best rendition), a file is a plain download.
            val hls = playlist.fromBrowser && !courseFile &&
                    com.michelle.raouf.fetch_jet.feature.media_extractor.HlsDownloader.isHlsUrl(
                        entry.url
                    )
            val file = courseFile ||
                playlist.fromBrowser && !hls && engineForDirectFile(entry.url) == EngineType.HTTP_DIRECT
            val pseudoQuality = com.michelle.raouf.fetch_jet.domain.model.MediaQualityEntry(
                index = 0,
                qualityLabel = quality.label,
                directUrl = entry.url,
                format = quality.extension,
                size = -1L,
                isSelected = true,
                formatId = if (hls) com.michelle.raouf.fetch_jet.feature.media_extractor.HlsDownloader.FORMAT_ID else quality.formatSelector,
                originalUrl = entry.url,
                videoTitle = entry.title,
                durationSeconds = entry.durationSeconds
            )
            queueRepository.enqueueTask(
                url = entry.url,
                customDestinationPath = destDir,
                customFileName = fileName,
                hidden = state.addHidden,
                mediaQualities = if (file) emptyList() else listOf(pseudoQuality),
                maxDownloadSpeedBytesPerSec = state.selectedDownloadSpeedLimitBytes,
                forcedEngineType = if (file) EngineType.HTTP_DIRECT else EngineType.MEDIA_STREAM,
                scheduledAtMs = state.scheduleStartMs,
                requestHeaders = if (playlist.fromBrowser) headersForLink(entry.url) else emptyMap(),
                sortByType = folder.isBlank() && joining == null,
                playlistId = if (grouped) playlistId else "",
                playlistTitle = playlist.title,
                subtitleTracks = if (subtitleLanguages.isEmpty() || file) emptyList() else playlistTracksFor(entry.url, subtitleLanguages).orEmpty(),
                embedSubtitles = embed,
                subtitleFormat = subtitleFormat,
                subtitleLanguages = if (subtitleLanguages.isEmpty() || file || playlistTracksFor(entry.url, subtitleLanguages) != null) "" else subtitleLanguages.joinToString(",")
            ).onSuccess { added++; if (state.addHidden && startedHidden(it)) hiddenStarted = true }.onFailure { failed++ }
        }
        if (hiddenStarted) noteHiddenDone()
        if (grouped && added == 0 && joining == null) com.michelle.raouf.fetch_jet.feature.playlist_group.PlaylistStore.remove(listOf(playlistId))
        _uiState.update {
            it.copy(
                inputUrl = "",
                linkList = emptyList(),
                siteGrab = SiteGrabUi(depth = it.siteGrab.depth),

                fileNameOverride = "",

                suggestedFileName = "",
                isLoading = false,
                isAddDialogVisible = false,
                addHidden = false,
                inspectedPlaylist = null,
                checkingPlaylistId = null,
                inspectedSubtitles = emptyList(),
                embedSubtitles = false,
                inspectedMediaQualities = emptyList(),
                inspectedMediaTitle = null,
                scheduleStartMs = 0L,
                selectedConnections = 0,
                errorMessage = if (failed > 0) LocalizationManager.Strings.sysVideosNotAdded(failed) else null
            )
        }
        singleVideoUrl = null
        if (!state.addHidden) _uiEffect.emit(
            DashboardUiEffect.ShowToast(
                LocalizationManager.Strings.sysAddedPlaylistVideos(
                    added,
                    playlist.title
                )
            )
        )
    }
}

private val SHARE_ADVERT = Regex("""^https?://(?:www\.)?tiktok\.com/tiktoklite/?(?:[?#].*)?$""", RegexOption.IGNORE_CASE)

private fun List<String>.withoutShareAdverts(): List<String> = filterNot { SHARE_ADVERT.matches(it) }.ifEmpty { this }

internal fun extractLinks(text: String): List<String> =
    Regex("""(?:https?://|ftp(?:e?s)?://|magnet:\?)[^\s<>"'`]+""", RegexOption.IGNORE_CASE)
        .findAll(text)
        .map { it.value.trimEnd('.', ',', ';', ':', ')', ']', '}', '!', '?') }
        .filter { it.length > 10 }
        .distinct()
        .take(500)
        .toList()
        .withoutShareAdverts()

internal fun DashboardViewModel.engineForListedLink(url: String): EngineType {
    if (url.startsWith("magnet:", ignoreCase = true)) {
        return if (com.michelle.raouf.fetch_jet.core.edition.AppFeatures.torrent) EngineType.BITTORRENT
        else EngineType.HTTP_DIRECT
    }
    val engine = engineForDirectFile(url)
    return when {
        engine == EngineType.MEDIA_STREAM && !com.michelle.raouf.fetch_jet.core.edition.AppFeatures.mediaExtractor ->
            EngineType.HTTP_DIRECT

        engine == EngineType.BITTORRENT && !com.michelle.raouf.fetch_jet.core.edition.AppFeatures.torrent ->
            EngineType.HTTP_DIRECT

        else -> engine
    }
}

internal fun DashboardViewModel.addLinkList(state: DashboardUiState) {
    val selected = state.linkList.filter { it.isSelected }
    if (selected.any { it.isBeingInspected || it.needsRetry }) return
    cancelPageGrab()
    if (selected.isEmpty()) {
        _uiState.update { it.copy(errorMessage = LocalizationManager.Strings.sysSelectAtLeastOneLink) }
        return
    }
    val chosenDir =
        state.destinationPath.ifBlank { queueRepository.pathResolver.getDownloadsDirectory() }
    val folder = state.linkListFolder.trim().takeIf { it.isNotBlank() }
        ?.let { queueRepository.pathResolver.sanitizeFileName(it).trim().trimEnd('.') }
        .orEmpty()
    val destDir = if (folder.isBlank()) chosenDir else "${chosenDir.trimEnd('/', '\\')}/$folder"
    _uiState.update { it.copy(isLoading = true, errorMessage = null) }
    scope.launch {
        if (folder.isNotBlank()) try {
            AppFileSystem.createDirectories(destDir.toPath())
        } catch (_: Exception) {
        }
        val existing = queueRepository.visibleTasksFlow.value
        var added = 0
        var hiddenStarted = false
        var skipped = 0
        val pageUrl = state.inputUrl.trim()
        val fromPage = selected.all { it.folder.isNotBlank() }
        val pageGroup = if (fromPage) com.michelle.raouf.fetch_jet.feature.playlist_group.PlaylistStore.forLink(pageUrl)
            ?.takeIf { it.quality == com.michelle.raouf.fetch_jet.feature.site_grabber.PAGE_GROUP } else null
        val pageGrouped = fromPage
        val pageGroupId = pageGroup?.id ?: ("pg_" + com.michelle.raouf.fetch_jet.feature.queue_manager.nowEpochMs() + "_" + kotlin.random.Random.nextInt(1000, 9999))
        val pageGroupTitle = pageGroup?.title ?: com.michelle.raouf.fetch_jet.feature.site_grabber.PageLinks.nameOf(pageUrl, state.siteGrab.title)
        if (pageGrouped) {
            com.michelle.raouf.fetch_jet.feature.playlist_group.PlaylistStore.put(
                com.michelle.raouf.fetch_jet.feature.playlist_group.PlaylistRecord(
                    id = pageGroupId,
                    title = pageGroupTitle,
                    url = pageUrl,
                    folder = destDir,
                    quality = com.michelle.raouf.fetch_jet.feature.site_grabber.PAGE_GROUP,
                    createdAtMs = pageGroup?.createdAtMs ?: com.michelle.raouf.fetch_jet.feature.queue_manager.nowEpochMs()
                )
            )
        }
        val subtitleLanguages = if (state.subtitlesOffered) state.inspectedSubtitles.filter { it.isSelected }.map { it.langCode } else emptyList()
        val usedNames = mutableSetOf<String>()
        var firstAdded = ""
        for (entry in selected) {
            val quality = entry.mediaQualities.firstOrNull { it.isSelected }
            val videoName = if (quality != null && !entry.mediaTitle.isNullOrBlank())
                queueRepository.pathResolver.sanitizeFileName(entry.mediaTitle) + "." + mediaExt(quality, state.audioConvertFormat)
            else null
            val wantedExt = videoName?.substringAfterLast('.')
            if (existing.any {
                    isSameDownload(it, entry.url) &&
                            (wantedExt == null || it.fileName.substringAfterLast('.').equals(wantedExt, ignoreCase = true))
                }) {
                skipped++
                continue
            }
            if (entry.torrentFiles.isNotEmpty() && entry.torrentFiles.none { it.isSelected }) {
                skipped++
                continue
            }
            val listedName = (videoName ?: entry.fileName)?.takeIf { it.isNotBlank() }?.let { wanted ->
                val clean = if (entry.torrentFiles.isNotEmpty() || entry.engine == EngineType.BITTORRENT) wanted
                else queueRepository.pathResolver.sanitizeFileName(wanted)
                com.michelle.raouf.fetch_jet.feature.queue_manager.firstFreeFileName(clean) { it.lowercase() in usedNames }
                    .also { usedNames.add(it.lowercase()) }
            }
            queueRepository.enqueueTask(
                url = entry.url,
                customDestinationPath = destDir,
                customFileName = listedName ?: videoName ?: entry.fileName,
                keepExistingFiles = true,
                hidden = state.addHidden,
                mediaQualities = entry.mediaQualities,
                requestHeaders = if (quality != null) headersForLink(entry.url) else emptyMap(),
                disableUpload = state.disableTorrentUpload,
                torrentFiles = entry.torrentFiles,
                torrentName = entry.torrentName,
                webSeedUrls = entry.webSeeds,
                maxDownloadSpeedBytesPerSec = state.selectedDownloadSpeedLimitBytes,
                maxUploadSpeedBytesPerSec = state.selectedUploadSpeedLimitBytes,
                forcedEngineType = entry.engine,
                scheduledAtMs = state.scheduleStartMs,
                sortByType = folder.isBlank(),
                playlistId = if (pageGrouped) pageGroupId else "",
                playlistTitle = if (pageGrouped) pageGroupTitle else "",
                subtitleTracks = if (subtitleLanguages.isNotEmpty() && quality != null && !quality.isAudioOnly)
                    entry.subtitles.forLanguages(subtitleLanguages) else emptyList(),
                embedSubtitles = state.embedSubtitles,
                subtitleFormat = state.subtitleFormat
            ).onSuccess { added++; if (firstAdded.isEmpty()) firstAdded = it.id; if (state.addHidden && startedHidden(it)) hiddenStarted = true }.onFailure { skipped++ }
        }
        if (hiddenStarted) noteHiddenDone()
        if (pageGrouped && added == 0 && pageGroup == null) com.michelle.raouf.fetch_jet.feature.playlist_group.PlaylistStore.remove(listOf(pageGroupId))
        pendingExternalUrl = null
        pendingExternalHeaders = emptyMap()
        pendingBatchHeaders = emptyMap()
        _uiState.update {
            it.copy(
                inputUrl = "",
                linkList = emptyList(),
                siteGrab = SiteGrabUi(depth = it.siteGrab.depth),
                linkListFolder = "",
                inspectedSubtitles = emptyList(),
                embedSubtitles = false,
                fileNameOverride = "",
                suggestedFileName = "",
                isLoading = false,
                isAddDialogVisible = false,
                addHidden = false,
                scheduleStartMs = 0L,
                selectedConnections = 0
            )
        }
        if (firstAdded.isNotEmpty()) revealTask(firstAdded)
        if (!state.addHidden) _uiEffect.emit(
            DashboardUiEffect.ShowToast(
                LocalizationManager.Strings.sysAddedLinkDownloads(added, skipped)
            )
        )
    }
}

internal fun DashboardViewModel.updateListedTorrentFiles(
    linkIndex: Int,
    change: (List<com.michelle.raouf.fetch_jet.domain.model.TorrentFileEntry>) -> List<com.michelle.raouf.fetch_jet.domain.model.TorrentFileEntry>
) {
    _uiState.update { st ->
        st.copy(linkList = st.linkList.mapIndexed { i, entry ->
            if (i == linkIndex) entry.copy(torrentFiles = change(entry.torrentFiles)) else entry
        })
    }
}

/**
 * Video links in the list: their title and qualities are read one at a time, so each row can show
 * the real name and offer a quality. A video that cannot be read must be retried (or unchecked)
 * before the list can start.
 */
internal fun DashboardViewModel.inspectListedVideos() {
    val urls = _uiState.value.linkList
        .filter { it.engine == EngineType.MEDIA_STREAM && it.mediaQualities.isEmpty() && !it.isInspectingMedia }
        .map { it.url }
    if (urls.isEmpty()) return
    fun update(url: String, change: (LinkListEntry) -> LinkListEntry) = _uiState.update { st ->
        st.copy(linkList = st.linkList.map { if (it.url == url) change(it) else it })
    }
    urls.forEach { url -> update(url) { it.copy(isInspectingMedia = true, mediaInspectFailed = false) } }
    val readingKey = "link-list-" + urls.first().hashCode()
    scope.launch {
        com.michelle.raouf.fetch_jet.core.notification.BackgroundReading.begin(readingKey, LocalizationManager.Strings.sysReadingChannelName, readingText(0, urls.size))
        try {
        for ((done, url) in urls.withIndex()) {
            com.michelle.raouf.fetch_jet.core.notification.BackgroundReading.progress(readingKey, readingText(done, urls.size))
            if (_uiState.value.linkList.none { it.url == url }) continue
            var subtitles = emptyList<com.michelle.raouf.fetch_jet.domain.model.SubtitleTrack>()
            val qualities = try {
                withTimeoutOrNull(120_000L) {
                    queueRepository.inspectMediaQualities(url, headersForLink(url)).also {
                        subtitles = queueRepository.mediaEngine.subtitlesFoundFor(url)
                    }
                } ?: emptyList()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
            update(url) {
                it.copy(
                    isInspectingMedia = false,
                    mediaInspectFailed = qualities.isEmpty(),
                    mediaTitle = qualities.firstOrNull { q -> !q.videoTitle.isNullOrBlank() }?.videoTitle,
                    mediaQualities = qualities,
                    subtitles = subtitles
                )
            }
            refreshLinkListSubtitles()
        }
        } finally {
            com.michelle.raouf.fetch_jet.core.notification.BackgroundReading.end(readingKey)
        }
    }
}

internal fun DashboardViewModel.inspectListedTorrents() {
    val urls = _uiState.value.linkList
        .filter { it.engine == EngineType.BITTORRENT && it.torrentFiles.isEmpty() && !it.isInspecting }
        .map { it.url }
    if (urls.isEmpty()) return
    fun update(url: String, change: (LinkListEntry) -> LinkListEntry) = _uiState.update { st ->
        st.copy(linkList = st.linkList.map { if (it.url == url) change(it) else it })
    }
    urls.forEach { url -> update(url) { it.copy(isInspecting = true, inspectError = null) } }
    scope.launch {
        for (url in urls) {
            if (_uiState.value.linkList.none { it.url == url }) continue
            queueRepository.torrentEngine.fetchAndParseTorrent(url)
                .onSuccess { parsed ->
                    update(url) {
                        it.copy(
                            isInspecting = false,
                            torrentName = parsed.name,
                            torrentFiles = parsed.files,
                            webSeeds = parsed.webSeeds
                        )
                    }
                }
                .onFailure { err ->
                    update(url) {
                        it.copy(
                            isInspecting = false,
                            inspectError = DownloadErrorClassifier.inspectionMessage(
                                err.message, LocalizationManager.Strings.sysCouldNotReadTorrent
                            )
                        )
                    }
                }
        }
    }
}

/** A shared title/extension does not identify a selected media stream or requested clip. */
internal fun sameMediaVariant(
    task: com.michelle.raouf.fetch_jet.domain.model.DownloadTask,
    quality: com.michelle.raouf.fetch_jet.domain.model.MediaQualityEntry,
    clipStart: String?,
    clipEnd: String?
): Boolean {
    if (task.engineType != EngineType.MEDIA_STREAM) return false
    if (task.clipStart.orEmpty() != clipStart.orEmpty() || task.clipEnd.orEmpty() != clipEnd.orEmpty()) return false
    val storedId = task.formatId?.takeIf { it.isNotBlank() }
    val chosenId = quality.formatId?.takeIf { it.isNotBlank() }
    if (storedId != chosenId) return false
    if (storedId != null && storedId != com.michelle.raouf.fetch_jet.feature.media_extractor.HlsDownloader.FORMAT_ID) return true
    // HLS uses a single generic selector across variants. The direct stream URL must match.
    return quality.directUrl.isNotBlank() && quality.directUrl != quality.originalUrl &&
        quality.directUrl != task.originalUrl && sameAddress(task.url, quality.directUrl)
}

internal fun DashboardViewModel.mediaQualityFileName(
    title: String,
    quality: com.michelle.raouf.fetch_jet.domain.model.MediaQualityEntry?,
    audioConvertFormat: String?
): String {
    val ext = mediaExt(quality, audioConvertFormat)
    val clean = queueRepository.pathResolver.sanitizeFileName(title)
    val base = if (clean.endsWith(".$ext", ignoreCase = true)) clean.dropLast(ext.length + 1) else clean
    val tag = quality?.qualityLabel?.substringBefore(" (")?.replace("Audio Only", "Audio")?.trim()
        ?.takeIf { it.isNotBlank() }?.let(queueRepository.pathResolver::sanitizeFileName)
    return if (tag == null || base.endsWith(" ($tag)", ignoreCase = true)) "$base.$ext" else "$base ($tag).$ext"
}

internal fun mediaExt(
    quality: com.michelle.raouf.fetch_jet.domain.model.MediaQualityEntry?,
    audioConvertFormat: String?
): String {
    val native = quality?.format?.ifBlank { null } ?: "mp4"
    return if (audioConvertFormat != null && quality != null &&
        quality.isAudioOnly
    ) audioConvertFormat else native
}

internal fun startedName(fileName: String, url: String): String {
    val name = fileName.ifBlank {
        val clean = com.michelle.raouf.fetch_jet.feature.http_downloader.displayUrl(url).substringBefore('?').substringBefore('#')
        clean.trimEnd('/').substringAfterLast('/').ifBlank { clean.substringAfter("://").substringBefore('/') }
    }
    return if (name.length > 60) name.take(57) + "..." else name
}

private val SCRIPT_PAGES = setOf("php", "asp", "aspx", "jsp", "cgi", "pl", "py", "do", "action")

/**
 * Two links to the same file: equal, or on a CDN that signs each request again (Facebook,
 * Instagram) the same path with only the query changed.
 */
internal fun sameFileLink(a: String, b: String): Boolean {
    if (a.isBlank() || b.isBlank()) return false
    if (sameAddress(a, b)) return true
    fun path(u: String) = normalizedAddress(u).substringBefore('#').substringBefore('?')
    val pa = path(a)
    if (pa != path(b) || !pa.contains("://")) return false
    val host = pa.substringAfter("://").substringBefore('/').lowercase()
    if (SIGNED_CDNS.none { host == it || host.endsWith(".$it") }) return false
    val last = pa.substringAfter("://").substringAfter('/', "").substringAfterLast('/')
    val ext = last.substringAfterLast('.', "").lowercase()
    return ext.isNotEmpty() && ext !in SCRIPT_PAGES && last.length > ext.length + 1
}

private val SIGNED_CDNS = listOf("fbcdn.net", "cdninstagram.com")

internal fun sameAddress(a: String, b: String): Boolean {
    if (a.trim().startsWith("magnet:", ignoreCase = true)) return a.trim().equals(b.trim(), ignoreCase = true)
    return normalizedAddress(a) == normalizedAddress(b)
}

private fun normalizedAddress(url: String): String {
    val clean = url.trim()
    val schemeEnd = clean.indexOf("://")
    if (schemeEnd < 0) return clean
    val start = schemeEnd + 3
    val end = clean.indexOfAny(charArrayOf('/', '?', '#'), start).let { if (it < 0) clean.length else it }
    val authority = clean.substring(start, end)
    val hostStart = authority.lastIndexOf('@') + 1
    return clean.substring(0, start).lowercase() + authority.substring(0, hostStart) +
            authority.substring(hostStart).lowercase() + clean.substring(end)
}
