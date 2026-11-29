package com.michelle.raouf.fetch_jet.presentation.dashboard

import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.core.filesystem.PathResolver
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.tbib.kmp_localization.LocalizationManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okio.Path.Companion.toPath

private const val MISSING_FILES_CHECK_MS = 3_000L

private val unicodeEscape = Regex("""(?:\\u|_u)([0-9a-fA-F]{4})""")

private fun savedPath(task: DownloadTask): String {
    val folder = task.destinationPath.trimEnd('/', '\\')
    val separator = if (folder.contains('\\')) "\\" else "/"
    return unicodeEscape.replace("$folder$separator${task.fileName}") {
        it.groupValues[1].toInt(16).toChar().toString()
    }.trim()
}

fun missingFileLine(): String = "⚠ " + LocalizationManager.Strings.fileMissingTitle

fun isSavedFileMissing(task: DownloadTask): Boolean {
    if (task.status != DownloadStatus.COMPLETED || task.hidden || task.fileName.isBlank()) return false
    return runCatching {
        val path = savedPath(task)
        if (task.engineType == EngineType.BITTORRENT || '.' !in task.fileName) !PathResolver().fileExists(path)
        else !AppFileSystem.exists(path.toPath())
    }.getOrDefault(false)
}

internal fun DashboardViewModel.observeMissingFiles() {
    scope.launch(Dispatchers.Default) {
        while (isActive) {
            val missing = queueRepository.allTasksFlow.value
                .filter { isSavedFileMissing(it) }
                .mapTo(mutableSetOf()) { it.id }
            _uiState.update { if (it.missingFiles == missing) it else it.copy(missingFiles = missing) }
            delay(MISSING_FILES_CHECK_MS)
        }
    }
}
