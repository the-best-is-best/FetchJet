package com.michelle.raouf.fetch_jet.presentation.dashboard

import com.michelle.raouf.fetch_jet.domain.model.DownloadErrorClassifier
import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.michelle.raouf.fetch_jet.core.network.BrowserRecapture
import com.michelle.raouf.fetch_jet.feature.http_downloader.needsLinkRefresh
import com.tbib.kmp_localization.LocalizationManager
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okio.Path.Companion.toPath

internal fun DashboardViewModel.handleTaskEvent(event: DashboardUiEvent) {
    when (event) {
        is DashboardUiEvent.OnPauseClicked -> {

            scope.launch { queueRepository.pauseTask(event.taskId) }

        }

        is DashboardUiEvent.OnResumeClicked -> {

            scope.launch {
                val task = queueRepository.allTasksFlow.value.firstOrNull { it.id == event.taskId }
                if (task != null && queueRepository.mediaEngine.sectionRecovery(task) != null) {
                    return@launch
                }
                if (task != null && !task.hidden && task.needsLinkRefresh()) {
                    BrowserRecapture.cancel(task.id)
                    _uiState.update { it.copy(linkRefreshNeeded = task) }
                } else {
                    queueRepository.resumeTask(event.taskId)
                }
            }

        }

        is DashboardUiEvent.OnRecoverSectionClicked -> {

            scope.launch {
                queueRepository.mediaEngine.recoverSection(event.taskId, event.choice)
            }

        }

        is DashboardUiEvent.OnCancelClicked, is DashboardUiEvent.OnRemoveClicked -> {

            val taskId = when (event) {

                is DashboardUiEvent.OnCancelClicked -> event.taskId

                is DashboardUiEvent.OnRemoveClicked -> event.taskId

                else -> return

            }

            val extra = removalExtraCount(listOf(taskId))
            _uiState.update { it.copy(removeConfirmationTaskId = taskId, removeDerivedCount = extra) }

        }

        is DashboardUiEvent.OnExportLinksClicked -> exportLinks(event.taskIds)
        is DashboardUiEvent.OnRemoveSelectedClicked -> {
            if (event.taskIds.isNotEmpty()) {
                val extra = removalExtraCount(event.taskIds)
                _uiState.update { it.copy(removeConfirmationTaskIds = event.taskIds, removeDerivedCount = extra) }
            }
        }

        is DashboardUiEvent.OnConfirmRemoveClicked -> {

            val taskId = _uiState.value.removeConfirmationTaskId
            val taskIds = _uiState.value.removeConfirmationTaskIds

            if (taskId != null) {

                _uiState.update { it.copy(removeConfirmationTaskId = null, removeDerivedCount = 0) }

                scope.launch { queueRepository.removeTasksWithDerived(listOf(taskId), event.deleteFile) }

            }

            if (taskIds.isNotEmpty()) {
                _uiState.update { it.copy(removeConfirmationTaskIds = emptyList(), removeDerivedCount = 0) }
                scope.launch { queueRepository.removeTasksWithDerived(taskIds, event.deleteFile) }
            }

        }

        DashboardUiEvent.OnConfirmBrowserFallback -> {
            val url = _uiState.value.browserFallbackUrl
            _uiState.update { it.copy(browserFallbackUrl = null) }
            if (url != null) {
                com.michelle.raouf.fetch_jet.core.network.ExternalDownloadBridge.triggerFallback(
                    url
                )
            }
        }

        DashboardUiEvent.OnDismissBrowserFallback -> {
            _uiState.update { it.copy(browserFallbackUrl = null) }
        }

        DashboardUiEvent.OnConfirmCancelClicked -> {

            val taskId = _uiState.value.removeConfirmationTaskId

            if (taskId != null) {

                _uiState.update { it.copy(removeConfirmationTaskId = null) }

                scope.launch { queueRepository.removeTask(taskId, false) }

            }

        }

        DashboardUiEvent.OnResumeExistingDuplicateClicked -> {
            val duplicate = _uiState.value.duplicateTaskAlert
            if (duplicate != null) {
                scope.launch {
                    queueRepository.resumeTask(duplicate.id)
                    _uiState.update {
                        it.copy(
                            duplicateTaskAlert = null,
                            isAddDialogVisible = false,
                            addHidden = false,
                            inputUrl = "",
                            linkList = emptyList()
                        )
                    }
                }
            }
        }

        DashboardUiEvent.OnRestartDuplicateClicked -> {
            val duplicate = _uiState.value.duplicateTaskAlert
            if (duplicate != null) {
                scope.launch {
                    queueRepository.removeTask(duplicate.id, deleteFile = true)
                    _uiState.update { it.copy(duplicateTaskAlert = null) }
                    addDownload(forceOverwrite = true, skipDuplicateCheck = true)
                }
            }
        }

        DashboardUiEvent.OnDismissDuplicateDialog -> {
            _uiState.update { it.copy(duplicateTaskAlert = null) }
        }

        DashboardUiEvent.OnConfirmOverwriteClicked -> {
            val conflict = _uiState.value.fileConflictAlert
            _uiState.update { it.copy(fileConflictAlert = null) }
            val external = pendingExternalConflict
            pendingExternalConflict = null
            scope.launch {
                // The file is replaced: the old entry for it would show a stale download.
                if (conflict != null) {
                    queueRepository.allTasksFlow.value
                        .filter { it.fileName == conflict.fileName && it.destinationPath == conflict.destinationPath }
                        .forEach { queueRepository.removeTask(it.id, deleteFile = false) }
                }
                if (external != null) startExternalDirectly(external, forceOverwrite = true, overrideFileName = conflict?.fileName)
                else addDownload(forceOverwrite = true, skipDuplicateCheck = true)
            }
        }

        is DashboardUiEvent.OnSaveAsCopyClicked -> {
            val newName = event.newFileName
            _uiState.update { it.copy(fileConflictAlert = null) }
            pendingExternalConflict?.let { external ->
                pendingExternalConflict = null
                startExternalDirectly(external, overrideFileName = newName)
                return
            }
            addDownload(
                forceOverwrite = false,
                overrideFileName = newName,
                skipDuplicateCheck = true
            )
        }

        DashboardUiEvent.OnDismissFileConflictDialog -> {
            pendingExternalConflict = null
            _uiState.update { it.copy(fileConflictAlert = null) }
        }

        DashboardUiEvent.OnDismissCancelDialog, DashboardUiEvent.OnDismissRemoveDialog -> {

            _uiState.update {
                it.copy(
                    removeConfirmationTaskId = null,
                    removeConfirmationTaskIds = emptyList(),
                    removeDerivedCount = 0
                )
            }

        }

        is DashboardUiEvent.OnDownloadSpeedLimitChanged -> {

            _uiState.update { it.copy(selectedDownloadSpeedLimitBytes = event.limitBytesPerSec) }

        }

        is DashboardUiEvent.OnUploadSpeedLimitChanged -> {

            _uiState.update { it.copy(selectedUploadSpeedLimitBytes = event.limitBytesPerSec) }

        }

        DashboardUiEvent.OnPauseAllClicked -> queueRepository.pauseAll()
        DashboardUiEvent.OnResumeAllClicked -> queueRepository.resumeAll()
        is DashboardUiEvent.OnTaskTorrentFileSelectionToggled -> {

            queueRepository.updateTorrentFileSelection(

                event.taskId,

                event.fileIndex,

                event.isSelected

            )

        }

        is DashboardUiEvent.OnTaskTorrentFilePriorityChanged -> {

            queueRepository.updateTorrentFilePriority(

                event.taskId,

                event.fileIndex,

                event.priority

            )

        }

        is DashboardUiEvent.OnTaskPriorityChanged -> {

            queueRepository.setTaskPriority(event.taskId, event.priority)

        }

        else -> Unit
    }
}

@OptIn(kotlin.time.ExperimentalTime::class)
internal fun DashboardViewModel.exportLinks(taskIds: List<String>) {
    scope.launch {
        val wanted = taskIds.toSet()
        val links = queueRepository.allTasksFlow.value
            .filter { it.id in wanted }
            .map { it.originalUrl?.takeIf { url -> url.isNotBlank() } ?: it.url }
            .distinct()
        if (links.isEmpty()) return@launch
        val stamp = kotlin.time.Instant.fromEpochMilliseconds(
            com.michelle.raouf.fetch_jet.core.util.currentEpochMs() +
                    com.michelle.raouf.fetch_jet.core.util.localUtcOffsetMs()
        ).toString().take(16).replace('T', ' ').replace(':', '-')
        val dir = queueRepository.pathResolver.getDownloadsDirectory()
        val path = "$dir/FetchJet links $stamp.txt"
        runCatching {
            AppFileSystem.createDirectories(dir.toPath())
            AppFileSystem.write(path.toPath()) {
                writeUtf8(
                    links.joinToString(
                        "\n",
                        postfix = "\n"
                    )
                )
            }
        }.onSuccess {
            _uiEffect.emit(
                DashboardUiEffect.ShowToast(
                    LocalizationManager.Strings.sysSavedLinks(
                        links.size,
                        path
                    )
                )
            )
        }.onFailure { e ->
            _uiEffect.emit(
                DashboardUiEffect.ShowToast(
                    LocalizationManager.Strings.sysCouldNotSaveLinks(
                        DownloadErrorClassifier.inspectionMessage(e.message, LocalizationManager.Strings.sysErrorFallback)
                    )
                )
            )
        }
    }
}

internal fun DashboardViewModel.removalExtraCount(taskIds: List<String>): Int {
    com.michelle.raouf.fetch_jet.feature.audio_compress.AudioCopiesStore.load()
    return com.michelle.raouf.fetch_jet.feature.derived.DerivedItems.removalPlan(
        taskIds,
        queueRepository.allTasksFlow.value,
        com.michelle.raouf.fetch_jet.feature.audio_compress.AudioCopiesStore.counts.value
    ).extraCount
}

fun removeDerivedText(count: Int): String =
    if (count <= 0) "" else LocalizationManager.Strings.removeAlsoDerived.replace("{n}", count.toString())
