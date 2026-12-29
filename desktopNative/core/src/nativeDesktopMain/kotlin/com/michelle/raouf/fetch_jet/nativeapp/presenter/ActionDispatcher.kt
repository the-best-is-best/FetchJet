package com.michelle.raouf.fetch_jet.nativeapp.presenter

import com.michelle.raouf.fetch_jet.feature.audio_compress.AudioCompressMode
import com.michelle.raouf.fetch_jet.platform.desktop.DesktopOs
import com.michelle.raouf.fetch_jet.core.power.WhenDone
import com.michelle.raouf.fetch_jet.core.power.WhenDoneAction
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.michelle.raouf.fetch_jet.feature.media_extractor.PlaylistQuality
import com.michelle.raouf.fetch_jet.domain.model.canResume
import com.michelle.raouf.fetch_jet.nativeapp.actions.UiAction
import com.michelle.raouf.fetch_jet.nativeapp.dto.ListKeyCode
import com.michelle.raouf.fetch_jet.nativeapp.dto.RowActionCode
import com.michelle.raouf.fetch_jet.presentation.dashboard.DashboardTab
import com.michelle.raouf.fetch_jet.presentation.dashboard.DashboardUiEvent
import com.michelle.raouf.fetch_jet.presentation.dashboard.isSavedFileMissing
import com.michelle.raouf.fetch_jet.presentation.dashboard.TaskSortOption
import com.michelle.raouf.fetch_jet.presentation.dashboard.playlistIdOfRow
import com.michelle.raouf.fetch_jet.presentation.dashboard.folderOfRow
import com.michelle.raouf.fetch_jet.presentation.dashboard.folderTasks
import com.michelle.raouf.fetch_jet.presentation.dashboard.hiddenTaskIdsOfRows
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal fun Presenter.dispatch(action: UiAction) {
    when (action) {
        is UiAction.SystemTheme -> local.update { it.copy(systemDark = action.dark) }
        is UiAction.SetFilter -> {
            val filter = SideFilter.entries.getOrNull(action.filter) ?: return
            local.update { it.copy(sideFilter = filter, filterRev = it.filterRev + 1) }
            vm.onEvent(DashboardUiEvent.OnClosePlaylist)
            vm.onEvent(DashboardUiEvent.OnCloseFolderGroup)
            vm.onEvent(DashboardUiEvent.OnTabSelected(DashboardTab.ALL))
        }

        is UiAction.OpenPlaylist -> openPlaylist(action.id)
        UiAction.ClosePlaylist -> {
            local.update { it.copy(search = "", searchRev = it.searchRev + 1) }
            if (local.value.hiddenOpen) vm.onEvent(DashboardUiEvent.OnHiddenCloseGroup) else {
                vm.onEvent(DashboardUiEvent.OnClosePlaylist)
                vm.onEvent(DashboardUiEvent.OnCloseFolderGroup)
            }
        }
        UiAction.PlaylistPauseAll -> if (local.value.hiddenOpen) hiddenGroupEvent { p, f -> DashboardUiEvent.OnHiddenGroupPause(p, f) }
        else openFolderKey()?.let { vm.onEvent(DashboardUiEvent.OnFolderGroupPause(it)) }
            ?: openPlaylistId()?.let { vm.onEvent(DashboardUiEvent.OnPlaylistGroupPause(it)) }
        UiAction.PlaylistResumeAll -> if (local.value.hiddenOpen) hiddenGroupEvent { p, f -> DashboardUiEvent.OnHiddenGroupResume(p, f) }
        else openFolderKey()?.let { vm.onEvent(DashboardUiEvent.OnFolderGroupResume(it)) }
            ?: openPlaylistId()?.let { vm.onEvent(DashboardUiEvent.OnPlaylistGroupResume(it)) }
        UiAction.PlaylistRemove -> openFolderKey()?.let { vm.onEvent(DashboardUiEvent.OnFolderGroupRemove(it)) }
            ?: openPlaylistId()?.let { vm.onEvent(DashboardUiEvent.OnPlaylistGroupRemove(it)) }
        UiAction.GroupOpenFolderOnDisk -> {
            val state = vm.uiState.value
            val path = openFolderKey()?.let { key -> folderTasks(state.allTasks, state.playlists, key).firstOrNull()?.destinationPath ?: key }
                ?: openPlaylistId()?.let { id -> state.allTasks.firstOrNull { it.playlistId == id }?.destinationPath ?: state.playlists[id]?.folder }
            if (path != null && !headless) scope.launch(kotlinx.coroutines.Dispatchers.IO) { pathResolver.openDirectoryInExplorer(path) }
        }
        UiAction.PlayOpenGroup -> playOpenGroup()
        is UiAction.PlayerPrepare -> playerPrepare(action.id)
        is UiAction.PlayerRelease -> playerRelease(action.id)
        UiAction.PlayerClosed -> playerClosed()
        UiAction.PlayerLibraryDownload -> playerLibraryDownload()
        UiAction.PlaylistCheck -> openPlaylistId()?.let { vm.onEvent(DashboardUiEvent.OnPlaylistCheck(it)) }
        UiAction.PlaylistReadLanguages -> openPlaylistId()?.let { vm.onEvent(DashboardUiEvent.OnPlaylistReadLanguages(it)) }
        is UiAction.PlaylistAddLanguage -> openPlaylistId()?.let { vm.onEvent(DashboardUiEvent.OnPlaylistAddLanguage(it, action.code)) }
        UiAction.PlaylistLanguagesClose -> vm.onEvent(DashboardUiEvent.OnPlaylistLanguagesDismiss)

        UiAction.OpenSettings -> vm.onEvent(DashboardUiEvent.OnTabSelected(DashboardTab.SETTINGS))
        is UiAction.SetSearch -> local.update { it.copy(search = action.text) }
        UiAction.ToggleTurtle -> {
            val limit = vm.uiState.value.globalDownloadSpeedLimitBytes
            vm.onEvent(DashboardUiEvent.OnGlobalDownloadSpeedLimitChanged(if (limit == TURTLE_BYTES) 0L else TURTLE_BYTES))
        }

        is UiAction.PickSpeedOption -> {
            val state = vm.uiState.value
            val value = when (action.index) {
                0 -> state.speedPresetLowBytes
                1 -> state.speedPresetMediumBytes
                2 -> state.speedPresetFastBytes
                3 -> 0L
                else -> return
            }
            vm.onEvent(DashboardUiEvent.OnGlobalDownloadSpeedLimitChanged(value))
        }

        UiAction.ToggleTheme -> {
            val dark = resolveDark(vm.uiState.value.themeMode, local.value.systemDark)
            vm.onEvent(DashboardUiEvent.OnThemeModeChanged(if (dark) "light" else "dark"))
        }

        is UiAction.SetSort -> {
            val sort = TaskSortOption.entries.getOrNull(action.index) ?: return
            vm.onEvent(DashboardUiEvent.OnSortChanged(sort))
        }

        UiAction.PauseAll -> vm.onEvent(DashboardUiEvent.OnPauseAllClicked)
        UiAction.ResumeAll -> vm.onEvent(DashboardUiEvent.OnResumeAllClicked)
        is UiAction.RowClick -> rowClick(action.id, action.control, action.shift)
        is UiAction.RowCheck -> local.update {
            it.copy(
                anchorId = action.id,
                focusId = null,
                checkedIds = if (action.checked) it.checkedIds + action.id else it.checkedIds - action.id,
            )
        }

        is UiAction.RowQuickAction -> rowQuickAction(action.id)
        is UiAction.RowCompress -> vm.onEvent(DashboardUiEvent.OnAudioCompressClicked(action.id))
        is UiAction.RowExtract -> vm.onEvent(DashboardUiEvent.OnExtractTaskClicked(action.id))
        is UiAction.RowMenu -> openRowMenu(action.id)
        is UiAction.RowMenuPick -> pickRowMenu(action.key)
        UiAction.RowMenuClose -> closeRowMenu()
        is UiAction.CyclePriority -> {
            val task = task(action.id) ?: return
            vm.onEvent(DashboardUiEvent.OnTaskPriorityChanged(task.id, nextPriority(task.priority)))
        }

        is UiAction.CheckAll -> {
            val ids = if (action.checked) shownIds.toSet() else emptySet()
            local.update { it.copy(checkedIds = ids) }
        }

        UiAction.ClearChecks -> local.update { it.copy(checkedIds = emptySet()) }
        UiAction.RemoveChecked -> removeChecked()
        UiAction.ExportChecked -> {
            val ids = expandPlaylistRows(local.value.checkedIds)
            if (ids.isNotEmpty()) vm.onEvent(DashboardUiEvent.OnExportLinksClicked(ids))
        }

        is UiAction.ToggleGroup -> local.update {
            it.copy(
                collapsedGroups = if (action.key in it.collapsedGroups) it.collapsedGroups - action.key
                else it.collapsedGroups + action.key
            )
        }

        is UiAction.ListKey -> listKey(action.key, action.shift, action.rows)
        UiAction.CloseDetails -> {
            if (local.value.hiddenOpen && !hiddenPlayer.value) vm.onEvent(DashboardUiEvent.OnHiddenClosePlayer)
            local.update { it.copy(selectedTaskId = null) }
        }
        UiAction.CancelWhenDone -> WhenDone.cancel()
        is UiAction.SetWhenDone -> WhenDoneAction.entries.getOrNull(action.index)?.let { WhenDone.choose(it) }
        is UiAction.SetUrl -> addSetUrl(action.text)
        is UiAction.ShowAddDialog -> {
            if (action.show && local.value.hiddenOpen && vm.uiState.value.hidden.unlocked) vm.onEvent(DashboardUiEvent.OnHiddenAddDownload)
            else vm.onEvent(DashboardUiEvent.OnToggleAddDialog(action.show))
        }

        UiAction.StartDownload -> vm.onEvent(DashboardUiEvent.OnAddDownloadClicked)

        is UiAction.SetDestination -> {
            addFields.destination.fromUi(action.path)
            vm.onEvent(DashboardUiEvent.OnDestinationPathChanged(action.path))
        }

        is UiAction.SetFileName -> {
            addFields.fileName.fromUi(action.name)
            vm.onEvent(DashboardUiEvent.OnFileNameChanged(action.name))
        }
        is UiAction.Pause -> vm.onEvent(DashboardUiEvent.OnPauseClicked(action.id))
        is UiAction.Resume -> vm.onEvent(DashboardUiEvent.OnResumeClicked(action.id))
        is UiAction.Remove -> vm.onEvent(DashboardUiEvent.OnRemoveClicked(action.id))
        is UiAction.ConfirmRemove -> vm.onEvent(DashboardUiEvent.OnConfirmRemoveClicked(action.deleteFiles))
        UiAction.DismissRemove -> vm.onEvent(DashboardUiEvent.OnDismissRemoveDialog)
        is UiAction.SetLanguage -> vm.onEvent(DashboardUiEvent.OnLanguageChanged(action.choice))
        is UiAction.DetailsAction -> detailsAction(action.code, action.primary)
        UiAction.DetailsRemove -> local.value.selectedTaskId?.let { vm.onEvent(DashboardUiEvent.OnCancelClicked(it)) }
        UiAction.DetailsCompress -> local.value.selectedTaskId?.let { vm.onEvent(DashboardUiEvent.OnAudioCompressClicked(it)) }
        UiAction.DetailsExtract -> local.value.selectedTaskId?.let { vm.onEvent(DashboardUiEvent.OnExtractTaskClicked(it)) }
        UiAction.AudioCompressSetFit -> audioCompressChange { it.copy(mode = AudioCompressMode.FIT) }
        is UiAction.AudioCompressSetMode -> audioCompressChange {
            it.copy(mode = if (action.simple) AudioCompressMode.SIMPLE else AudioCompressMode.ADVANCED)
        }
        is UiAction.AudioCompressSetLevel -> audioCompressChange { it.copy(level = action.level) }
        is UiAction.AudioCompressSetBitrate -> audioCompressChange { it.copy(bitrateKbps = action.value) }
        is UiAction.AudioCompressSetSampleRate -> audioCompressChange { it.copy(sampleRate = action.value) }
        is UiAction.AudioCompressSetChannels -> audioCompressChange { it.copy(channels = action.value) }
        is UiAction.AudioCompressSetFormat -> audioCompressChange { settings ->
            val formats = vm.uiState.value.audioCompress?.formats.orEmpty()
            settings.copy(format = formats.getOrNull(action.index) ?: settings.format)
        }
        UiAction.AudioCompressStart -> vm.onEvent(DashboardUiEvent.OnAudioCompressStartClicked)
        is UiAction.AudioCompressDelete -> vm.onEvent(DashboardUiEvent.OnAudioCompressDeleteCopy(action.path))
        UiAction.AudioCompressDismiss -> vm.onEvent(DashboardUiEvent.OnDismissAudioCompress)
        is UiAction.AudioCompressDeleteOriginal -> vm.onEvent(DashboardUiEvent.OnAudioCompressDeleteOriginalChanged(action.on))
        is UiAction.DetailsTool -> detailsTool(action.code)
        is UiAction.VideoCutChoose -> videoCutChoose(action.timeline)
        is UiAction.VideoCutPickTime -> videoCutPickTime(action.end)
        UiAction.VideoCutStart -> vm.onEvent(DashboardUiEvent.OnVideoCutStartClicked)
        UiAction.VideoCutCancel -> vm.onEvent(DashboardUiEvent.OnVideoCutCancelClicked)
        UiAction.VideoCutDismiss -> vm.onEvent(DashboardUiEvent.OnDismissVideoCut)
        is UiAction.VideoCutDeleteClip -> videoCutDeleteClip(action.path)
        is UiAction.VideoCutTrimTime -> videoCutTrimTime(action.end, action.startMs, action.endMs, action.durationMs)
        is UiAction.VideoCutApply -> videoCutApply(action.startMs, action.endMs)
        is UiAction.VideoCutDeleteOriginal -> vm.onEvent(DashboardUiEvent.OnVideoCutDeleteOriginalChanged(action.on))
        UiAction.MergeChecked -> mergeChecked()
        is UiAction.VideoMergeMove -> vm.onEvent(DashboardUiEvent.OnMergeMoveClicked(action.id, action.up))
        is UiAction.VideoMergeName -> vm.onEvent(DashboardUiEvent.OnMergeNameChanged(action.text))
        UiAction.VideoMergeStart -> vm.onEvent(DashboardUiEvent.OnMergeStartClicked)
        UiAction.VideoMergeCancel -> vm.onEvent(DashboardUiEvent.OnMergeCancelClicked)
        UiAction.VideoMergeDismiss -> vm.onEvent(DashboardUiEvent.OnDismissMerge)
        UiAction.VideoMergeSaveCopy -> vm.onEvent(DashboardUiEvent.OnMergeSaveAsCopyClicked)
        UiAction.VideoMergeOverwrite -> vm.onEvent(DashboardUiEvent.OnMergeOverwriteClicked)
        UiAction.VideoMergeConflictDismiss -> vm.onEvent(DashboardUiEvent.OnMergeConflictDismissed)
        UiAction.DetailsSubtitles -> local.value.selectedTaskId?.let { vm.onEvent(DashboardUiEvent.OnSubtitlesClicked(it)) }
        is UiAction.SubtitlesToggle -> vm.onEvent(DashboardUiEvent.OnSubtitleTrackToggled(action.key, action.selected))
        UiAction.SubtitlesAdd -> vm.onEvent(DashboardUiEvent.OnSubtitlesAddClicked)
        UiAction.SubtitlesDismiss -> vm.onEvent(DashboardUiEvent.OnDismissSubtitles)
        UiAction.DetailsShare -> local.value.selectedTaskId?.let { vm.onEvent(DashboardUiEvent.OnShareTaskClicked(it)) }
        is UiAction.ToggleDetailFile -> local.value.selectedTaskId?.let {
            vm.onEvent(DashboardUiEvent.OnTaskTorrentFileSelectionToggled(it, action.index, action.selected))
        }

        is UiAction.CycleDetailFilePriority -> {
            val task = local.value.selectedTaskId?.let { task(it) } ?: return
            val file = task.torrentFiles.firstOrNull { it.index == action.index } ?: return
            val next = when (file.priority) {
                0 -> 1
                1 -> -1
                else -> 0
            }
            vm.onEvent(DashboardUiEvent.OnTaskTorrentFilePriorityChanged(task.id, action.index, next))
        }

        is UiAction.TorrentAddTracker -> torrentAddTracker(action.url)
        UiAction.TorrentRecheck -> torrentRecheck()
        is UiAction.TorrentSetFirstLast -> torrentSetFirstLast(action.on)
        UiAction.TorrentCopyMagnet -> torrentCopyMagnet()
        is UiAction.CopyText -> scope.launch(Dispatchers.IO) { DesktopOs.setClipboardText(action.text) }
        is UiAction.AlertConfirm -> alertConfirm(action.kind, action.checked)
        is UiAction.AlertDismiss -> alertDismiss(action.kind, action.fromScrim)
        is UiAction.AlertText -> alertText(action.kind, action.text)
        is UiAction.AlertExtra -> alertExtra(action.kind)
        is UiAction.AlertLink -> alertLink(action.kind)
        is UiAction.SetSettingsSection -> settingsOpenSection(action.index)
        UiAction.OpenMore -> settingsLocal.update { it.copy(inSettings = false) }
        is UiAction.SettingToggle -> settingToggle(action.id, action.on)
        is UiAction.SettingPick -> settingPick(action.id, action.index)
        is UiAction.SettingText -> settingText(action.id, action.text)
        is UiAction.SettingClick -> settingClick(action.id)
        UiAction.InspectTorrent -> vm.onEvent(DashboardUiEvent.OnInspectTorrentClicked)
        is UiAction.ToggleTorrentFile -> vm.onEvent(DashboardUiEvent.OnTorrentFileSelectionToggled(action.index, action.selected))
        is UiAction.CycleTorrentFilePriority -> cycleTorrentFilePriority(action.index)
        is UiAction.SelectAllTorrentFiles -> vm.onEvent(DashboardUiEvent.OnSelectAllTorrentFilesToggled(action.selected))
        is UiAction.ToggleLinkTorrentFile ->
            vm.onEvent(DashboardUiEvent.OnLinkListTorrentFileToggled(action.link, action.index, action.selected))

        is UiAction.CycleLinkTorrentFilePriority -> cycleLinkTorrentFilePriority(action.link, action.index)
        is UiAction.SelectAllLinkTorrentFiles -> vm.onEvent(DashboardUiEvent.OnLinkListTorrentSelectAll(action.link, action.selected))
        is UiAction.DeviceSelect -> deviceSelect(action.id)
        is UiAction.DeviceSetMode -> deviceSetMode(action.transfer)
        is UiAction.DeviceSetDeleteAfter -> deviceSetDeleteAfter(action.on)
        is UiAction.DeviceSearch -> deviceSearch(action.text)
        UiAction.DeviceToggleManual -> deviceToggleManual()
        is UiAction.DeviceManualIp -> deviceManualIp(action.text)
        UiAction.DeviceManualConnect -> deviceManualConnect()
        UiAction.DeviceSend -> deviceSend()
        UiAction.DeviceDismiss -> deviceDismiss()
        UiAction.PairingConfirm -> vm.onEvent(DashboardUiEvent.OnConfirmPairingClicked)
        UiAction.PairingCancel -> pairingCancel()
        UiAction.PairingBlock -> vm.onEvent(DashboardUiEvent.OnBlockPairingClicked)
        UiAction.UpdateConfirm -> updateConfirm()
        UiAction.UpdateSkip -> updateSkip()
        is UiAction.UpdateLater -> updateLater(action.fromScrim)
        UiAction.PasteUrl -> addPasteUrl()
        UiAction.ImportLinksFile -> addImportLinks()
        UiAction.OpenTorrentFile -> addOpenTorrent()
        is UiAction.SetEngine -> EngineType.entries.getOrNull(action.engine)?.let { vm.onEvent(DashboardUiEvent.OnEngineSelected(it)) }
        is UiAction.ScheduleQuick -> addScheduleQuick(action.minutes)
        UiAction.ScheduleAtTime -> addScheduleAtTime()
        is UiAction.SetScheduleDay -> addLocal.update { it.copy(dayOffset = action.offset) }
        is UiAction.SetScheduleHour -> {
            val digits = action.text.filter { c -> c.isDigit() }.take(2)
            if (digits == action.text) addFields.hour.fromUi(action.text) else addFields.hour.force()
            addLocal.update { it.copy(hour = digits) }
        }

        is UiAction.SetScheduleMinute -> {
            val digits = action.text.filter { c -> c.isDigit() }.take(2)
            if (digits == action.text) addFields.minute.fromUi(action.text) else addFields.minute.force()
            addLocal.update { it.copy(minute = digits) }
        }

        is UiAction.SetSchedulePm -> addLocal.update { it.copy(pm = action.pm) }
        UiAction.ApplyScheduleTime -> addApplyScheduleTime()
        is UiAction.SetConnections -> vm.onEvent(DashboardUiEvent.OnConnectionsChanged(action.count))
        UiAction.ResetFileName -> {
            addFields.fileName.force()
            vm.onEvent(DashboardUiEvent.OnFileNameChanged(""))
        }

        is UiAction.SetChecksum -> {
            addFields.checksum.fromUi(action.value)
            vm.onEvent(DashboardUiEvent.OnChecksumChanged(action.value))
        }

        UiAction.PickDestination -> addPickDestination()
        is UiAction.SetQuickFolder -> {
            addFields.destination.force()
            vm.onEvent(DashboardUiEvent.OnDestinationPathChanged(action.path))
        }

        is UiAction.SetLeech -> vm.onEvent(DashboardUiEvent.OnDisableTorrentUploadToggled(action.on))
        UiAction.RetryInspect -> addRetryInspect()
        UiAction.ToggleSignIn -> addLocal.update { it.copy(signInOpen = !it.signInOpen, signInUser = "", signInPassword = "") }
        is UiAction.SetSignInUser -> addLocal.update { it.copy(signInUser = action.value) }
        is UiAction.SetSignInPassword -> addLocal.update { it.copy(signInPassword = action.value) }
        UiAction.SaveSignIn -> addSaveSignIn()
        is UiAction.ModelChoice -> vm.onEvent(DashboardUiEvent.OnModelChoice(action.scope, action.key))
        UiAction.TestLink -> vm.onEvent(DashboardUiEvent.OnTestLinkClicked)
        UiAction.InspectMedia -> vm.onEvent(DashboardUiEvent.OnInspectMediaClicked)
        UiAction.DownloadTools -> vm.onEvent(DashboardUiEvent.OnDownloadYtDlpClicked)
        is UiAction.ToggleQuality -> vm.onEvent(DashboardUiEvent.OnMediaQualitySelectionToggled(action.index, action.selected))
        is UiAction.SelectAllQualities -> vm.onEvent(DashboardUiEvent.OnSelectAllMediaQualitiesToggled(action.selected))
        is UiAction.ToggleSubtitle -> vm.onEvent(DashboardUiEvent.OnSubtitleToggled(action.code, action.selected))
        is UiAction.SetEmbedSubtitles -> vm.onEvent(DashboardUiEvent.OnToggleEmbedSubtitles(action.embed))
        is UiAction.SetSubtitleFormat -> vm.onEvent(DashboardUiEvent.OnSubtitleFormatSelected(action.format))
        is UiAction.SetClipEnabled -> vm.onEvent(DashboardUiEvent.OnToggleClipRange(action.on))
        is UiAction.SetClipRange -> {
            vm.onEvent(DashboardUiEvent.OnClipStartTimeChanged(action.start))
            vm.onEvent(DashboardUiEvent.OnClipEndTimeChanged(action.end))
        }

        is UiAction.SetClipFastMode -> vm.onEvent(DashboardUiEvent.OnToggleClipFastMode(action.on))
        is UiAction.OpenClipPicker -> clipPickerOpen(action.end)
        is UiAction.ClipPickerType -> clipPickerType(action.field, action.text)
        is UiAction.ClipPickerStep -> clipPickerStep(action.field, action.up)
        is UiAction.ClipPickerQuick -> clipPickerQuick(action.code)
        UiAction.ClipPickerApply -> clipPickerApply()
        UiAction.ClipPickerClose -> clipPicker.value = ClipPicker()
        is UiAction.SetAudioFormat -> vm.onEvent(DashboardUiEvent.OnAudioConvertFormatSelected(action.format.ifEmpty { null }))
        is UiAction.TogglePlaylistEntry -> vm.onEvent(DashboardUiEvent.OnPlaylistEntryToggled(action.index, action.selected))
        is UiAction.SelectAllPlaylist -> vm.onEvent(DashboardUiEvent.OnPlaylistSelectAll(action.selected))
        is UiAction.ToggleLink -> vm.onEvent(DashboardUiEvent.OnLinkListEntryToggled(action.index, action.selected))
        is UiAction.SelectAllLinks -> vm.onEvent(DashboardUiEvent.OnLinkListSelectAll(action.selected))
        UiAction.GrabPage -> vm.onEvent(DashboardUiEvent.OnGrabPageClicked)
        UiAction.GrabCancel -> vm.onEvent(DashboardUiEvent.OnGrabCancelClicked)
        is UiAction.SetGrabDepth -> vm.onEvent(DashboardUiEvent.OnGrabDepthChanged(action.depth))
        is UiAction.ToggleGrabGroup -> vm.onEvent(DashboardUiEvent.OnGrabGroupToggled(action.folder, action.selected))
        is UiAction.SetLinkFolder -> {
            addFields.linkFolder.fromUi(action.name)
            vm.onEvent(DashboardUiEvent.OnLinkListFolderChanged(action.name))
        }

        is UiAction.SetLinkQuality -> vm.onEvent(DashboardUiEvent.OnLinkListQualitySelected(action.index, action.quality))
        is UiAction.RetryLinkInspect -> vm.onEvent(DashboardUiEvent.OnLinkListRetryInspect(action.index))
        is UiAction.SetPlaylistFolder -> {
            addFields.playlistFolder.fromUi(action.name)
            vm.onEvent(DashboardUiEvent.OnPlaylistFolderChanged(action.name))
        }

        is UiAction.SetPlaylistQuality -> PlaylistQuality.entries.getOrNull(action.quality)?.let {
            vm.onEvent(DashboardUiEvent.OnPlaylistQualityChanged(it))
        }

        is UiAction.SetPlaylistOldestFirst -> vm.onEvent(DashboardUiEvent.OnPlaylistOldestFirst(action.on))
        UiAction.UseSingleVideo -> vm.onEvent(DashboardUiEvent.OnPlaylistUseSingleVideo)
        is UiAction.ChoiceCheck -> choiceCheck(action.kind, action.checked)
        is UiAction.ChoicePrimary -> choicePrimary(action.kind)
        is UiAction.ChoiceSecondary -> choiceSecondary(action.kind)
        is UiAction.ChoiceDismiss -> choiceDismiss(action.kind)
        UiAction.HideChecked -> hideChecked()
        UiAction.UnhideChecked -> unhideChecked()
        UiAction.UnhideAll -> unhideAll()
        UiAction.UnhideGroup -> unhideGroup()
        UiAction.HiddenChangePin -> hiddenStartChange()
        UiAction.HiddenRemovePin -> hiddenStartRemove()
        UiAction.HiddenLock -> hiddenLockAll()
        UiAction.HiddenRecoveryCode -> hiddenShowRecovery()
        UiAction.HiddenRestore -> hiddenStartRestore()
    }
}

internal fun Presenter.task(id: String): DownloadTask? = vm.uiState.value.findTask(id)

private fun Presenter.openPlaylistId(): String? = vm.uiState.value.openPlaylistId

private fun Presenter.openFolderKey(): String? = vm.uiState.value.openFolder

private fun Presenter.openFolderGroup(folder: String) {
    local.update {
        it.copy(selectedTaskId = null, checkedIds = emptySet(), focusId = null, anchorId = null,
            search = "", searchRev = it.searchRev + 1)
    }
    if (local.value.hiddenOpen) return vm.onEvent(DashboardUiEvent.OnHiddenOpenFolder(folder))
    vm.onEvent(DashboardUiEvent.OnOpenFolderGroup(folder))
}

private fun Presenter.openPlaylist(id: String) {
    local.update {
        it.copy(selectedTaskId = null, checkedIds = emptySet(), focusId = null, anchorId = null,
            search = "", searchRev = it.searchRev + 1)
    }
    if (local.value.hiddenOpen) return vm.onEvent(DashboardUiEvent.OnHiddenOpenPlaylist(id))
    vm.onEvent(DashboardUiEvent.OnOpenPlaylist(id))
}

/** Checked rows as task ids: a playlist or folder row stands for all its downloads. */
internal fun Presenter.expandPlaylistRows(ids: Collection<String>): List<String> = if (local.value.hiddenOpen) {
    vm.uiState.value.hiddenTaskIdsOfRows(ids)
} else ids.flatMap { id ->
    val state = vm.uiState.value
    val playlist = playlistIdOfRow(id)
    val folder = folderOfRow(id)
    when {
        playlist != null -> state.allTasks.filter { it.playlistId == playlist }.map { it.id }
        folder != null -> folderTasks(state.allTasks, state.playlists, folder).map { it.id }
        else -> listOf(id)
    }
}.distinct()

private fun Presenter.rowClick(id: String, control: Boolean, shift: Boolean) {
    val ui = local.value
    val playlist = playlistIdOfRow(id)
    if (playlist != null && !control && !shift && ui.checkedIds.isEmpty()) return openPlaylist(playlist)
    val folder = folderOfRow(id)
    if (folder != null && !control && !shift && ui.checkedIds.isEmpty()) return openFolderGroup(folder)
    when {
        control -> local.update {
            it.copy(anchorId = id, focusId = null, checkedIds = if (id in it.checkedIds) it.checkedIds - id else it.checkedIds + id)
        }

        shift -> {
            val ids = shownOrder
            val from = ids.indexOf(ui.anchorId ?: ui.selectedTaskId).takeIf { it >= 0 } ?: 0
            val to = ids.indexOf(id)
            if (to >= 0) {
                val range = ids.subList(minOf(from, to), maxOf(from, to) + 1)
                local.update { it.copy(focusId = null, checkedIds = it.checkedIds + range) }
            }
        }

        ui.checkedIds.isNotEmpty() -> local.update {
            it.copy(anchorId = id, focusId = null, checkedIds = if (id in it.checkedIds) it.checkedIds - id else it.checkedIds + id)
        }

        else -> local.update { it.copy(anchorId = id, focusId = null, selectedTaskId = id) }
    }
}

private fun Presenter.rowQuickAction(id: String) {
    if (local.value.hiddenOpen && rowIsGroup(id)) {
        val state = vm.uiState.value
        val tasks = state.hiddenTaskIdsOfRows(listOf(id)).mapNotNull { task(it) }
        val playlist = playlistIdOfRow(id).orEmpty()
        val folder = folderOfRow(id).orEmpty()
        if (anyPausable(tasks)) vm.onEvent(DashboardUiEvent.OnHiddenGroupPause(playlist, folder))
        else if (anyResumable(tasks)) vm.onEvent(DashboardUiEvent.OnHiddenGroupResume(playlist, folder))
        return
    }
    folderOfRow(id)?.let { folder ->
        val state = vm.uiState.value
        val tasks = folderTasks(state.allTasks, state.playlists, folder)
        if (anyPausable(tasks)) vm.onEvent(DashboardUiEvent.OnFolderGroupPause(folder))
        else if (anyResumable(tasks)) vm.onEvent(DashboardUiEvent.OnFolderGroupResume(folder))
        return
    }
    playlistIdOfRow(id)?.let { playlist ->
        val tasks = vm.uiState.value.allTasks.filter { it.playlistId == playlist }
        if (anyPausable(tasks)) vm.onEvent(DashboardUiEvent.OnPlaylistGroupPause(playlist))
        else if (anyResumable(tasks)) vm.onEvent(DashboardUiEvent.OnPlaylistGroupResume(playlist))
        return
    }
    val task = task(id) ?: return
    when (rowActionFor(task)) {
        RowActionCode.PAUSE ->
            if (task.canResume() == false) local.update { it.copy(selectedTaskId = id) }
            else vm.onEvent(DashboardUiEvent.OnPauseClicked(id))

        RowActionCode.RESUME, RowActionCode.START_NOW -> vm.onEvent(DashboardUiEvent.OnResumeClicked(id))
        RowActionCode.OPEN -> openDownloadedFile(taskFilePath(task), id)
        RowActionCode.NONE -> Unit
    }
}

internal fun Presenter.openDownloadedFile(fullPath: String, taskId: String) {
    if (local.value.hiddenOpen) {
        if (!headless && playHiddenTask(taskId)) return
        if (task(taskId)?.let { readPdf(it) } == true) return
        return vm.onEvent(DashboardUiEvent.OnHiddenOpenFile(taskId))
    }
    task(taskId)?.let {
        if (isSavedFileMissing(it)) {
            local.update { state -> state.copy(missingFileTaskId = taskId) }
            return
        }
        if (!headless && playTask(it)) return
        if (readPdf(it)) return
    }
    scope.launch(Dispatchers.IO) {
        if (!pathResolver.fileExists(fullPath)) {
            local.update { it.copy(missingFileTaskId = taskId) }
            return@launch
        }
        if (headless) return@launch
        if (!pathResolver.openFile(fullPath)) pathResolver.openFileLocation(fullPath)
    }
}

private fun Presenter.removeChecked() {
    val ids = expandPlaylistRows(local.value.checkedIds)
    if (ids.isNotEmpty()) vm.onEvent(DashboardUiEvent.OnRemoveSelectedClicked(ids))
}

private fun Presenter.listKey(key: Int, shift: Boolean, rows: Int) {
    val page = rows.coerceAtLeast(1)
    when (ListKeyCode.entries.getOrNull(key)) {
        ListKeyCode.UP -> moveFocus(shift) { current, last -> if (current < 0) last else current - 1 }
        ListKeyCode.DOWN -> moveFocus(shift) { current, _ -> if (current < 0) 0 else current + 1 }
        ListKeyCode.HOME -> moveFocus(shift) { _, _ -> 0 }
        ListKeyCode.END -> moveFocus(shift) { _, last -> last }
        ListKeyCode.PAGE_UP -> moveFocus(shift) { current, last -> if (current < 0) last else current - page }
        ListKeyCode.PAGE_DOWN -> moveFocus(shift) { current, _ -> if (current < 0) 0 else current + page }
        ListKeyCode.OPEN -> keyOpen()
        ListKeyCode.DETAILS -> keyTarget()?.let { task ->
            local.update { it.copy(selectedTaskId = if (it.selectedTaskId == task.id) null else task.id) }
        }
        ListKeyCode.RESUME -> keyResume()
        ListKeyCode.PAUSE -> keyPause()
        ListKeyCode.OPEN_FILE -> keyOpenFile()
        ListKeyCode.OPEN_FOLDER -> keyOpenFolder()
        ListKeyCode.SELECT_ALL -> {
            val ids = shownOrder.toSet()
            local.update { it.copy(checkedIds = ids) }
        }

        ListKeyCode.ESCAPE -> local.update { it.copy(checkedIds = emptySet()) }
        ListKeyCode.DELETE -> {
            val ui = local.value
            if (ui.checkedIds.isNotEmpty()) removeChecked()
            else keyTarget()?.let { vm.onEvent(DashboardUiEvent.OnRemoveClicked(it.id)) }
        }

        null -> Unit
    }
}
