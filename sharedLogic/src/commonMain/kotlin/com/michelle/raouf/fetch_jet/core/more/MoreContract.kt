package com.michelle.raouf.fetch_jet.core.more

import com.michelle.raouf.fetch_jet.core.update.UpdateState

data class MoreUpdateUiState(
    val currentVersion: String,
    val supported: Boolean,
    val checking: Boolean,
    val availableVersion: String?,
    val message: String?,
    val isError: Boolean
)

fun UpdateState.toMoreUpdateUiState(): MoreUpdateUiState = MoreUpdateUiState(
    currentVersion = currentVersion,
    supported = supported,
    checking = checking,
    availableVersion = available?.version,
    message = message,
    isError = messageIsInstallError || messageIsError
)

data class MoreUiState(
    val update: MoreUpdateUiState,
    val siteUrl: String = MoreLinks.SITE,
    val communityLinks: List<MoreLink> = MoreLinks.community
)

sealed interface MoreUiEvent {
    data object CheckForUpdates : MoreUiEvent
    data object OpenUpdateDetails : MoreUiEvent
    data object OpenSettings : MoreUiEvent
    data object OpenBrowser : MoreUiEvent
    data object OpenHidden : MoreUiEvent
    data object ExportBackup : MoreUiEvent
    data object RestoreBackup : MoreUiEvent
    data object ShareApp : MoreUiEvent
    data class OpenUrl(val url: String) : MoreUiEvent
}
