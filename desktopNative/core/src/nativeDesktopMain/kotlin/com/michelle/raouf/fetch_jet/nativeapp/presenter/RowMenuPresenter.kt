package com.michelle.raouf.fetch_jet.nativeapp.presenter

import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.michelle.raouf.fetch_jet.domain.model.canResume
import com.michelle.raouf.fetch_jet.feature.http_downloader.replacementSourcePage
import com.michelle.raouf.fetch_jet.feature.row_menu.RowMenu
import com.michelle.raouf.fetch_jet.feature.row_menu.RowMenuEntry
import com.michelle.raouf.fetch_jet.feature.row_menu.RowMenuOptions
import com.michelle.raouf.fetch_jet.feature.row_menu.RowMenuSection
import com.michelle.raouf.fetch_jet.feature.row_menu.section
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.AppLocalization
import com.michelle.raouf.fetch_jet.nativeapp.dto.RowMenuItemDto
import com.michelle.raouf.fetch_jet.presentation.dashboard.DashboardUiEvent
import com.tbib.kmp_localization.LocalizationManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private fun Presenter.rowMenuEntries(id: String): List<RowMenuEntry> {
    val task = task(id) ?: return emptyList()
    return RowMenu.entries(task, RowMenuOptions(canSend = DEVICE_SYNC_READY))
}

internal fun Presenter.openRowMenu(id: String) {
    val s = LocalizationManager.Strings
    val inHidden = local.value.hiddenOpen
    if (rowIsGroup(id)) {
        rowMenuTask.value = id
        rowMenu.publish(listOf(if (inHidden) RowMenuItemDto(UNHIDE_KEY, s.hiddenUnhide) else RowMenuItemDto(HIDE_KEY, s.hiddenHide)))
        return
    }
    val entries = rowMenuEntries(id)
    if (entries.isEmpty()) return closeRowMenu()
    rowMenuTask.value = id
    val task = task(id) ?: return closeRowMenu()
    val extracting = id in vm.uiState.value.audioExtracting
    val rows = entries.map { entry ->
        val running = entry == RowMenuEntry.EXTRACT_AUDIO && extracting
        entry.section to RowMenuItemDto(
            entry.ordinal,
            if (running) s.audioExtractRunning else RowMenu.label(entry, s, task),
            entry.danger,
            disabled = running,
        )
    }.toMutableList()
    if (!inHidden) rows.add((rows.size - 1).coerceAtLeast(0), RowMenuSection.MANAGE to RowMenuItemDto(HIDE_KEY, s.hiddenHide))
    rowMenu.publish(rows.mapIndexed { index, (section, item) ->
        val starts = index == 0 || rows[index - 1].first != section
        item.copy(divider = starts && index > 0, header = if (starts) sectionLabel(section, s) else "")
    })
}

private fun sectionLabel(section: RowMenuSection, s: AppLocalization): String = when (section) {
    RowMenuSection.OPEN -> s.rowMenuSectionOpen
    RowMenuSection.MEDIA -> s.rowMenuSectionMedia
    RowMenuSection.DOWNLOAD -> s.rowMenuSectionDownload
    RowMenuSection.MANAGE -> s.rowMenuSectionManage
}

private fun Presenter.menuRows(id: String): Set<String> {
    val checked = local.value.checkedIds
    return if (id in checked && checked.size > 1) checked else setOf(id)
}

private fun Presenter.unhideMenuRows(id: String) {
    if (!local.value.hiddenOpen) return
    vm.onEvent(DashboardUiEvent.OnUnhideTasks(expandPlaylistRows(menuRows(id))))
    local.update { it.copy(checkedIds = emptySet(), selectedTaskId = null, focusId = null) }
}

internal fun Presenter.closeRowMenu() {
    rowMenuTask.value = null
    rowMenu.publish(emptyList())
}

internal fun Presenter.pickRowMenu(key: Int) {
    val id = rowMenuTask.value
    closeRowMenu()
    id ?: return
    if (key == HIDE_KEY) return hideTargets(hiddenTargetOf(menuRows(id)))
    if (key == UNHIDE_KEY) return unhideMenuRows(id)
    val entry = RowMenuEntry.entries.getOrNull(key) ?: return
    if (entry !in rowMenuEntries(id)) return
    val task = task(id) ?: return
    when (entry) {
        RowMenuEntry.OPEN -> openDownloadedFile(taskFilePath(task), id)
        RowMenuEntry.OPEN_FOLDER -> if (!headless) scope.launch(Dispatchers.IO) { pathResolver.openFileLocation(taskFullPath(task)) }
        RowMenuEntry.PAUSE ->
            if (task.canResume() == false) local.update { it.copy(restartPauseTaskId = id) }
            else vm.onEvent(DashboardUiEvent.OnPauseClicked(id))

        RowMenuEntry.RESUME -> vm.onEvent(DashboardUiEvent.OnResumeClicked(id))
        RowMenuEntry.EXTRACT -> vm.onEvent(DashboardUiEvent.OnExtractTaskClicked(id))
        RowMenuEntry.COMPRESS -> vm.onEvent(DashboardUiEvent.OnAudioCompressClicked(id))
        RowMenuEntry.CUT -> vm.onEvent(DashboardUiEvent.OnVideoCutClicked(id))
        RowMenuEntry.EXTRACT_AUDIO ->
            if (id !in vm.uiState.value.audioExtracting) vm.onEvent(DashboardUiEvent.OnExtractAudioClicked(id))
        RowMenuEntry.SUBTITLES -> vm.onEvent(DashboardUiEvent.OnSubtitlesClicked(id))
        RowMenuEntry.SEND_TO_DEVICE -> vm.onEvent(DashboardUiEvent.OnShareTaskClicked(id))
        RowMenuEntry.COPY_LINK -> vm.onEvent(DashboardUiEvent.OnCopyTaskLink(id))
        RowMenuEntry.REPLACE_LINK -> vm.onEvent(DashboardUiEvent.OnReplaceTaskLink(id))
        RowMenuEntry.OPEN_SOURCE -> task.replacementSourcePage()?.let { openExternal(it) }
        RowMenuEntry.REFRESH_LINK -> vm.onEvent(DashboardUiEvent.OnRefreshTaskLink(id))
        RowMenuEntry.CANCEL_LINK_REFRESH -> vm.onEvent(DashboardUiEvent.OnCancelTaskLinkRefresh(id))
        RowMenuEntry.SELECT -> local.update { it.copy(checkedIds = it.checkedIds + id) }
        RowMenuEntry.DETAILS -> local.update { it.copy(selectedTaskId = id) }
        RowMenuEntry.UNHIDE -> unhideMenuRows(id)
        RowMenuEntry.DELETE -> vm.onEvent(DashboardUiEvent.OnRemoveClicked(id))
    }
}
