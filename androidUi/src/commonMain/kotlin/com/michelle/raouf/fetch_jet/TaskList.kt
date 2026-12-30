package com.michelle.raouf.fetch_jet

import kotlinx.coroutines.delay
import com.michelle.raouf.fetch_jet.presentation.dashboard.taskRevealed
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.michelle.raouf.fetch_jet.presentation.dashboard.PLAYLIST_ROW_PREFIX
import com.michelle.raouf.fetch_jet.presentation.dashboard.PlaylistGroup
import com.michelle.raouf.fetch_jet.presentation.dashboard.TaskListItem
import com.michelle.raouf.fetch_jet.presentation.dashboard.groupDownloads
import com.michelle.raouf.fetch_jet.presentation.dashboard.FolderGroup
import com.michelle.raouf.fetch_jet.presentation.dashboard.FOLDER_ROW_PREFIX
import com.michelle.raouf.fetch_jet.presentation.dashboard.folderGroup
import com.michelle.raouf.fetch_jet.presentation.dashboard.folderKey
import com.michelle.raouf.fetch_jet.presentation.dashboard.folderOfRow
import com.michelle.raouf.fetch_jet.presentation.dashboard.folderTasks
import com.michelle.raouf.fetch_jet.presentation.dashboard.inFolderGroup
import com.michelle.raouf.fetch_jet.presentation.dashboard.matchesPlaylistTitle
import com.michelle.raouf.fetch_jet.presentation.dashboard.playlistIdOfRow
import com.michelle.raouf.fetch_jet.presentation.dashboard.playlistTasks
import com.michelle.raouf.fetch_jet.presentation.dashboard.sortTasks
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import com.michelle.raouf.fetch_jet.core.filesystem.PathResolver
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.canResume
import com.michelle.raouf.fetch_jet.feature.row_menu.RowMenuOptions
import com.michelle.raouf.fetch_jet.presentation.dashboard.DashboardTab
import com.michelle.raouf.fetch_jet.presentation.dashboard.DashboardUiEvent
import com.michelle.raouf.fetch_jet.presentation.dashboard.DashboardViewModel
import com.michelle.raouf.fetch_jet.presentation.dashboard.HiddenUiState
import com.michelle.raouf.fetch_jet.presentation.dashboard.hiddenWorkingText
import com.michelle.raouf.fetch_jet.presentation.dashboard.TaskSortOption
import com.michelle.raouf.fetch_jet.theme.StatusPaused
import com.michelle.raouf.fetch_jet.ui.RowAction
import com.michelle.raouf.fetch_jet.ui.SideFilter
import com.michelle.raouf.fetch_jet.ui.TaskRow
import com.michelle.raouf.fetch_jet.ui.TaskRowMenu
import com.michelle.raouf.fetch_jet.ui.TaskRowsHeader
import com.michelle.raouf.fetch_jet.ui.rowActionFor
import com.michelle.raouf.fetch_jet.utils.decodeUnicodeText
import com.michelle.raouf.fetch_jet.utils.formatSpeed
import com.tbib.kmp_localization.LocalizationManager
import kotlinx.coroutines.launch

@Composable
internal fun ProgressBanner(text: String, fraction: Float?) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.1f),
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(6.dp))
            if (fraction != null) {
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
internal fun ToolsDownloadBanner(tool: String?, fraction: Float?) {
    ProgressBanner(
        LocalizationManager.Strings.homeUpdatingMediaTools(tool.orEmpty(), fraction?.let { (it * 100).toInt() }),
        fraction
    )
}

@Composable
internal fun HiddenWorkBanner(hidden: HiddenUiState) {
    ProgressBanner(hiddenWorkingText(hidden.workDone, hidden.workTotal), hidden.workFraction.takeIf { it > 0f })
}

@Composable
internal fun TaskListArea(
    onAddRequest: () -> Unit,
    tasks: List<DownloadTask>,
    viewModel: DashboardViewModel,
    speedDisplayUnit: String = "MB/s",
    selectedTab: DashboardTab = DashboardTab.ALL,
    sortOption: TaskSortOption = TaskSortOption.DATE_DESC,
    selectedTaskId: String? = null,
    onSelect: (String?) -> Unit = {},
    /** Search typed in the top bar (wide layouts); null = this list shows its own search box. */
    externalSearch: String? = null,
    onListSearchChange: ((String) -> Unit)? = null,
    /** Downloading / Waiting / Paused & failed / Completed headers. */
    groupByState: Boolean = selectedTab == DashboardTab.ALL,
    /** Phone: Pause all / Resume all / Sort live in the header's ⋮ menu, not above the list. */
    showToolbar: Boolean = true
) {
    // The ViewModel already orders the list (running first, then waiting, paused, failed).
    // Mixed views show one header per state; tap a header to fold / unfold it.
    val uiState by viewModel.uiState.collectAsState()
    val records = uiState.playlists
    val openGroup = uiState.openPlaylistId?.let { id ->
        records[id]?.let { PlaylistGroup(it, sortTasks(playlistTasks(uiState.allTasks, id), uiState.sortOption)) }
    }
    val openFolder = if (openGroup == null) uiState.openFolder?.let { folder ->
        folderGroup(uiState.allTasks, records, folder)?.let { it.copy(tasks = sortTasks(it.tasks, uiState.sortOption)) }
    } else null
    val inPage = openGroup != null || openFolder != null
    val shortScreen = com.michelle.raouf.fetch_jet.ui.isShortScreen()
    val grouped = inPage || groupByState
    val collapsedGroups = remember { mutableStateMapOf<String, Boolean>() }
    // Search by file name (or link) in the current view.
    var localSearch by remember(openGroup?.id, openFolder?.folder) { mutableStateOf("") }
    val searchQuery = externalSearch ?: localSearch
    val allTasks = when {
        openGroup != null -> openGroup.tasks
        openFolder != null -> openFolder.tasks
        else -> tasks
    }
    val shownTasks = remember(allTasks, searchQuery, records, openGroup?.id, openFolder?.folder) {
        val q = searchQuery.trim()
        if (q.isEmpty()) allTasks
        else allTasks.filter {
            it.fileName.contains(q, ignoreCase = true) || it.url.contains(q, ignoreCase = true) ||
                    (it.originalUrl?.contains(q, ignoreCase = true) == true) ||
                    (!inPage && matchesPlaylistTitle(it, records, q))
        }
    }
    val listOwnsSearch = externalSearch == null || onListSearchChange != null
    val showSearch = listOwnsSearch && (allTasks.isNotEmpty() || searchQuery.isNotEmpty())
    val searchInList = showSearch && scrollTaskSearchWithList()
    val unfinished =
        remember(shownTasks) { shownTasks.filter { it.status != DownloadStatus.COMPLETED } }
    val byFolder = uiState.groupByFolder
    val folding = !inPage && (records.isNotEmpty() || byFolder)
    val itemsOf: (List<DownloadTask>) -> List<TaskListItem> = { list ->
        if (!folding) list.map { TaskListItem.Single(it) } else groupDownloads(list, uiState.allTasks, records, byFolder)
    }
    val expandIds: (Collection<String>) -> List<String> = { keys ->
        keys.flatMap { key ->
            playlistIdOfRow(key)?.let { id -> playlistTasks(uiState.allTasks, id).map { it.id } }
                ?: folderOfRow(key)?.let { folder -> folderTasks(uiState.allTasks, records, folder).map { it.id } }
                ?: listOf(key)
        }.distinct()
    }

    var checkedIds by remember { mutableStateOf(emptySet<String>()) }
    var menuTaskId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(allTasks, records) {
        val ids = allTasks.mapTo(HashSet()) { it.id }
        if (folding) allTasks.forEach {
            if (it.playlistId in records) ids.add(PLAYLIST_ROW_PREFIX + it.playlistId)
            else if (byFolder && inFolderGroup(it, records)) ids.add(FOLDER_ROW_PREFIX + folderKey(it.destinationPath))
        }
        if (!ids.containsAll(checkedIds)) checkedIds = checkedIds.filterTo(HashSet()) { it in ids }
    }
    val selectionMode = checkedIds.isNotEmpty()
    val headerInList = shortScreen && inPage && !selectionMode && shownTasks.isNotEmpty()
    var hideRequest by remember { mutableStateOf<DashboardUiEvent.OnHideTargets?>(null) }
    val sendHide: (DashboardUiEvent.OnHideTargets) -> Unit = { request ->
        viewModel.onEvent(request)
        checkedIds = emptySet()
    }
    val requestHide: (List<String>, List<String>, List<String>) -> Unit = { taskIds, playlistIds, folders ->
        val request = DashboardUiEvent.OnHideTargets(taskIds, playlistIds, folders)
        if (uiState.hidden.lockType == null) hideRequest = request else sendHide(request)
    }
    val requestHideKeys: (Collection<String>) -> Unit = { keys ->
        val playlistIds = keys.mapNotNull { playlistIdOfRow(it) }.distinct()
        val folders = keys.mapNotNull { folderOfRow(it) }.distinct()
        val taskIds = expandIds(keys.filter { playlistIdOfRow(it) == null && folderOfRow(it) == null })
        requestHide(taskIds, playlistIds, folders)
    }
    hideRequest?.let { request ->
        com.michelle.raouf.fetch_jet.ui.SetPinDialog(
            viewModel = viewModel,
            onDismiss = { hideRequest = null },
            onDone = {
                hideRequest = null
                sendHide(request.copy(lockAfter = true))
            }
        )
    }
    var anchorId by remember { mutableStateOf<String?>(null) }
    val listFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    val searchFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    var searchHasFocus by remember { mutableStateOf(false) }
    var cursorId by remember { mutableStateOf<String?>(null) }
    var showShortcuts by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val pathResolver = remember { PathResolver() }
    LaunchedEffect(Unit) { runCatching { listFocus.requestFocus() } }
    if (showShortcuts) {
        com.michelle.raouf.fetch_jet.ui.ShortcutsDialog(onDismiss = { showShortcuts = false })
    }
    NavigationBackHandler(
        state = rememberNavigationEventState(NavigationEventInfo.None),
        isBackEnabled = selectionMode,
        onBackCompleted = { checkedIds = emptySet() }
    )
    NavigationBackHandler(
        state = rememberNavigationEventState(NavigationEventInfo.None),
        isBackEnabled = openGroup != null && !selectionMode,
        onBackCompleted = { viewModel.onEvent(DashboardUiEvent.OnClosePlaylist) }
    )
    NavigationBackHandler(
        state = rememberNavigationEventState(NavigationEventInfo.None),
        isBackEnabled = openFolder != null && !selectionMode,
        onBackCompleted = { viewModel.onEvent(DashboardUiEvent.OnCloseFolderGroup) }
    )

    val tasks = shownTasks
    val shownOrder = if (grouped) {
        taskStateGroups(tasks).filter { collapsedGroups[it.key] != true }.flatMap { it.tasks }
    } else tasks
    val fullPathOf: (DownloadTask) -> String = { t ->
        val dest = t.destinationPath.trimEnd('/', '\\')
        val sep = if (dest.contains('\\')) "\\" else "/"
        decodeUnicodeText(
            if (t.fileName.isNotBlank()) "$dest$sep${t.fileName}" else t.destinationPath
        ).trim()
    }
    val lazyIndexOf: (String) -> Int = { id ->
        if (!grouped) {
            tasks.indexOfFirst { it.id == id }
        } else {
            var index = 0
            var found = -1
            for (group in taskStateGroups(tasks)) {
                index++
                if (collapsedGroups[group.key] == true) continue
                val at = group.tasks.indexOfFirst { it.id == id }
                if (at >= 0) {
                    found = index + at
                    break
                }
                index += group.tasks.size
            }
            found
        }
    }
    val moveCursor: (Int, Boolean) -> Unit = { target, extend ->
        val ids = shownOrder.map { it.id }
        if (target in ids.indices) {
            val id = ids[target]
            if (extend) {
                val from = ids.indexOf(anchorId ?: cursorId ?: selectedTaskId)
                    .takeIf { it >= 0 } ?: target
                anchorId = ids[from]
                checkedIds = ids.subList(minOf(from, target), maxOf(from, target) + 1).toHashSet()
            } else {
                anchorId = id
            }
            cursorId = id
            if (selectedTaskId != null) onSelect(id)
            val index = lazyIndexOf(id)
            if (index >= 0) {
                scope.launch {
                    val info = listState.layoutInfo
                    val item = info.visibleItemsInfo.firstOrNull { it.index == index }
                    val end = info.viewportEndOffset - info.afterContentPadding
                    if (item == null) {
                        listState.animateScrollToItem(index)
                    } else if (item.offset < 0) {
                        listState.animateScrollBy(item.offset.toFloat())
                    } else if (item.offset + item.size > end) {
                        listState.animateScrollBy((item.offset + item.size - end).toFloat())
                    }
                }
            }
        }
    }
    val typing = searchHasFocus && listOwnsSearch && allTasks.isNotEmpty()
    Column(
        modifier = Modifier.fillMaxSize()
            .focusRequester(listFocus)
            .focusable()
            .onKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown || typing) return@onKeyEvent false
                val mod = e.isCtrlPressed || e.isMetaPressed
                val ids = shownOrder.map { it.id }
                val at = ids.indexOf(cursorId ?: selectedTaskId ?: anchorId)
                val currentId = cursorId ?: selectedTaskId
                val current = shownOrder.firstOrNull { it.id == currentId }
                val targets = if (selectionMode) shownOrder.filter { it.id in checkedIds }
                else listOfNotNull(current)
                when {
                    e.key == Key.F1 -> {
                        showShortcuts = true
                        true
                    }

                    e.key == Key.DirectionDown && !mod && !e.isAltPressed -> {
                        if (ids.isNotEmpty()) {
                            moveCursor(
                                if (at < 0) 0 else minOf(at + 1, ids.lastIndex),
                                e.isShiftPressed
                            )
                        }
                        true
                    }

                    e.key == Key.DirectionUp && !mod && !e.isAltPressed -> {
                        if (ids.isNotEmpty()) {
                            moveCursor(
                                if (at < 0) ids.lastIndex else maxOf(at - 1, 0),
                                e.isShiftPressed
                            )
                        }
                        true
                    }

                    e.key == Key.MoveHome && !mod && !e.isAltPressed -> {
                        if (ids.isNotEmpty()) moveCursor(0, e.isShiftPressed)
                        true
                    }

                    e.key == Key.MoveEnd && !mod && !e.isAltPressed -> {
                        if (ids.isNotEmpty()) moveCursor(ids.lastIndex, e.isShiftPressed)
                        true
                    }

                    (e.key == Key.Enter || e.key == Key.NumPadEnter) && !mod -> {
                        if (current == null) {
                            false
                        } else {
                            if (!e.isAltPressed && current.status == DownloadStatus.COMPLETED) {
                                openDownloadedFile(fullPathOf(current), current.id)
                            } else {
                                onSelect(current.id)
                            }
                            true
                        }
                    }

                    e.key == Key.R && mod -> {
                        targets.forEach { t ->
                            val action = rowActionFor(t)
                            if (action == RowAction.RESUME || action == RowAction.START_NOW) {
                                viewModel.onEvent(DashboardUiEvent.OnResumeClicked(t.id))
                            }
                        }
                        true
                    }

                    e.key == Key.P && mod -> {
                        val running = targets.filter { rowActionFor(it) == RowAction.PAUSE }
                        if (running.size == 1 && running[0].canResume() == false) {
                            onSelect(running[0].id)
                        } else {
                            running.forEach { t ->
                                if (t.canResume() != false) {
                                    viewModel.onEvent(DashboardUiEvent.OnPauseClicked(t.id))
                                }
                            }
                        }
                        true
                    }

                    e.key == Key.O && mod -> {
                        if (current != null && current.status == DownloadStatus.COMPLETED) {
                            openDownloadedFile(fullPathOf(current), current.id)
                        }
                        true
                    }

                    e.key == Key.E && mod -> {
                        if (current != null && pathResolver.isOpenFolderSupported()) {
                            pathResolver.openFileLocation(fullPathOf(current))
                        }
                        true
                    }

                    e.key == Key.N && mod -> {
                        onAddRequest()
                        true
                    }

                    e.key == Key.F && mod -> {
                        runCatching {
                            if (searchInList) {
                                scope.launch {
                                    listState.scrollToItem(0)
                                    androidx.compose.runtime.withFrameNanos { }
                                    runCatching { searchFocus.requestFocus() }
                                }
                            } else if (listOwnsSearch && showSearch) searchFocus.requestFocus()
                            else com.michelle.raouf.fetch_jet.ui.ListShortcuts.topBarSearch.requestFocus()
                        }
                        true
                    }

                    e.key == Key.A && mod -> {
                        checkedIds = shownOrder.mapTo(HashSet()) { it.id }
                        true
                    }

                    e.key == Key.Escape && (selectionMode || cursorId != null) -> {
                        checkedIds = emptySet()
                        cursorId = null
                        true
                    }

                    e.key == Key.Delete || (e.key == Key.Backspace && e.isMetaPressed) -> {
                        when {
                            selectionMode -> viewModel.onEvent(
                                DashboardUiEvent.OnRemoveSelectedClicked(expandIds(checkedIds))
                            )

                            current != null -> viewModel.onEvent(
                                DashboardUiEvent.OnRemoveClicked(current.id)
                            )
                        }
                        true
                    }

                    else -> false
                }
            }
    ) {
        if (uiState.isDownloadingYtDlp && uiState.toolDownloadName != null) {
            ToolsDownloadBanner(uiState.toolDownloadName, uiState.toolDownloadFraction)
        }
        if (uiState.hidden.working) HiddenWorkBanner(uiState.hidden)
        com.michelle.raouf.fetch_jet.ui.WhenDoneBanner()
        val searchField: @Composable () -> Unit = {
            TaskSearchField(
                value = searchQuery,
                onValueChange = onListSearchChange ?: { localSearch = it },
                modifier = Modifier.focusRequester(searchFocus)
                    .onFocusChanged { searchHasFocus = it.hasFocus }
            )
        }
        if (showSearch && !searchInList) searchField()
    val playerMode by com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings.inAppPlayer.collectAsState()
    fun playGroup(groupKey: String, groupTasks: List<DownloadTask>): (() -> Unit)? =
        if (playerMode == com.michelle.raouf.fetch_jet.feature.media_player.PlayerMode.OFF ||
            !com.michelle.raouf.fetch_jet.feature.media_player.MediaPlayback.hasPlayable(groupTasks)
        ) null
        else {
            {
                com.michelle.raouf.fetch_jet.feature.media_player.MediaPlayback
                    .queueForGroup(groupKey, groupTasks, decode = { decodeUnicodeText(it) })
                    ?.let { com.michelle.raouf.fetch_jet.feature.media_player.PlayerRequests.open(it) }
            }
        }
        val pageHeader: @Composable () -> Unit = {
            if (openGroup != null) {
                com.michelle.raouf.fetch_jet.ui.PlaylistPageHeader(
                    group = openGroup,
                    languages = uiState.playlistLanguages,
                    onBack = { viewModel.onEvent(DashboardUiEvent.OnClosePlaylist) },
                    onCheck = { viewModel.onEvent(DashboardUiEvent.OnPlaylistCheck(openGroup.id)) },
                    onPauseAll = { viewModel.onEvent(DashboardUiEvent.OnPlaylistGroupPause(openGroup.id)) },
                    onResumeAll = { viewModel.onEvent(DashboardUiEvent.OnPlaylistGroupResume(openGroup.id)) },
                    onDelete = { viewModel.onEvent(DashboardUiEvent.OnPlaylistGroupRemove(openGroup.id)) },
                    onHide = { requestHide(emptyList(), listOf(openGroup.id), emptyList()) },
                    onReadLanguages = { viewModel.onEvent(DashboardUiEvent.OnPlaylistReadLanguages(openGroup.id)) },
                    onAddLanguage = { code -> viewModel.onEvent(DashboardUiEvent.OnPlaylistAddLanguage(openGroup.id, code)) },
                    onDismissLanguages = { viewModel.onEvent(DashboardUiEvent.OnPlaylistLanguagesDismiss) },
                    onOpenFolder = openGroup.tasks.firstOrNull()?.takeIf { pathResolver.isOpenFolderSupported() }
                        ?.let { first -> { pathResolver.openFileLocation(fullPathOf(first)) } },
                    onPlay = playGroup(openGroup.id, openGroup.tasks),
                    sortOption = uiState.sortOption,
                    onSort = { viewModel.onEvent(DashboardUiEvent.OnSortChanged(it)) },
                    compact = shortScreen
                )
            } else if (openFolder != null) {
                val firstFile = openFolder.tasks.firstOrNull()
                com.michelle.raouf.fetch_jet.ui.FolderPageHeader(
                    group = openFolder,
                    canOpenFolder = firstFile != null && pathResolver.isOpenFolderSupported(),
                    onBack = { viewModel.onEvent(DashboardUiEvent.OnCloseFolderGroup) },
                    onOpenFolder = { if (firstFile != null) pathResolver.openFileLocation(fullPathOf(firstFile)) },
                    onPauseAll = { viewModel.onEvent(DashboardUiEvent.OnFolderGroupPause(openFolder.folder)) },
                    onResumeAll = { viewModel.onEvent(DashboardUiEvent.OnFolderGroupResume(openFolder.folder)) },
                    onDelete = { viewModel.onEvent(DashboardUiEvent.OnFolderGroupRemove(openFolder.folder)) },
                    onHide = { requestHide(emptyList(), emptyList(), listOf(openFolder.folder)) },
                    onPlay = playGroup(FOLDER_ROW_PREFIX + openFolder.folder, openFolder.tasks),
                    sortOption = uiState.sortOption,
                    onSort = { viewModel.onEvent(DashboardUiEvent.OnSortChanged(it)) },
                    compact = shortScreen
                )
            }
        }
        val rowKeys = itemsOf(tasks).map { it.key }
        val mergeTasks = remember(checkedIds, uiState.allTasks, shownOrder) {
            if (checkedIds.size < 2 && checkedIds.none { playlistIdOfRow(it) != null || folderOfRow(it) != null }) emptyList() else {
                val byId = uiState.allTasks.associateBy { it.id }
                val shownIndex = shownOrder.withIndex().associate { it.value.id to it.index }
                val allIndex = uiState.allTasks.withIndex().associate { it.value.id to it.index }
                expandIds(checkedIds).mapNotNull { byId[it] }
                    .sortedWith(compareBy({ shownIndex[it.id] ?: Int.MAX_VALUE }, { allIndex[it.id] ?: Int.MAX_VALUE }))
            }
        }
        if (selectionMode) {
            SelectionBar(
                count = checkedIds.size,
                allChecked = rowKeys.isNotEmpty() && rowKeys.all { it in checkedIds },
                onCheckAll = { all ->
                    checkedIds = if (all) rowKeys.toHashSet() else emptySet()
                },
                onDelete = { viewModel.onEvent(DashboardUiEvent.OnRemoveSelectedClicked(expandIds(checkedIds))) },
                onExport = { viewModel.onEvent(DashboardUiEvent.OnExportLinksClicked(expandIds(checkedIds))) },
                onHide = { requestHideKeys(checkedIds) },
                onClose = { checkedIds = emptySet() },
                onMerge = if (com.michelle.raouf.fetch_jet.feature.video_merge.VideoMerge.canMergeAll(mergeTasks)) {
                    { viewModel.onEvent(DashboardUiEvent.OnMergeVideosClicked(mergeTasks.map { it.id })) }
                } else null
            )
        } else if (inPage && !headerInList) {
            pageHeader()
        } else if (tasks.isNotEmpty() && showToolbar) {
            ListToolbar(
                tasks = unfinished,
                sortOption = sortOption,
                onPauseAll = { viewModel.onEvent(DashboardUiEvent.OnPauseAllClicked) },
                onResumeAll = { viewModel.onEvent(DashboardUiEvent.OnResumeAllClicked) },
                onSort = { viewModel.onEvent(DashboardUiEvent.OnSortChanged(it)) }
            )
        }

        val emptyState: @Composable (Modifier) -> Unit = { modifier ->
            Box(
                modifier = modifier,
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("📥", fontSize = 48.sp)
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = if (searchQuery.isNotBlank()) LocalizationManager.Strings.homeNoDownloadsMatch(
                            searchQuery.trim()
                        ) else LocalizationManager.Strings.homeNoTasksInView,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = if (searchQuery.isNotBlank()) LocalizationManager.Strings.homeTryAnotherName else LocalizationManager.Strings.homeAddDownloadToGetStarted,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                    )
                }
            }
        }
        if (tasks.isEmpty() && !searchInList) {
            emptyState(Modifier.fillMaxSize())
            return@Column
        }

        val rowsHeader: @Composable () -> Unit = {
            TaskRowsHeader(
                allChecked = rowKeys.all { it in checkedIds },
                someChecked = selectionMode,
                onCheckAll = { all ->
                    checkedIds = if (all) rowKeys.toHashSet() else emptySet()
                }
            )
        }
        if (!headerInList) rowsHeader()
        val revealId = uiState.revealTaskId
        var revealIndex = -1
        var revealSection: String? = null
        if (revealId.isNotEmpty()) {
            fun holds(item: TaskListItem) = when (item) {
                is TaskListItem.Single -> item.task.id == revealId
                is TaskListItem.Group -> item.group.tasks.any { it.id == revealId }
                is TaskListItem.Folder -> item.group.tasks.any { it.id == revealId }
            }
            var index = (if (headerInList) 1 else 0) + (if (searchInList) 1 else 0)
            if (grouped) {
                val placed = HashSet<String>()
                for (group in taskStateGroups(tasks)) {
                    val rows = itemsOf(group.tasks).filter { it is TaskListItem.Single || placed.add(it.key) }
                    if (rows.isEmpty()) continue
                    val at = rows.indexOfFirst { holds(it) }
                    if (at >= 0) {
                        if (collapsedGroups[group.key] == true) revealSection = group.key
                        else revealIndex = if (at == 0) index else index + 1 + at
                        break
                    }
                    index += 1 + if (collapsedGroups[group.key] == true) 0 else rows.size
                }
            } else {
                val at = itemsOf(tasks).indexOfFirst { holds(it) }
                if (at >= 0) revealIndex = index + at
            }
        }
        LaunchedEffect(uiState.scrollToTopSignal, revealIndex, revealSection) {
            revealSection?.let { collapsedGroups[it] = false }
            if (revealIndex >= 0) {
                listState.animateScrollToItem(revealIndex)
                viewModel.taskRevealed(revealId)
            }
        }
        var flashId by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(uiState.scrollToTopSignal) {
            if (revealId.isNotEmpty()) {
                flashId = revealId
                delay(5000)
                viewModel.taskRevealed(revealId)
                if (flashId == revealId) flashId = null
            }
        }
        Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            // Phone: room so the floating add button never hides the last row.
            contentPadding = PaddingValues(top = 4.dp, bottom = if (showToolbar) 16.dp else 88.dp)
        ) {
            if (headerInList) item(key = "page-header") {
                Column {
                    pageHeader()
                    rowsHeader()
                }
            }
            if (searchInList) item(key = "task-search") { searchField() }
            if (tasks.isEmpty()) item(key = "empty-state") {
                emptyState(Modifier.fillMaxWidth().padding(vertical = 24.dp))
            }
            val taskItem: @Composable (DownloadTask) -> Unit = { task ->
                TaskRow(
                    task = task,
                    selected = task.id == selectedTaskId || task.id == cursorId || task.id == flashId,
                    speedDisplayUnit = speedDisplayUnit,
                    fileMissing = task.id in uiState.missingFiles,
                    onClick = {
                        anchorId = task.id
                        cursorId = null
                        runCatching { listFocus.requestFocus() }
                        onSelect(task.id)
                    },
                    checked = task.id in checkedIds,
                    selectionMode = selectionMode,
                    onCheckedChange = { on ->
                        anchorId = task.id
                        runCatching { listFocus.requestFocus() }
                        checkedIds = if (on) checkedIds + task.id else checkedIds - task.id
                    },
                    onCtrlClick = ({
                        anchorId = task.id
                        runCatching { listFocus.requestFocus() }
                        checkedIds =
                            if (task.id in checkedIds) checkedIds - task.id else checkedIds + task.id
                    }),
                    onShiftClick = ({
                        runCatching { listFocus.requestFocus() }
                        val ids = shownOrder.map { it.id }
                        val from = ids.indexOf(anchorId ?: selectedTaskId).takeIf { it >= 0 } ?: 0
                        val to = ids.indexOf(task.id)
                        if (to >= 0) {
                            checkedIds =
                                checkedIds + ids.subList(minOf(from, to), maxOf(from, to) + 1)
                        }
                    }),
                    onLongClick = {
                        if (selectionMode) checkedIds = checkedIds + task.id else menuTaskId = task.id
                    },
                    rowMenu = {
                        TaskRowMenu(
                            task = task,
                            expanded = menuTaskId == task.id,
                            viewModel = viewModel,
                            options = RowMenuOptions(selectEntry = true),
                            extraLabel = LocalizationManager.Strings.hiddenHide,
                            onExtra = { requestHide(listOf(task.id), emptyList(), emptyList()) },
                            onDismiss = {
                                menuTaskId = null
                                checkedIds = checkedIds + task.id
                            },
                            onPicked = { menuTaskId = null },
                            onOpen = { openDownloadedFile(fullPathOf(task), task.id) },
                            onOpenFolder = {
                                if (pathResolver.isOpenFolderSupported()) pathResolver.openFileLocation(fullPathOf(task)) else onSelect(task.id)
                            },
                            onSelect = { checkedIds = checkedIds + task.id },
                            onDetails = { onSelect(task.id) }
                        )
                    },
                    onCompress = if (com.michelle.raouf.fetch_jet.feature.audio_compress.AudioCompress.canCompress(task)) {
                        { viewModel.onEvent(DashboardUiEvent.OnAudioCompressClicked(task.id)) }
                    } else null,
                    onExtract = if (com.michelle.raouf.fetch_jet.feature.archive_extract.ArchiveTasks.canExtract(task)) {
                        { viewModel.onEvent(DashboardUiEvent.OnExtractTaskClicked(task.id)) }
                    } else null,
                    onQuickAction = { action ->
                        when (action) {
                            // A download that cannot resume warns before pausing: in its details.
                            RowAction.PAUSE -> if (task.canResume() == false) onSelect(task.id)
                            else viewModel.onEvent(DashboardUiEvent.OnPauseClicked(task.id))

                            RowAction.RESUME, RowAction.START_NOW ->
                                viewModel.onEvent(DashboardUiEvent.OnResumeClicked(task.id))

                            RowAction.OPEN -> {
                                val dest = task.destinationPath.trimEnd('/', '\\')
                                val sep = if (dest.contains('\\')) "\\" else "/"
                                openDownloadedFile(decodeUnicodeText("$dest$sep${task.fileName}").trim(), task.id)
                            }

                            RowAction.NONE -> {}
                        }
                    },
                    onPriorityChanged = { priority ->
                        viewModel.onEvent(DashboardUiEvent.OnTaskPriorityChanged(task.id, priority))
                    }
                )
            }

            val groupItem: @Composable (PlaylistGroup) -> Unit = { group ->
                val key = PLAYLIST_ROW_PREFIX + group.id
                com.michelle.raouf.fetch_jet.ui.PlaylistGroupRow(
                    group = group,
                    speedDisplayUnit = speedDisplayUnit,
                    onClick = {
                        checkedIds = emptySet()
                        viewModel.onEvent(DashboardUiEvent.OnOpenPlaylist(group.id))
                    },
                    onPause = { viewModel.onEvent(DashboardUiEvent.OnPlaylistGroupPause(group.id)) },
                    onResume = { viewModel.onEvent(DashboardUiEvent.OnPlaylistGroupResume(group.id)) },
                    checked = key in checkedIds,
                    selectionMode = selectionMode,
                    onCheckedChange = { on -> checkedIds = if (on) checkedIds + key else checkedIds - key },
                    onLongClick = { checkedIds = checkedIds + key }
                )
            }
            val folderItem: @Composable (FolderGroup) -> Unit = { group ->
                val key = FOLDER_ROW_PREFIX + group.folder
                com.michelle.raouf.fetch_jet.ui.FolderGroupRow(
                    group = group,
                    speedDisplayUnit = speedDisplayUnit,
                    onClick = {
                        checkedIds = emptySet()
                        viewModel.onEvent(DashboardUiEvent.OnOpenFolderGroup(group.folder))
                    },
                    onPause = { viewModel.onEvent(DashboardUiEvent.OnFolderGroupPause(group.folder)) },
                    onResume = { viewModel.onEvent(DashboardUiEvent.OnFolderGroupResume(group.folder)) },
                    checked = key in checkedIds,
                    selectionMode = selectionMode,
                    onCheckedChange = { on -> checkedIds = if (on) checkedIds + key else checkedIds - key },
                    onLongClick = { checkedIds = checkedIds + key }
                )
            }
            val rowItem: @Composable (TaskListItem) -> Unit = { item ->
                when (item) {
                    is TaskListItem.Single -> taskItem(item.task)
                    is TaskListItem.Group -> groupItem(item.group)
                    is TaskListItem.Folder -> folderItem(item.group)
                }
            }
            if (grouped) {
                val placedGroups = HashSet<String>()
                taskStateGroups(tasks).forEach { group ->
                    val rows = itemsOf(group.tasks).filter { it is TaskListItem.Single || placedGroups.add(it.key) }
                    if (rows.isEmpty()) return@forEach
                    val collapsed = collapsedGroups[group.key] == true
                    item(key = "header-" + group.key) {
                        SectionHeader(
                            emoji = group.emoji,
                            title = group.title,
                            count = rows.size,
                            color = group.color(),
                            collapsed = collapsed,
                            onToggle = { collapsedGroups[group.key] = !collapsed }
                        )
                    }
                    if (!collapsed) items(rows, key = { it.key }) { rowItem(it) }
                }
            } else {
                items(itemsOf(tasks), key = { it.key }) { rowItem(it) }
            }
        }
            com.michelle.raouf.fetch_jet.ui.AppScrollbar(
                listState,
                Modifier.align(Alignment.CenterEnd)
            )
        }
    }
}

@Composable
internal fun scrollTaskSearchWithList(): Boolean {
    val size = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize
    return size.width > size.height && com.michelle.raouf.fetch_jet.ui.isShortScreen()
}

@Composable
internal fun TaskSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    com.michelle.raouf.fetch_jet.ui.FetchJetTextField(
        value = value,
        onValueChange = onValueChange,
        placeholder = LocalizationManager.Strings.homeSearchDownloadsByNamePlaceholder,
        leading = { Text("🔍", fontSize = 14.sp) },
        trailing = if (value.isNotEmpty()) {
            { com.michelle.raouf.fetch_jet.ui.FieldIconButton("✕", onClick = { onValueChange("") }) }
        } else null,
        modifier = modifier.fillMaxWidth().padding(bottom = 8.dp)
    )
}

@Composable
internal fun SectionHeader(
    emoji: String,
    title: String,
    count: Int,
    color: Color,
    collapsed: Boolean = false,
    onToggle: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (onToggle != null) Modifier.clip(RoundedCornerShape(8.dp))
                    .clickable { onToggle() } else Modifier)
            .padding(top = 6.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (onToggle != null) {
            Text(
                text = if (collapsed) "▶" else "▼",
                fontSize = 11.sp,
                color = color,
                modifier = Modifier.padding(end = 6.dp)
            )
        }
        Text(emoji, fontSize = 14.sp)
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = color
        )
        Spacer(modifier = Modifier.width(8.dp))
        Surface(
            shape = CircleShape,
            color = color.copy(alpha = 0.15f)
        ) {
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = color,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Box(
            modifier = Modifier
                .weight(1f)
                .height(1.dp)
                .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        )
    }
}

/** Bottom line of the wide layout: what runs, what waits, the queue size and the speed limit. */
@Composable
internal fun QueueStatusBar(
    tasks: List<DownloadTask>,
    globalLimitBytes: Long,
    speedDisplayUnit: String
) {
    val maxAtOnce by com.michelle.raouf.fetch_jet.feature.queue_manager.QueueManagerRepository.getInstance()
        .maxConcurrentDownloads.collectAsState()
    val running = tasks.count {
        !it.waitingInQueue && (it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.CONNECTING)
    }
    val waiting = tasks.count { it.waitingInQueue }
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val style = MaterialTheme.typography.labelMedium
        val color = MaterialTheme.colorScheme.onSurfaceVariant
        Text(
            LocalizationManager.Strings.homeDownloadingWaitingSummary(running, waiting),
            style = style,
            color = color,
            maxLines = 1
        )
        Text(
            LocalizationManager.Strings.homeQueueStatus(maxAtOnce),
            style = style,
            color = color,
            maxLines = 1
        )
        Text(
            LocalizationManager.Strings.homeSpeedLimitStatus(
                if (globalLimitBytes > 0) formatSpeed(
                    globalLimitBytes,
                    speedDisplayUnit
                ) else null
            ),
            style = style, color = color
        )
        Spacer(modifier = Modifier.weight(1f))
        Text(
            "v" + com.michelle.raouf.fetch_jet.core.update.APP_VERSION,
            style = style,
            color = color,
            maxLines = 1,
            softWrap = false
        )
    }
}

/** One header group in the list: Downloading / Waiting / Paused & failed / Completed. */
internal class TaskStateGroup(
    val key: String,
    val emoji: String,
    val title: String,
    val tasks: List<DownloadTask>,
    val color: @Composable () -> Color
)

internal fun taskStateGroups(tasks: List<DownloadTask>): List<TaskStateGroup> {
    val downloading = tasks.filter { SideFilter.DOWNLOADING.matches(it) }
    val waiting = tasks.filter { SideFilter.WAITING.matches(it) }
    val completed = tasks.filter { it.status == DownloadStatus.COMPLETED }
    val used = (downloading + waiting + completed).map { it.id }.toSet()
    // Paused, failed and anything idle.
    val stopped = tasks.filter { it.id !in used }
    return listOf(
        TaskStateGroup(
            "run",
            "⬇",
            LocalizationManager.Strings.homeGroupDownloading,
            downloading
        ) { MaterialTheme.colorScheme.primary },
        TaskStateGroup(
            "wait",
            "⏳",
            LocalizationManager.Strings.homeGroupWaiting,
            waiting
        ) { MaterialTheme.colorScheme.onSurfaceVariant },
        TaskStateGroup(
            "stop",
            "⏸",
            LocalizationManager.Strings.homeGroupPausedFailed,
            stopped
        ) { StatusPaused },
        TaskStateGroup(
            "done",
            "✓",
            LocalizationManager.Strings.homeGroupCompleted,
            completed
        ) { MaterialTheme.colorScheme.tertiary }
    ).filter { it.tasks.isNotEmpty() }
}

internal fun anyPausable(tasks: List<DownloadTask>): Boolean {
    val queue = com.michelle.raouf.fetch_jet.feature.queue_manager.QueueManagerRepository.getInstance()
    return tasks.any { queue.canPauseInBatch(it) }
}

internal fun anyResumable(tasks: List<DownloadTask>): Boolean {
    val queue = com.michelle.raouf.fetch_jet.feature.queue_manager.QueueManagerRepository.getInstance()
    return tasks.any { queue.canResumeInBatch(it) }
}

/** Above the list: Pause all · Resume all ········ Sort: Newest first ▾ */
@Composable
internal fun ListToolbar(
    tasks: List<DownloadTask>,
    sortOption: TaskSortOption,
    onPauseAll: () -> Unit,
    onResumeAll: () -> Unit,
    onSort: (TaskSortOption) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        OutlinedButton(
            onClick = onPauseAll,
            enabled = anyPausable(tasks),
            shape = RoundedCornerShape(10.dp),
            contentPadding = PaddingValues(horizontal = 12.dp),
            modifier = Modifier.height(34.dp)
        ) {
            Text(
                "⏸  ${LocalizationManager.Strings.homePauseAll}",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        OutlinedButton(
            onClick = onResumeAll,
            enabled = anyResumable(tasks),
            shape = RoundedCornerShape(10.dp),
            contentPadding = PaddingValues(horizontal = 12.dp),
            modifier = Modifier.height(34.dp)
        ) {
            Text(
                "⬇  ${LocalizationManager.Strings.homeResumeAll}",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        Spacer(Modifier.weight(1f))
        SortMenuButton(sortOption, onSort)
    }
}

@Composable
internal fun SortOptionItems(sortOption: TaskSortOption, onPick: (TaskSortOption) -> Unit) {
    TaskSortOption.entries.forEach { opt ->
        DropdownMenuItem(
            text = {
                Text(
                    (if (opt == sortOption) "✓  " else "     ") + opt.label,
                    fontSize = 13.sp
                )
            },
            onClick = { onPick(opt) }
        )
    }
}

@Composable
internal fun SortMenuButton(sortOption: TaskSortOption, onSort: (TaskSortOption) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        androidx.compose.material3.TextButton(
            onClick = { open = true },
            modifier = Modifier.height(34.dp),
            contentPadding = PaddingValues(horizontal = 10.dp)
        ) {
            Text(
                "${LocalizationManager.Strings.homeSortBy(sortOption.label)}  ▾",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            SortOptionItems(sortOption) { open = false; onSort(it) }
        }
    }
}

@Composable
internal fun SortMenuEntry(sortOption: TaskSortOption, onSort: (TaskSortOption) -> Unit) {
    var sortOpen by remember { mutableStateOf(false) }
    DropdownMenuItem(
        text = { Text("${LocalizationManager.Strings.homeSortBy(sortOption.label)}  " + if (sortOpen) "▴" else "▾") },
        onClick = { sortOpen = !sortOpen }
    )
    if (sortOpen) SortOptionItems(sortOption) { sortOpen = false; onSort(it) }
}

/** Shown instead of the toolbar while rows are checked: 3 selected · Select all ···· Delete  ✕ */
@Composable
internal fun SelectionBar(
    count: Int,
    allChecked: Boolean,
    onCheckAll: (Boolean) -> Unit,
    onClose: () -> Unit,
    onExport: (() -> Unit)? = null,
    onHide: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    onUnhide: (() -> Unit)? = null,
    onMerge: (() -> Unit)? = null
) {
    val s = LocalizationManager.Strings
    val shape = RoundedCornerShape(10.dp)
    val padding = PaddingValues(horizontal = 12.dp)
    val label: @Composable (String, Color) -> Unit = { text, color ->
        Text(text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = color, maxLines = 1, softWrap = false)
    }
    val actions: @Composable () -> Unit = {
        if (onExport != null) {
            OutlinedButton(onClick = onExport, shape = shape, contentPadding = padding, modifier = Modifier.height(34.dp)) {
                label(s.homeExport, Color.Unspecified)
            }
        }
        if (onHide != null) {
            OutlinedButton(onClick = onHide, shape = shape, contentPadding = padding, modifier = Modifier.height(34.dp)) {
                label(s.hiddenHide, Color.Unspecified)
            }
        }
        if (onMerge != null) {
            androidx.compose.material3.Button(onClick = onMerge, shape = shape, contentPadding = padding, modifier = Modifier.height(34.dp)) {
                label("⧉ ${s.mergeVideos}", MaterialTheme.colorScheme.onPrimary)
            }
        }
        if (onDelete != null) {
            androidx.compose.material3.Button(
                onClick = onDelete,
                shape = shape,
                contentPadding = padding,
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.height(34.dp)
            ) { label("🗑 ${s.delete}", MaterialTheme.colorScheme.onError) }
        }
        if (onUnhide != null) {
            androidx.compose.material3.Button(onClick = onUnhide, shape = shape, contentPadding = padding, modifier = Modifier.height(34.dp)) {
                label(s.hiddenUnhide, Color.Unspecified)
            }
        }
    }
    val head: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {
        IconButton(onClick = onClose, modifier = Modifier.size(34.dp)) { Text("✕", fontSize = 14.sp) }
        Text(
            s.homeSelectedCount(count),
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        androidx.compose.material3.TextButton(
            onClick = { onCheckAll(!allChecked) },
            modifier = Modifier.height(34.dp),
            contentPadding = PaddingValues(horizontal = 10.dp)
        ) { label(if (allChecked) s.selectNone else s.selectAll, Color.Unspecified) }
    }
    androidx.compose.foundation.layout.BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        if (maxWidth < 560.dp) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onClose, modifier = Modifier.size(34.dp)) { Text("✕", fontSize = 14.sp) }
                Text(s.homeSelectedCount(count), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                Row(
                    modifier = Modifier.weight(1f).horizontalScroll(androidx.compose.foundation.rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    androidx.compose.material3.TextButton(
                        onClick = { onCheckAll(!allChecked) },
                        modifier = Modifier.height(34.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp)
                    ) { label(if (allChecked) s.selectNone else s.selectAll, Color.Unspecified) }
                    actions()
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                head()
                actions()
            }
        }
    }
}
