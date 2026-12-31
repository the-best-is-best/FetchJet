package com.michelle.raouf.fetch_jet.nativeapp.presenter

import com.michelle.raouf.fetch_jet.presentation.dashboard.typedNameHasExtension
import com.michelle.raouf.fetch_jet.presentation.dashboard.shownSuggestedName
import com.michelle.raouf.fetch_jet.presentation.dashboard.addDialogFileName
import com.michelle.raouf.fetch_jet.core.edition.AppFeatures
import com.michelle.raouf.fetch_jet.core.filesystem.TextFilePicker
import com.michelle.raouf.fetch_jet.core.filesystem.TorrentFilePicker
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.michelle.raouf.fetch_jet.core.i18n.start.AppLanguage
import com.michelle.raouf.fetch_jet.core.settings.FileCategory
import com.michelle.raouf.fetch_jet.core.util.currentEpochMs
import com.michelle.raouf.fetch_jet.core.util.formatLocalSchedule
import com.michelle.raouf.fetch_jet.core.util.localTimeOnDayEpochMs
import com.michelle.raouf.fetch_jet.core.util.localUtcOffsetMs
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.michelle.raouf.fetch_jet.getClipboardText
import com.michelle.raouf.fetch_jet.nativeapp.dto.AddDto
import com.michelle.raouf.fetch_jet.nativeapp.dto.AddModeCode
import com.michelle.raouf.fetch_jet.nativeapp.dto.ChoiceDto
import com.michelle.raouf.fetch_jet.nativeapp.dto.EngineChoiceDto
import com.michelle.raouf.fetch_jet.nativeapp.dto.GrabGroupDto
import com.michelle.raouf.fetch_jet.nativeapp.dto.QuickFolderDto
import com.michelle.raouf.fetch_jet.platform.desktop.HostHooks
import com.michelle.raouf.fetch_jet.presentation.dashboard.DashboardUiEvent
import com.michelle.raouf.fetch_jet.presentation.dashboard.DashboardUiState
import com.michelle.raouf.fetch_jet.presentation.dashboard.addNeedsFileName
import com.michelle.raouf.fetch_jet.presentation.dashboard.GrabGroup
import com.michelle.raouf.fetch_jet.presentation.dashboard.canTestLink
import com.michelle.raouf.fetch_jet.presentation.dashboard.linkCountLines
import com.michelle.raouf.fetch_jet.presentation.dashboard.grabDepthName
import com.michelle.raouf.fetch_jet.presentation.dashboard.grabGroupName
import com.tbib.kmp_localization.LocalizationManager
import kotlin.concurrent.Volatile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class AddLocal(
    val showTimeFields: Boolean = false,
    val hour: String = "09",
    val minute: String = "00",
    val pm: Boolean = false,
    val dayOffset: Int = 0,
    val timeError: String? = null,
    val signInOpen: Boolean = false,
    val signInUser: String = "",
    val signInPassword: String = "",
    val signInRev: Int = 0,
)

internal class EchoField {
    @Volatile
    private var recent: List<String> = emptyList()

    @Volatile
    private var shown: String = ""

    @Volatile
    private var revision = 0

    val forced = MutableStateFlow(0)

    fun fromUi(text: String) {
        recent = (recent + text).takeLast(12)
    }

    fun force() {
        recent = emptyList()
        revision++
        forced.update { it + 1 }
    }

    fun rev(value: String): Int {
        if (value != shown) {
            if (value !in recent) revision++
            shown = value
        }
        return revision
    }
}

internal class AddFields {
    val url = EchoField()
    val fileName = EchoField()
    val checksum = EchoField()
    val destination = EchoField()
    val hour = EchoField()
    val minute = EchoField()
    val playlistFolder = EchoField()
    val linkFolder = EchoField()
}

private data class AddSlice(
    val visible: Boolean,
    val inputUrl: String,
    val destinationPath: String,
    val addFolderRuleSite: String,
    val disableTorrentUpload: Boolean,
    val detectedEngine: EngineType,
    val isLoading: Boolean,
    val errorMessage: String?,
    val isInspectingTorrent: Boolean,
    val torrentFilesReady: Boolean,
    val torrentFileSelected: Boolean,
    val inspectError: String?,
    val isInspectingMedia: Boolean,
    val qualitiesReady: Boolean,
    val qualitySelected: Boolean,
    val playlistCount: Int,
    val playlist: com.michelle.raouf.fetch_jet.feature.media_extractor.MediaPlaylist?,
    val hasPlaylist: Boolean,
    val inspectMediaError: String?,
    val signInSite: String,
    val isYtDlpInstalled: Boolean,
    val suggestedFileName: String,
    val fileNameOverride: String,
    val sortIntoFolders: Boolean,
    val checksumInput: String,
    val canTestLink: Boolean,
    val testLink: com.michelle.raouf.fetch_jet.presentation.dashboard.TestLinkUi?,
    val linkSelected: Int,
    val linkDownloaded: Int,
    val linkCount: Int,
    val linkShown: Int,
    val linkBusy: Boolean,
    val linkNeedsRetry: Boolean,
    val linkFolder: String,
    val scheduleStartMs: Long,
    val selectedConnections: Int,
    val defaultConnections: Int,
    val clipValid: Boolean,
    val webmClipBlocked: Boolean,
    val canGrab: Boolean,
    val engineShown: Boolean,
    val checkingLink: Boolean,
    val grabDepthShown: Boolean,
    val grabDepth: Int,
    val grabRunning: Boolean,
    val grabPages: Int,
    val grabNote: String,
    val grabGroups: List<GrabGroup>,
    val grabbed: Boolean,
)

private fun DashboardUiState.addSlice() = AddSlice(
    visible = isAddDialogVisible,
    inputUrl = inputUrl,
    destinationPath = destinationPath,
    addFolderRuleSite = addFolderRuleSite,
    disableTorrentUpload = disableTorrentUpload,
    detectedEngine = detectedEngine,
    isLoading = isLoading,
    errorMessage = errorMessage,
    isInspectingTorrent = isInspectingTorrent,
    torrentFilesReady = inspectedTorrentFiles.isNotEmpty(),
    torrentFileSelected = inspectedTorrentFiles.any { it.isSelected },
    inspectError = inspectError,
    isInspectingMedia = isInspectingMedia,
    qualitiesReady = inspectedMediaQualities.isNotEmpty(),
    qualitySelected = inspectedMediaQualities.any { it.isSelected },
    playlistCount = inspectedPlaylist?.entries?.count { it.isSelected } ?: 0,
    playlist = inspectedPlaylist,
    hasPlaylist = inspectedPlaylist != null,
    inspectMediaError = inspectMediaError,
    signInSite = addSignInSite(),
    isYtDlpInstalled = isYtDlpInstalled,
    suggestedFileName = suggestedFileName,
    fileNameOverride = fileNameOverride,
    sortIntoFolders = sortIntoFolders,
    checksumInput = checksumInput,
    canTestLink = canTestLink(),
    testLink = testLink,
    linkSelected = visibleLinks.count { it.value.isSelected },
    linkDownloaded = visibleLinks.count { it.value.downloadedBefore },
    linkCount = linkList.size,
    linkShown = visibleLinks.size,
    linkBusy = linkList.any { it.isSelected && it.isBeingInspected },
    linkNeedsRetry = linkList.any { it.isSelected && it.needsRetry },
    linkFolder = linkListFolder,
    scheduleStartMs = scheduleStartMs,
    selectedConnections = selectedConnections,
    defaultConnections = defaultConnections,
    webmClipBlocked = webmClipBlocked,
    clipValid = clipCheck(isClipRangeEnabled, clipStartTime, clipEndTime, mediaDurationSeconds).valid,
    canGrab = canGrabPage,
    engineShown = engineChoiceShown,
    checkingLink = checkingLink,
    grabDepthShown = grabDepthShown,
    grabDepth = siteGrab.depth,
    grabRunning = siteGrab.running,
    grabPages = siteGrab.pagesRead,
    grabNote = siteGrab.note,
    grabGroups = grabGroups,
    grabbed = linkList.any { it.sourcePage.isNotEmpty() },
)

private val AddSlice.showsLinkList: Boolean get() = linkCount > 0

private val AddSlice.isInspectionComplete: Boolean
    get() = if (showsLinkList) linkSelected > 0 && !linkBusy && !linkNeedsRetry else when (detectedEngine) {
        EngineType.BITTORRENT -> torrentFilesReady && torrentFileSelected && inspectError == null
        EngineType.MEDIA_STREAM -> inspectMediaError == null && !needsFileName && !fileNameHasExtension && (playlistCount > 0 || (qualitiesReady && qualitySelected))
        EngineType.HTTP_DIRECT -> !needsFileName
    }

private val AddSlice.needsFileName: Boolean
    get() = !(canGrab || grabRunning) && addNeedsFileName(detectedEngine, inputUrl, suggestedFileName, fileNameOverride, showsLinkList || hasPlaylist)

private val AddSlice.fileNameHasExtension: Boolean
    get() = !showsLinkList && !hasPlaylist && !canGrab && !grabRunning && typedNameHasExtension(detectedEngine, fileNameOverride)

private val AddSlice.isInspecting: Boolean get() = isInspectingTorrent || isInspectingMedia || (showsLinkList && linkBusy)

private val AddSlice.hasActiveError: Boolean get() = errorMessage != null || inspectError != null || inspectMediaError != null

private fun AddSlice.typeFolder(): String? =
    if (sortIntoFolders) FileCategory.folderFor(
        addDialogFileName(detectedEngine, suggestedFileName, fileNameOverride),
        isMedia = detectedEngine == EngineType.MEDIA_STREAM,
        isTorrent = detectedEngine == EngineType.BITTORRENT,
    ) else null

private fun AddSlice.folderCategory(): String =
    if (!visible || inputUrl.isBlank() || showsLinkList) "" else FileCategory.categoryFor(
        addDialogFileName(detectedEngine, suggestedFileName, fileNameOverride),
        isMedia = detectedEngine == EngineType.MEDIA_STREAM,
        isTorrent = detectedEngine == EngineType.BITTORRENT,
    )

internal fun Presenter.startAdd() {
    val slices = vm.uiState.map { it.addSlice() }.distinctUntilChanged()
    scope.launch {
        combine(slices, addLocal, AppLanguage.current, addFields.url.forced, addFields.destination.forced) { slice, ui, _, _, _ ->
            buildAdd(slice, ui)
        }.collect { add.publish(it) }
    }
    scope.launch {
        slices.map { Triple(it.visible, it.typeFolder(), it.folderCategory()) }.distinctUntilChanged().collect {
            addFields.destination.force()
        }
    }
    scope.launch {
        slices.map { Triple(it.visible, it.inputUrl, it.detectedEngine) }.distinctUntilChanged().collect { (visible, url, engine) ->
            if (!visible || url.isBlank()) return@collect
            val state = vm.uiState.value
            when (engine) {
                EngineType.BITTORRENT ->
                    if (state.inspectedTorrentFiles.isEmpty() && !state.isInspectingTorrent && state.inspectError == null) {
                        vm.onEvent(DashboardUiEvent.OnInspectTorrentClicked)
                    }

                EngineType.MEDIA_STREAM ->
                    if (state.inspectedMediaQualities.isEmpty() && state.inspectedPlaylist == null &&
                        !state.isInspectingMedia && state.inspectMediaError == null && state.mediaInspectionAvailable
                    ) {
                        vm.onEvent(DashboardUiEvent.OnInspectMediaClicked)
                    }

                EngineType.HTTP_DIRECT -> Unit
            }
        }
    }
    scope.launch {
        slices.map { it.visible }.distinctUntilChanged().collect { visible ->
            if (!visible) {
                addLocal.value = AddLocal()
                if (vm.uiState.value.addHidden) vm.onEvent(DashboardUiEvent.OnAddHiddenToggled(false))
            }
        }
    }
}

private fun Presenter.buildAdd(s: AddSlice, ui: AddLocal): AddDto {
    if (!s.visible) return AddDto(urlRev = addFields.url.rev(s.inputUrl))
    val strings = LocalizationManager.Strings
    val inspecting = s.isInspectingMedia || s.isInspectingTorrent
    val complete = s.isInspectionComplete
    val isUrlValid = s.inputUrl.isNotBlank()
    val model = !s.showsLinkList && com.michelle.raouf.fetch_jet.presentation.dashboard.publicModelId(s.inputUrl) != null
    val picker = s.testLink?.modelPicker?.takeIf { model && s.testLink.url == s.inputUrl }
    val hf = com.michelle.raouf.fetch_jet.presentation.dashboard.modelLabels(strings.localeCode)
    val canStart = if (picker != null) picker.plan != null && !picker.confirmed && !s.isLoading else if (model) s.testLink?.testing != true && !s.isLoading else isUrlValid && complete && !s.isLoading && !s.isInspecting && !s.hasActiveError && s.clipValid && !s.webmClipBlocked
    val engines = buildList {
        add(EngineChoiceDto(EngineType.HTTP_DIRECT.ordinal, "⚡", strings.engineDirect, s.detectedEngine == EngineType.HTTP_DIRECT))
        if (AppFeatures.mediaExtractor) {
            add(EngineChoiceDto(EngineType.MEDIA_STREAM.ordinal, "🎬", strings.engineMedia, s.detectedEngine == EngineType.MEDIA_STREAM))
        }
    }
    val fileNameShown = !s.showsLinkList && !s.hasPlaylist && !s.canGrab && !s.grabRunning && (s.suggestedFileName.isNotBlank() || s.fileNameOverride.isNotBlank() || s.needsFileName)
    val shownName = shownSuggestedName(s.detectedEngine, s.suggestedFileName)
    val fileName = if (inspecting && s.fileNameOverride.isEmpty()) strings.findingName else s.fileNameOverride.ifEmpty { shownName }
    val downloads = pathResolver.getDownloadsDirectory()
    val documents = pathResolver.getDocumentsDirectory()
    val desktop = pathResolver.getDesktopDirectory()
    val primaryLabel = when {
        picker?.confirmed == true -> hf.ready
        picker?.reviewing == true -> strings.addStartDownload
        picker != null -> hf.review
        model -> if (s.testLink?.testing == true) strings.addInspecting else "Hugging Face · " + strings.testLinkButton
        s.isLoading -> strings.addStarting
        s.isInspecting -> strings.addInspecting
        s.hasActiveError -> strings.addInspectionFailed
        !isUrlValid -> strings.addEnterUrl
        s.showsLinkList && s.linkSelected > 0 ->
            if (s.scheduleStartMs > 0L) strings.scheduleLinks(s.linkSelected) else strings.downloadLinks(s.linkSelected)

        s.needsFileName && s.detectedEngine == EngineType.MEDIA_STREAM -> strings.fileNameNeeded
        s.fileNameHasExtension -> strings.fileNameNoExtension
        !complete && s.detectedEngine == EngineType.MEDIA_STREAM -> strings.inspectVideoFirst
        !complete && s.detectedEngine == EngineType.BITTORRENT -> strings.inspectTorrentFirst
        !s.clipValid -> strings.invalidTimeRange
        s.hasPlaylist && s.detectedEngine == EngineType.MEDIA_STREAM ->
            com.michelle.raouf.fetch_jet.feature.media_extractor.playlistStartText(s.playlist, s.playlistCount, s.scheduleStartMs > 0L)

        s.scheduleStartMs > 0L -> strings.addScheduleDownload
        else -> strings.addStartDownload
    }
    return AddDto(
        visible = true,
        url = s.inputUrl,
        urlRev = addFields.url.rev(s.inputUrl),
        canImportTxt = TextFilePicker.isSupported,
        canOpenTorrent = AppFeatures.torrent && TorrentFilePicker.isSupported,
        mode = when {
            s.showsLinkList -> AddModeCode.LINK_LIST.ordinal
            s.hasPlaylist -> AddModeCode.PLAYLIST.ordinal
            else -> AddModeCode.SINGLE.ordinal
        },
        engine = s.detectedEngine.ordinal,
        engines = engines,
        scheduleNow = s.scheduleStartMs == 0L && !ui.showTimeFields,
        scheduleAtTime = ui.showTimeFields,
        scheduleHour = ui.hour,
        scheduleMinute = ui.minute,
        scheduleRev = addFields.hour.rev(ui.hour) + addFields.minute.rev(ui.minute),
        schedulePm = ui.pm,
        scheduleDays = listOf(
            0 to strings.scheduleToday,
            1 to strings.scheduleTomorrow,
            2 to strings.scheduleIn2Days,
            3 to strings.scheduleIn3Days,
            7 to strings.scheduleInAWeek,
        ).map { (day, label) -> ChoiceDto(day, label, ui.dayOffset == day) },
        scheduleError = ui.timeError.orEmpty(),
        scheduleStartsAt = if (s.scheduleStartMs > 0L) strings.scheduleStartsAt(formatLocalSchedule(s.scheduleStartMs)) else "",
        connectionsShown = s.detectedEngine == EngineType.HTTP_DIRECT && !s.showsLinkList,
        connections = buildList {
            add(
                ChoiceDto(
                    0,
                    if (s.defaultConnections > 0) strings.connectionsAutoWithDefault(s.defaultConnections) else strings.connectionsAuto,
                    s.selectedConnections == 0,
                )
            )
            for (n in listOf(1, 4, 8, 16, 32)) add(ChoiceDto(n, n.toString(), s.selectedConnections == n))
        },
        fileNameShown = fileNameShown,
        fileName = fileName,
        fileNameRev = addFields.fileName.rev(fileName),
        fileNameBusy = inspecting,
        fileNameCanReset = s.fileNameOverride.isNotBlank() && s.fileNameOverride != shownName,
        fileNameNeeded = s.needsFileName && !inspecting,
        fileNameHasExtension = s.fileNameHasExtension,
        checksumShown = !s.showsLinkList && !s.hasPlaylist && s.detectedEngine == EngineType.HTTP_DIRECT,
        checksum = s.checksumInput,
        checksumRev = addFields.checksum.rev(s.checksumInput),
        modelScope = picker?.scope.orEmpty(),
        modelRepo = picker?.repository.orEmpty(),
        modelRevision = picker?.revision.orEmpty(),
        modelTitle = when {
            picker == null -> ""
            picker.confirmed -> hf.nothing
            picker.reviewing -> hf.download
            else -> hf.select
        },
        modelSummary = picker?.let { s.errorMessage ?: hf.summary(it) }.orEmpty(),
        modelReview = picker?.reviewing == true,
        modelAction = if (picker?.reviewing == true) ":download" else ":review",
        modelEdit = hf.edit,
        modelRows = picker?.let {
            val rows = it.visibleChoices
            rows.mapIndexed { index, choice ->
                com.michelle.raouf.fetch_jet.nativeapp.dto.ModelRowDto(
                    key = choice.key,
                    group = if (index == 0 || rows[index - 1].group != choice.group) hf.group(choice.group) else "",
                    label = if (it.reviewing) choice.files.joinToString("\n") { f -> f.name } else choice.label,
                    size = hf.size(choice.bytes),
                    selected = it.isSelected(choice.key), available = choice.bytes != null
                )
            }
        }.orEmpty(),
        testLinkShown = s.canTestLink,
        testLinkBusy = s.testLink?.testing == true,
        testLinkOk = s.testLink?.ok == true,
        testLinkText = com.michelle.raouf.fetch_jet.presentation.dashboard.testLinkText(s.testLink, s.detectedEngine, s.suggestedFileName) { formatBytes(it) },
        signInSite = s.signInSite,
        signInOpen = ui.signInOpen && s.signInSite.isNotEmpty(),
        signInCanSave = ui.signInUser.isNotBlank(),
        signInRev = ui.signInRev,
        destination = s.destinationPath,
        destinationRev = addFields.destination.rev(s.destinationPath),
        folderRule = if (s.addFolderRuleSite.isBlank()) "" else LocalizationManager.Strings.addFolderFromRule + " " + s.addFolderRuleSite,
        quickFolders = listOf(
            QuickFolderDto("📥", strings.quickFolderDownloads, downloads),
            QuickFolderDto("📄", strings.quickFolderDocuments, documents),
            QuickFolderDto("💻", strings.quickFolderDesktop, desktop),
        ),
        linkSummary = if (s.showsLinkList) linkCountLines(s.linkSelected, s.linkShown, s.linkDownloaded).count else "",
        linkBefore = if (s.showsLinkList) linkCountLines(s.linkSelected, s.linkShown, s.linkDownloaded).before else "",
        linkPickable = s.showsLinkList && s.linkShown > s.linkDownloaded,
        linkAllSelected = s.showsLinkList && s.linkShown > s.linkDownloaded && s.linkSelected == s.linkShown - s.linkDownloaded,
        linkFolder = s.linkFolder,
        linkFolderRev = addFields.linkFolder.rev(s.linkFolder),
        grabShown = s.canGrab,
        grabDepthHidden = !s.grabDepthShown,
        engineHidden = !s.engineShown,
        checkingLink = s.checkingLink,
        grabRunning = s.canGrab && s.grabRunning,
        grabReading = strings.grabReading.replace("%1", s.grabPages.toString()),
        grabDepths = (1..3).map { ChoiceDto(it, grabDepthName(it), s.grabDepth == it) },
        grabNote = s.grabNote,
        grabGroups = s.grabGroups.map { GrabGroupDto(it.folder, grabGroupName(it.folder) + "  " + it.count, it.selected) },
        linkGrabbed = s.grabbed,
        leechShown = s.detectedEngine == EngineType.BITTORRENT,
        leech = s.disableTorrentUpload,
        error = s.errorMessage ?: s.inspectError ?: s.inspectMediaError ?: "",
        showRetry = s.hasActiveError && !complete,
        primaryLabel = primaryLabel,
        primaryEnabled = canStart,
        loading = s.isLoading,
    )
}

internal fun Presenter.addSetUrl(text: String) {
    addFields.url.fromUi(text)
    vm.onEvent(DashboardUiEvent.OnUrlChanged(text))
    if (vm.uiState.value.inputUrl != text) addFields.url.force()
}

internal fun Presenter.addReplaceUrl(text: String) {
    addFields.url.force()
    vm.onEvent(DashboardUiEvent.OnUrlChanged(text))
}

internal fun Presenter.addPasteUrl() {
    scope.launch {
        val clip = try {
            getClipboardText()?.trim()
        } catch (_: Throwable) {
            null
        }
        if (!clip.isNullOrBlank()) withContext(Dispatchers.Main) { addReplaceUrl(clip) }
    }
}

internal fun Presenter.addImportLinks() {
    TextFilePicker.pick { text -> if (!text.isNullOrBlank()) addReplaceUrl(text) }
}

internal fun Presenter.addOpenTorrent() {
    TorrentFilePicker.pick { path -> if (!path.isNullOrBlank()) addReplaceUrl(path) }
}

internal fun Presenter.addPickDestination() {
    val pick = HostHooks.pickFolder ?: return
    val current = vm.uiState.value.destinationPath
    scope.launch(Dispatchers.IO) {
        val chosen = try {
            pick("Select Download Directory", current)
        } catch (_: Throwable) {
            null
        }
        if (!chosen.isNullOrBlank()) withContext(Dispatchers.Main) {
            addFields.destination.force()
            vm.onEvent(DashboardUiEvent.OnDestinationPathChanged(chosen))
        }
    }
}

internal fun Presenter.addScheduleAtTime() {
    addLocal.update { ui ->
        if (ui.showTimeFields) ui else {
            val minuteOfDay = ((currentEpochMs() + localUtcOffsetMs()).mod(24L * 60 * 60 * 1000) / 60_000L).toInt()
            val h24 = minuteOfDay / 60
            ui.copy(
                showTimeFields = true,
                hour = (if (h24 % 12 == 0) 12 else h24 % 12).toString().padStart(2, '0'),
                minute = (minuteOfDay % 60).toString().padStart(2, '0'),
                pm = h24 >= 12,
                dayOffset = 0,
                timeError = null,
            )
        }
    }
}

internal fun Presenter.addScheduleQuick(minutes: Int) {
    addLocal.update { it.copy(showTimeFields = false) }
    vm.onEvent(DashboardUiEvent.OnScheduleChanged(if (minutes <= 0) 0L else currentEpochMs() + minutes * 60_000L))
}

internal fun Presenter.addApplyScheduleTime() {
    val ui = addLocal.value
    val h12 = ui.hour.toIntOrNull()?.coerceIn(1, 12) ?: 12
    val m = ui.minute.toIntOrNull()?.coerceIn(0, 59) ?: 0
    val h24 = (h12 % 12) + if (ui.pm) 12 else 0
    val at = localTimeOnDayEpochMs(ui.dayOffset, h24, m)
    val passed = at <= currentEpochMs()
    addLocal.update {
        it.copy(
            hour = h12.toString().padStart(2, '0'),
            minute = m.toString().padStart(2, '0'),
            timeError = if (passed) LocalizationManager.Strings.scheduleTimePassed else null,
        )
    }
    if (!passed) vm.onEvent(DashboardUiEvent.OnScheduleChanged(at))
}

/** The site to sign in to when the link's check says it needs a login ("" when it does not). */
private fun DashboardUiState.addSignInSite(): String = when (detectedEngine) {
    EngineType.BITTORRENT -> inspectSignInSite.takeIf { inspectError != null }
    EngineType.MEDIA_STREAM -> inspectMediaSignInSite.takeIf { inspectMediaError != null } ?: testLink?.signInSite
    else -> testLink?.signInSite ?: siteGrab.signInSite
}.orEmpty()

internal fun Presenter.addSaveSignIn() {
    val state = vm.uiState.value
    val ui = addLocal.value
    val site = state.addSignInSite()
    if (site.isBlank() || ui.signInUser.isBlank()) return
    com.michelle.raouf.fetch_jet.core.network.NetworkSettings.saveLogin(
        com.michelle.raouf.fetch_jet.core.network.SiteLogin(site, ui.signInUser, ui.signInPassword)
    )
    addLocal.update { it.copy(signInOpen = false, signInUser = "", signInPassword = "", signInRev = it.signInRev + 1) }
    when {
        state.testLink?.signInSite != null -> vm.onEvent(DashboardUiEvent.OnTestLinkClicked)
        state.siteGrab.signInSite != null -> vm.onEvent(DashboardUiEvent.OnGrabPageClicked)
        else -> addRetryInspect()
    }
}

internal fun Presenter.addRetryInspect() {
    if (vm.uiState.value.detectedEngine == EngineType.BITTORRENT) vm.onEvent(DashboardUiEvent.OnInspectTorrentClicked)
    else vm.onEvent(DashboardUiEvent.OnInspectMediaClicked)
}
