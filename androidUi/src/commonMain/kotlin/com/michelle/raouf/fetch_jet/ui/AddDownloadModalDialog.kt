package com.michelle.raouf.fetch_jet.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.michelle.raouf.fetch_jet.core.filesystem.PathResolver
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.michelle.raouf.fetch_jet.domain.model.MediaQualityEntry
import com.michelle.raouf.fetch_jet.domain.model.SubtitleTrack
import com.michelle.raouf.fetch_jet.domain.model.TorrentFileEntry
import com.michelle.raouf.fetch_jet.domain.model.isAudioOnly
import com.michelle.raouf.fetch_jet.feature.media_extractor.checkClipRange
import com.tbib.kmp_localization.LocalizationManager

@Composable
fun AddDownloadModalDialog(
    inputUrl: String,
    destinationPath: String,
    folderRuleSite: String = "",
    disableTorrentUpload: Boolean,
    detectedEngine: EngineType,
    isLoading: Boolean,
    errorMessage: String?,
    pathResolver: PathResolver,
    isInspectingTorrent: Boolean,
    inspectedTorrentName: String?,
    inspectedTorrentFiles: List<TorrentFileEntry>,
    inspectError: String?,
    isInspectingMedia: Boolean,
    courseReading: Pair<Int, Int>? = null,
    inspectedMediaQualities: List<MediaQualityEntry>,
    inspectedSubtitles: List<SubtitleTrack> = emptyList(),
    subtitlesListShown: Boolean = false,
    subtitlesListNote: String = "",
    subtitlesListReading: Boolean = false,
    embedSubtitles: Boolean = false,
    onSubtitleToggled: (String, Boolean) -> Unit = { _, _ -> },
    onToggleEmbedSubtitles: (Boolean) -> Unit = {},
    subtitleFormat: String = "srt",
    onSubtitleFormat: (String) -> Unit = {},
    inspectSignInSite: String? = null,
    inspectMediaError: String?,
    inspectMediaSignInSite: String? = null,
    isYtDlpInstalled: Boolean,
    ytDlpStatus: String = "",
    isDownloadingYtDlp: Boolean = false,
    onDownloadYtDlp: () -> Unit = {},
    onUrlChanged: (String) -> Unit,
    onDestinationPathChanged: (String) -> Unit,
    suggestedFileName: String = "",
    fileNameOverride: String = "",
    sortIntoFolders: Boolean = false,
    onFileNameChanged: (String) -> Unit = {},
    checksumInput: String = "",
    onChecksumChanged: (String) -> Unit = {},
    testLink: com.michelle.raouf.fetch_jet.presentation.dashboard.TestLinkUi? = null,
    onTestLink: () -> Unit = {},
    onModelChoice: (String, String) -> Unit,
    onDisableTorrentUploadToggled: (Boolean) -> Unit,
    onInspectTorrent: () -> Unit,
    onInspectMedia: () -> Unit,
    onFileSelectionToggled: (Int, Boolean) -> Unit,
    onFilePriorityChanged: (Int, Int) -> Unit,
    onSelectAllFilesToggled: (Boolean) -> Unit,
    onMediaQualitySelectionToggled: (Int, Boolean) -> Unit,
    onSelectAllMediaQualitiesToggled: (Boolean) -> Unit,
    clipStartTime: String = "",
    clipEndTime: String = "",
    isClipRangeEnabled: Boolean = false,
    mediaDurationSeconds: Long = 0L,
    onClipStartTimeChanged: (String) -> Unit = {},
    onClipEndTimeChanged: (String) -> Unit = {},
    onToggleClipRange: (Boolean) -> Unit = {},
    clipFastMode: Boolean = false,
    onToggleClipFastMode: (Boolean) -> Unit = {},
    audioConvertFormat: String? = null,
    onAudioConvertFormatSelected: (String?) -> Unit = {},
    inspectedPlaylist: com.michelle.raouf.fetch_jet.feature.media_extractor.MediaPlaylist? = null,
    playlistQuality: com.michelle.raouf.fetch_jet.feature.media_extractor.PlaylistQuality =
        com.michelle.raouf.fetch_jet.feature.media_extractor.PlaylistQuality.BEST,
    onPlaylistEntryToggled: (Int, Boolean) -> Unit = { _, _ -> },
    onPlaylistSelectAll: (Boolean) -> Unit = {},
    onPlaylistQualityChanged: (com.michelle.raouf.fetch_jet.feature.media_extractor.PlaylistQuality) -> Unit = {},
    playlistOldestFirst: Boolean = false,
    onPlaylistOldestFirst: (Boolean) -> Unit = {},
    onPlaylistUseSingleVideo: () -> Unit = {},
    onPlaylistFolderChanged: (String) -> Unit = {},
    linkList: List<com.michelle.raouf.fetch_jet.presentation.dashboard.LinkListEntry> = emptyList(),
    onLinkListEntryToggled: (Int, Boolean) -> Unit = { _, _ -> },
    onLinkListSelectAll: (Boolean) -> Unit = {},
    linkListFolder: String = "",
    onLinkListFolderChanged: (String) -> Unit = {},
    onLinkListTorrentFileToggled: (Int, Int, Boolean) -> Unit = { _, _, _ -> },
    onLinkListTorrentFilePriority: (Int, Int, Int) -> Unit = { _, _, _ -> },
    onLinkListTorrentSelectAll: (Int, Boolean) -> Unit = { _, _ -> },
    onLinkListQualitySelected: (Int, Int) -> Unit = { _, _ -> },
    onLinkListRetryInspect: (Int) -> Unit = {},
    canGrabPage: Boolean = false,
    engineChoiceShown: Boolean = false,
    checkingLink: Boolean = false,
    grabDepthShown: Boolean = true,
    siteGrab: com.michelle.raouf.fetch_jet.presentation.dashboard.SiteGrabUi = com.michelle.raouf.fetch_jet.presentation.dashboard.SiteGrabUi(),
    grabGroups: List<com.michelle.raouf.fetch_jet.presentation.dashboard.GrabGroup> = emptyList(),
    onGrabPage: () -> Unit = {},
    onGrabCancel: () -> Unit = {},
    onGrabDepth: (Int) -> Unit = {},
    onGrabGroupToggled: (String, Boolean) -> Unit = { _, _ -> },
    scheduleStartMs: Long = 0L,
    onScheduleChanged: (Long) -> Unit = {},
    selectedConnections: Int = 0,
    defaultConnections: Int = 0,
    onConnectionsChanged: (Int) -> Unit = {},
    onEngineSelected: (EngineType) -> Unit = {},
    onAddDownload: () -> Unit,
    onDismiss: () -> Unit,
    secure: Boolean = false
) {
    val defaultDownloads = remember { pathResolver.getDownloadsDirectory() }
    val defaultDocs = remember { pathResolver.getDocumentsDirectory() }
    val defaultDesktop = remember { pathResolver.getDesktopDirectory() }
    val coroutineScope = rememberCoroutineScope()

    val urlFieldState = remember {
        mutableStateOf(
            TextFieldValue(
                text = inputUrl,
                selection = TextRange(inputUrl.length)
            )
        )
    }
    var urlTextFieldValue by urlFieldState
    LaunchedEffect(inputUrl) {
        if (inputUrl != urlTextFieldValue.text) {
            urlTextFieldValue = TextFieldValue(
                text = inputUrl,
                selection = TextRange(inputUrl.length)
            )
        }
    }

    val pathFieldState = remember {
        mutableStateOf(
            TextFieldValue(
                text = destinationPath,
                selection = TextRange(destinationPath.length)
            )
        )
    }
    var pathTextFieldValue by pathFieldState
    LaunchedEffect(destinationPath) {
        if (destinationPath != pathTextFieldValue.text) {
            pathTextFieldValue = TextFieldValue(
                text = destinationPath,
                selection = TextRange(destinationPath.length)
            )
        }
    }

    val showDirectoryPickerState = remember { mutableStateOf(false) }
    var showDirectoryPicker by showDirectoryPickerState
    val showStartTimePickerState = remember { mutableStateOf(false) }
    var showStartTimePicker by showStartTimePickerState
    val showEndTimePickerState = remember { mutableStateOf(false) }
    var showEndTimePicker by showEndTimePickerState

    val clipRange = remember(isClipRangeEnabled, clipStartTime, clipEndTime, mediaDurationSeconds) {
        checkClipRange(isClipRangeEnabled, clipStartTime, clipEndTime, mediaDurationSeconds)
    }
    val fullVideoDurationHhMm = clipRange.fullText
    val currentStartSec = clipRange.startSec
    val isStartAfterEnd = clipRange.startAfterEnd || clipRange.startInvalid || clipRange.endInvalid
    val isEndExceedingVideo = clipRange.endExceeds
    val isStartExceedingVideo = clipRange.startExceeds
    val blocked = com.michelle.raouf.fetch_jet.feature.media_extractor.blocksWebmClip(inspectedMediaQualities, clipRange.isSubClip && !clipFastMode)
    val isClipRangeValid = clipRange.valid && !blocked
    val clipValidationErrorMessage = if (blocked) LocalizationManager.Strings.webmClipBlocked else clipRange.message

    if (showStartTimePicker) {
        TimeRangePickerDialog(
            title = "⏱️ ${LocalizationManager.Strings.setStartTimeTitle}",
            initialHhMm = clipStartTime.ifBlank { "00:00" },
            maxDurationSeconds = clipRange.maxStartSec.coerceAtLeast(0L),
            minTimeSeconds = 0L,
            onTimeSelected = { selected ->
                onClipStartTimeChanged(selected)
                showStartTimePicker = false
            },
            onDismissRequest = {
                showStartTimePicker = false
            }
        )
    }

    if (showEndTimePicker) {
        TimeRangePickerDialog(
            title = "⏱️ ${LocalizationManager.Strings.setEndTimeTitle}",
            initialHhMm = clipEndTime.ifBlank { fullVideoDurationHhMm },
            maxDurationSeconds = mediaDurationSeconds,
            minTimeSeconds = currentStartSec,
            onTimeSelected = { selected ->
                onClipEndTimeChanged(selected)
                showEndTimePicker = false
            },
            onDismissRequest = {
                showEndTimePicker = false
            }
        )
    }

    if (showDirectoryPicker) {
        DirectoryPickerDialog(
            initialPath = destinationPath,
            pathResolver = pathResolver,
            onDirectorySelected = { selected ->
                onDestinationPathChanged(selected)
                showDirectoryPicker = false
            },
            onDismissRequest = {
                showDirectoryPicker = false
            }
        )
    }

    // Auto-inspect: when URL changes and is valid, automatically trigger inspection
    LaunchedEffect(inputUrl, detectedEngine) {
        if (inputUrl.isNotBlank()) {
            when (detectedEngine) {
                EngineType.BITTORRENT -> {
                    if (inspectedTorrentFiles.isEmpty() && !isInspectingTorrent && inspectError == null) {
                        onInspectTorrent()
                    }
                }
                EngineType.MEDIA_STREAM -> {
                    if (inspectedMediaQualities.isEmpty() && inspectedPlaylist == null && !isInspectingMedia && inspectMediaError == null && (isYtDlpInstalled ||
                            com.michelle.raouf.fetch_jet.feature.media_extractor.isPublicCccEvent(inputUrl))) {
                        onInspectMedia()
                    }
                }
                else -> { /* HTTP_DIRECT: no inspection needed */
                }
            }
        }
    }

    val isUrlValid = inputUrl.isNotBlank()
    val showsLinkList = linkList.isNotEmpty()
    val pageScanShown = canGrabPage || siteGrab.running
    val needsFileName = !pageScanShown && com.michelle.raouf.fetch_jet.presentation.dashboard.addNeedsFileName(
        detectedEngine, inputUrl, suggestedFileName, fileNameOverride, showsLinkList || inspectedPlaylist != null
    )
    val fileNameHasExtension = !showsLinkList && inspectedPlaylist == null && !pageScanShown &&
            com.michelle.raouf.fetch_jet.presentation.dashboard.typedNameHasExtension(detectedEngine, fileNameOverride)
    val listInspecting = showsLinkList && linkList.any { it.isSelected && it.isBeingInspected }
    val isInspectionComplete =
        if (showsLinkList) linkList.any { it.isSelected } && !listInspecting && linkList.none { it.isSelected && it.needsRetry } else when (detectedEngine) {
        EngineType.BITTORRENT -> inspectedTorrentFiles.isNotEmpty() && inspectedTorrentFiles.any { it.isSelected } && inspectError == null
        EngineType.MEDIA_STREAM -> inspectMediaError == null && !needsFileName && !fileNameHasExtension && (
                inspectedPlaylist?.entries?.any { it.isSelected } == true ||
                        (inspectedMediaQualities.isNotEmpty() && inspectedMediaQualities.any { it.isSelected }))
        EngineType.HTTP_DIRECT -> !needsFileName
    }
    val isInspecting = isInspectingTorrent || isInspectingMedia || listInspecting
    val hasActiveError = errorMessage != null || inspectError != null || inspectMediaError != null
    val publicModel = !showsLinkList && com.michelle.raouf.fetch_jet.presentation.dashboard.publicModelId(inputUrl) != null
    val canStartDownload = if (publicModel) !isLoading && testLink?.testing != true else
        isUrlValid && isInspectionComplete && !isLoading && !isInspecting && !hasActiveError && isClipRangeValid

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            securePolicy = if (secure) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit
        )
    ) {
        Card(
            modifier = Modifier
                .widthIn(min = 340.dp, max = 660.dp)
                .fillMaxWidth(0.94f)
                .heightIn(max = 720.dp)
                .padding(vertical = 12.dp)
                .clearFocusOnTapOutside(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            ),
            border = BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
            ),
            elevation = CardDefaults.cardElevation(defaultElevation = 12.dp)
        ) {
            val picker = testLink?.modelPicker
            if (publicModel && picker != null && testLink.url == inputUrl) {
                ModelPlanContent(picker, onModelChoice, onDismiss, isLoading, errorMessage, destinationPath.ifBlank { defaultDownloads }) {
                    showDirectoryPicker = true
                }
                return@Card
            }
            val dialogScroll = rememberScrollState()
            Box(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(dialogScroll)
                    .padding(20.dp)
            ) {
                AddDialogHeader(onDismiss = onDismiss)

                Spacer(modifier = Modifier.height(16.dp))

                UrlInputSection(
                    inputUrl = inputUrl,
                    urlField = urlFieldState,
                    onUrlChanged = onUrlChanged,
                    testLinkShown = publicModel || !showsLinkList &&
                            com.michelle.raouf.fetch_jet.feature.http_downloader.canProbeLink(inputUrl),
                    testLink = testLink,
                    engine = detectedEngine,
                    suggestedFileName = suggestedFileName,
                    onTestLink = onTestLink
                )

                Spacer(modifier = Modifier.height(14.dp))

                if (checkingLink) {
                    androidx.compose.material3.Text(
                        text = LocalizationManager.Strings.addCheckingLink,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                }

                if (engineChoiceShown && !showsLinkList) EngineSelector(
                    detectedEngine = detectedEngine,
                    onEngineSelected = onEngineSelected
                )

                if (canGrabPage || siteGrab.running) {
                    GrabCard(
                        grab = siteGrab,
                        showNote = true,
                        onFind = onGrabPage,
                        onStop = onGrabCancel,
                        onDepth = onGrabDepth,
                        showDepth = grabDepthShown
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                }

                if (showsLinkList) {
                    LinkListSection(
                        links = linkList,
                        onToggled = onLinkListEntryToggled,
                        onSelectAll = onLinkListSelectAll,
                        folder = linkListFolder,
                        onFolderChanged = onLinkListFolderChanged,
                        onTorrentFileToggled = onLinkListTorrentFileToggled,
                        onTorrentFilePriority = onLinkListTorrentFilePriority,
                        onTorrentSelectAll = onLinkListTorrentSelectAll,
                        onQualitySelected = onLinkListQualitySelected,
                        onRetryInspect = onLinkListRetryInspect,
                        grabGroups = grabGroups,
                        grabNote = if (canGrabPage || siteGrab.running) "" else siteGrab.note,
                        onGrabGroupToggled = onGrabGroupToggled,
                        hiddenKinds = siteGrab.hiddenKinds
                    )
                    if (subtitlesListShown) {
                        Spacer(modifier = Modifier.height(10.dp))
                        SubtitlesSelectionCard(
                            subtitles = inspectedSubtitles,
                            embedSubtitles = embedSubtitles,
                            onSubtitleToggled = onSubtitleToggled,
                            onToggleEmbedSubtitles = onToggleEmbedSubtitles,
                            subtitleFormat = subtitleFormat,
                            onSubtitleFormat = onSubtitleFormat,
                            note = subtitlesListNote,
                            reading = subtitlesListReading
                        )
                    }
                    Spacer(modifier = Modifier.height(14.dp))
                } else {
                TorrentInspectionSection(
                    detectedEngine = detectedEngine,
                    inputUrl = inputUrl,
                    isInspectingTorrent = isInspectingTorrent,
                    inspectError = inspectError,
                    inspectSignInSite = inspectSignInSite,
                    inspectedTorrentName = inspectedTorrentName,
                    inspectedTorrentFiles = inspectedTorrentFiles,
                    onInspectTorrent = onInspectTorrent,
                    onFileSelectionToggled = onFileSelectionToggled,
                    onFilePriorityChanged = onFilePriorityChanged,
                    onSelectAllFilesToggled = onSelectAllFilesToggled
                )

                MediaInspectionSection(
                    inputUrl = inputUrl,
                    detectedEngine = detectedEngine,
                    isInspectingMedia = isInspectingMedia,
                    courseReading = courseReading,
                    inspectedMediaQualities = inspectedMediaQualities,
                    inspectMediaError = inspectMediaError,
                    inspectMediaSignInSite = inspectMediaSignInSite,
                    isYtDlpInstalled = isYtDlpInstalled ||
                        com.michelle.raouf.fetch_jet.feature.media_extractor.isPublicCccEvent(inputUrl),
                    ytDlpStatus = ytDlpStatus,
                    isDownloadingYtDlp = isDownloadingYtDlp,
                    onDownloadYtDlp = onDownloadYtDlp,
                    onInspectMedia = onInspectMedia,
                    onMediaQualitySelectionToggled = onMediaQualitySelectionToggled,
                    onSelectAllMediaQualitiesToggled = onSelectAllMediaQualitiesToggled,
                    inspectedSubtitles = inspectedSubtitles,
                    subtitlesListShown = subtitlesListShown,
                    subtitlesListNote = subtitlesListNote,
                    subtitlesListReading = subtitlesListReading,
                    embedSubtitles = embedSubtitles,
                    onSubtitleToggled = onSubtitleToggled,
                    onToggleEmbedSubtitles = onToggleEmbedSubtitles,
                    subtitleFormat = subtitleFormat,
                    onSubtitleFormat = onSubtitleFormat,
                    clipStartTime = clipStartTime,
                    clipEndTime = clipEndTime,
                    isClipRangeEnabled = isClipRangeEnabled,
                    mediaDurationSeconds = mediaDurationSeconds,
                    onClipStartTimeChanged = onClipStartTimeChanged,
                    onClipEndTimeChanged = onClipEndTimeChanged,
                    onToggleClipRange = onToggleClipRange,
                    clipFastMode = clipFastMode,
                    onToggleClipFastMode = onToggleClipFastMode,
                    inspectedPlaylist = inspectedPlaylist,
                    playlistQuality = playlistQuality,
                    onPlaylistEntryToggled = onPlaylistEntryToggled,
                    onPlaylistSelectAll = onPlaylistSelectAll,
                    onPlaylistQualityChanged = onPlaylistQualityChanged,
                    playlistOldestFirst = playlistOldestFirst,
                    onPlaylistOldestFirst = onPlaylistOldestFirst,
                    onPlaylistUseSingleVideo = onPlaylistUseSingleVideo,
                    onPlaylistFolderChanged = onPlaylistFolderChanged,
                    showStartTimePickerState = showStartTimePickerState,
                    showEndTimePickerState = showEndTimePickerState,
                    fullVideoDurationHhMm = fullVideoDurationHhMm,
                    isStartAfterEnd = isStartAfterEnd,
                    isEndExceedingVideo = isEndExceedingVideo,
                    isStartExceedingVideo = isStartExceedingVideo,
                    clipValidationErrorMessage = clipValidationErrorMessage
                )
                if (engineChoiceShown || detectedEngine != EngineType.HTTP_DIRECT) Spacer(modifier = Modifier.height(14.dp))
                }

                // When to start: now, in a while, or at a time of day
                ScheduleStartSection(
                    scheduleStartMs = scheduleStartMs,
                    onScheduleChanged = onScheduleChanged
                )
                Spacer(modifier = Modifier.height(14.dp))

                // Direct files: how many connections split the file (IDM-style pieces).
                if (detectedEngine == EngineType.HTTP_DIRECT && !showsLinkList) {
                    ConnectionsSection(
                        selected = selectedConnections,
                        appDefault = defaultConnections,
                        onChanged = onConnectionsChanged
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                }

                val audioConvertForAll = showsLinkList || inspectedPlaylist != null
                val showsAudioConvert = when {
                    showsLinkList -> linkList.any { e ->
                        e.isSelected && e.mediaQualities.firstOrNull { it.isSelected }?.isAudioOnly == true
                    }
                    inspectedPlaylist != null -> playlistQuality ==
                            com.michelle.raouf.fetch_jet.feature.media_extractor.PlaylistQuality.AUDIO
                    else -> detectedEngine == EngineType.MEDIA_STREAM && !isInspectingMedia &&
                            inspectedMediaQualities.firstOrNull { it.isSelected }?.isAudioOnly == true
                }
                val nativeAudioFormat = when {
                    showsLinkList -> linkList.filter { it.isSelected }
                        .mapNotNull { e -> e.mediaQualities.firstOrNull { it.isSelected && it.isAudioOnly }?.format }
                        .distinct().singleOrNull()
                    inspectedPlaylist != null -> playlistQuality.extension
                    else -> inspectedMediaQualities.firstOrNull { it.isSelected }?.format
                }
                if (showsAudioConvert) AudioConvertSection(
                    selected = audioConvertFormat,
                    nativeFormat = nativeAudioFormat,
                    forAll = audioConvertForAll,
                    onSelected = onAudioConvertFormatSelected
                )

                if (!showsLinkList && inspectedPlaylist == null && !pageScanShown) FileNameSection(
                    suggestedFileName = com.michelle.raouf.fetch_jet.presentation.dashboard.shownSuggestedName(detectedEngine, suggestedFileName),
                    fileNameOverride = fileNameOverride,
                    hasExtension = fileNameHasExtension,
                    isInspectingMedia = isInspectingMedia,
                    isInspectingTorrent = isInspectingTorrent,
                    needsFileName = needsFileName,
                    onFileNameChanged = onFileNameChanged
                )

                // Optional checksum to verify the finished file (direct download only: a media
                // file is re-encoded / merged, so a published checksum would never match it).
                if (!showsLinkList && inspectedPlaylist == null &&
                    detectedEngine == EngineType.HTTP_DIRECT
                ) ChecksumSection(
                    value = checksumInput,
                    onValueChange = onChecksumChanged
                )

                DestinationSection(
                    destinationPath = destinationPath,
                    pathField = pathFieldState,
                    showDirectoryPickerState = showDirectoryPickerState,
                    sortIntoFolders = sortIntoFolders,
                    fileNameOverride = fileNameOverride,
                    suggestedFileName = suggestedFileName,
                    detectedEngine = detectedEngine,
                    pathResolver = pathResolver,
                    defaultDownloads = defaultDownloads,
                    defaultDocs = defaultDocs,
                    defaultDesktop = defaultDesktop,
                    folderRuleSite = folderRuleSite,
                    onDestinationPathChanged = onDestinationPathChanged
                )

                TorrentLeechToggle(
                    detectedEngine = detectedEngine,
                    disableTorrentUpload = disableTorrentUpload,
                    onDisableTorrentUploadToggled = onDisableTorrentUploadToggled
                )

                Spacer(modifier = Modifier.height(20.dp))

                AddDialogActions(
                    publicModel = publicModel,
                    errorMessage = errorMessage,
                    inspectError = inspectError,
                    inspectMediaError = inspectMediaError,
                    hasActiveError = hasActiveError,
                    isInspectionComplete = isInspectionComplete,
                    isInspecting = isInspecting,
                    isUrlValid = isUrlValid,
                    isClipRangeValid = clipRange.valid,
                    isLoading = isLoading,
                    canStartDownload = canStartDownload,
                    detectedEngine = detectedEngine,
                    inspectedPlaylist = inspectedPlaylist,
                    scheduleStartMs = scheduleStartMs,
                    linkCount = if (showsLinkList) linkList.count { it.isSelected } else 0,
                    needsName = needsFileName,
                    nameHasExtension = fileNameHasExtension,
                    onInspectTorrent = onInspectTorrent,
                    onInspectMedia = onInspectMedia,
                    onAddDownload = onAddDownload,
                    onDismiss = onDismiss
                )
            }
                Box(Modifier.matchParentSize()) {
                    AppScrollbar(dialogScroll, Modifier.align(Alignment.CenterEnd))
                }
            }
        }
    }
}

@Composable
private fun ModelPlanContent(
    picker: com.michelle.raouf.fetch_jet.presentation.dashboard.ModelPicker,
    send: (String, String) -> Unit,
    close: () -> Unit,
    busy: Boolean,
    error: String?,
    destination: String,
    chooseFolder: () -> Unit
) {
    val hf = picker.labels(LocalizationManager.Strings.localeCode)
    val rows = picker.visibleChoices
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        AddDialogHeader(onDismiss = close)
        Text("\u2066${picker.repository}\u2069")
        Text("\u2066${picker.revision}\u2069", fontSize = 12.sp)
        androidx.compose.runtime.key(picker.scope, picker.reviewing) {
            LazyColumn(Modifier.weight(1f, fill = false)) {
                itemsIndexed(rows, key = { _, row -> row.key }) { i, row ->
                    if (i == 0 || rows[i - 1].group != row.group) {
                        Text(hf.group(row.group), color = MaterialTheme.colorScheme.primary)
                    }
                    if (picker.reviewing) {
                        row.files.forEach { Text("${it.name} · ${hf.size(it.bytes)}") }
                    } else {
                        TextButton(onClick = { send(picker.scope, row.key) }, enabled = !busy && row.bytes != null) {
                            val mark = if (picker.isSelected(row.key)) "☑" else "☐"
                            Text("$mark  ${row.label} · ${hf.size(row.bytes)}")
                        }
                    }
                }
            }
        }
        Text(hf.summary(picker))
        if (picker.reviewing) {
            TextButton(onClick = chooseFolder, enabled = !busy) { Text(destination, maxLines = 2) }
            TextButton(onClick = { send(picker.scope, ":edit") }, enabled = !busy) { Text(hf.edit) }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(enabled = !busy && picker.plan != null, onClick = {
            if (picker.reviewing) send(picker.downloadScope, ":download")
            else send(picker.scope, ":review")
        }) {
            Text(when {
                busy -> LocalizationManager.Strings.addStarting
                picker.reviewing -> LocalizationManager.Strings.addStartDownload
                else -> hf.review
            })
        }
    }
}
