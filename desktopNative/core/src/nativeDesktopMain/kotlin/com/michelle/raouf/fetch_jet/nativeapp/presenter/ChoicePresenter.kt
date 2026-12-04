package com.michelle.raouf.fetch_jet.nativeapp.presenter

import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.michelle.raouf.fetch_jet.core.i18n.start.AppLanguage
import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.nativeapp.dto.BadgeToneCode
import com.michelle.raouf.fetch_jet.nativeapp.dto.ChoiceDialogDto
import com.michelle.raouf.fetch_jet.nativeapp.dto.ChoiceDialogKind
import com.michelle.raouf.fetch_jet.nativeapp.dto.LabeledLineDto
import com.michelle.raouf.fetch_jet.presentation.dashboard.DashboardUiEvent
import com.tbib.kmp_localization.LocalizationManager
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal fun Presenter.startChoices() {
    val source = vm.uiState.map { Triple(it.duplicateTaskAlert, it.fileConflictAlert, it.linkReplacementRestartName) }.distinctUntilChanged()
    val refresh = vm.uiState.map { it.linkRefreshNeeded }.distinctUntilChanged()
    scope.launch {
        val asks = combine(playerAsk, pdfAsk, libraryWaitFlow()) { player, pdf, wait -> Triple(player, pdf, wait) }
        combine(source, AppLanguage.current, mainSetupAsk, asks, refresh) { dialogs, _, setup, ask, link -> listOf(dialogs.first, dialogs.second, setup, ask.first, ask.second, ask.third, dialogs.third, link) }.collect { values ->
            val duplicate = values[0] as com.michelle.raouf.fetch_jet.domain.model.DownloadTask?
            val conflict = values[1] as com.michelle.raouf.fetch_jet.presentation.dashboard.FileConflictData?
            val setup = values[2] as com.michelle.raouf.fetch_jet.core.setup.MainDownloaderState?
            val player = values[3] as PlayerAsk?
            val pdf = values[4] as PdfAsk?
            val wait = values[5] as LibraryWaitView?
            val replacement = values[6] as String?
            val refreshTask = values[7] as com.michelle.raouf.fetch_jet.domain.model.DownloadTask?
            val strings = LocalizationManager.Strings
            val list = ArrayList<ChoiceDialogDto>(3)
            if (duplicate != null) {
                val name = duplicate.fileName.ifBlank { com.michelle.raouf.fetch_jet.feature.http_downloader.displayUrl(duplicate.url) }
                list += ChoiceDialogDto(
                    kind = ChoiceDialogKind.DUPLICATE.ordinal,
                    icon = "🔄",
                    title = strings.duplicateDialogTitle,
                    subtitle = strings.duplicateDialogSubtitle,
                    name = name,
                    nameRtl = startsRightToLeft(name),
                    badge = strings.duplicateDialogStatus(duplicate.status.name),
                    badgeTone = when (duplicate.status) {
                        DownloadStatus.COMPLETED -> BadgeToneCode.COMPLETED
                        DownloadStatus.DOWNLOADING, DownloadStatus.CONNECTING -> BadgeToneCode.RUNNING
                        DownloadStatus.PAUSED -> BadgeToneCode.PAUSED
                        DownloadStatus.ERROR -> BadgeToneCode.ERROR
                        else -> BadgeToneCode.OTHER
                    }.ordinal,
                    percent = if (duplicate.progress > 0f) "${(duplicate.progress * 100).toInt()}%" else "",
                    barShown = duplicate.progress > 0f && duplicate.status != DownloadStatus.COMPLETED,
                    progress = duplicate.progress.coerceIn(0f, 1f),
                    question = strings.duplicateDialogQuestion,
                    primaryIcon = "▶",
                    primaryLabel = strings.duplicateDialogResumeExisting,
                    secondaryIcon = "🔄",
                    secondaryLabel = strings.duplicateDialogRedownload,
                    cancelLabel = strings.cancel,
                )
            }
            if (conflict != null) {
                list += ChoiceDialogDto(
                    kind = ChoiceDialogKind.FILE_CONFLICT.ordinal,
                    icon = "⚠️",
                    danger = true,
                    title = strings.overwriteDialogTitle,
                    subtitle = strings.overwriteDialogSubtitle,
                    lines = listOf(
                        LabeledLineDto(strings.overwriteDialogFileNameLabel, conflict.fileName, strong = true),
                        LabeledLineDto(strings.overwriteDialogFolderLabel, conflict.destinationPath),
                        LabeledLineDto(strings.overwriteDialogNewCopyLabel, conflict.suggestedNewName, accent = true, strong = true),
                    ),
                    question = strings.overwriteDialogQuestion,
                    primaryIcon = "📝",
                    primaryLabel = strings.overwriteDialogSaveAsCopy(conflict.suggestedNewName),
                    secondaryIcon = "⚠️",
                    secondaryLabel = strings.overwriteDialogOverwriteExisting,
                    secondaryDanger = true,
                    cancelLabel = strings.cancel,
                )
            }
            if (replacement != null) list += ChoiceDialogDto(
                kind = ChoiceDialogKind.LINK_REPLACEMENT.ordinal,
                title = strings.replaceLinkRestartTitle,
                name = replacement,
                nameRtl = startsRightToLeft(replacement),
                question = strings.replaceLinkRestartMessage,
                primaryLabel = strings.replaceLinkRestart,
                cancelLabel = strings.cancel,
            )
            if (refreshTask != null) list += ChoiceDialogDto(
                kind = ChoiceDialogKind.LINK_REFRESH_NEEDED.ordinal,
                title = strings.refreshLinkNeededTitle,
                name = refreshTask.fileName,
                nameRtl = startsRightToLeft(refreshTask.fileName),
                question = strings.refreshLinkNeededMessage,
                primaryLabel = strings.replaceLinkOpenSource,
                cancelLabel = strings.cancel,
            )
            if (setup != null) list += mainDownloaderDialog(setup)
            if (player != null) list += playerAskDialog(player)
            if (pdf != null) list += pdfAskDialog(pdf)
            if (wait != null) list += libraryWaitDialog(wait)
            choices.publish(list)
        }
    }
}

internal fun Presenter.choicePrimary(kind: Int) {
    when (ChoiceDialogKind.entries.getOrNull(kind)) {
        ChoiceDialogKind.DUPLICATE -> vm.onEvent(DashboardUiEvent.OnResumeExistingDuplicateClicked)
        ChoiceDialogKind.FILE_CONFLICT -> vm.uiState.value.fileConflictAlert?.let {
            vm.onEvent(DashboardUiEvent.OnSaveAsCopyClicked(it.suggestedNewName))
        }

        ChoiceDialogKind.MAIN_DOWNLOADER -> mainSetupAccept()
        ChoiceDialogKind.PLAYER_LIBRARY -> playerAskDownload()
        ChoiceDialogKind.PDF_READER -> pdfAskDownload()
        ChoiceDialogKind.LIBRARY_DOWNLOAD -> libraryWaitRetry()
        ChoiceDialogKind.LINK_REPLACEMENT -> vm.onEvent(DashboardUiEvent.OnConfirmLinkReplacementRestart)
        ChoiceDialogKind.LINK_REFRESH_NEEDED -> vm.onEvent(DashboardUiEvent.OnConfirmLinkRefreshNeeded())
        ChoiceDialogKind.NONE, null -> Unit
    }
}

internal fun Presenter.choiceSecondary(kind: Int) {
    when (ChoiceDialogKind.entries.getOrNull(kind)) {
        ChoiceDialogKind.DUPLICATE -> vm.onEvent(DashboardUiEvent.OnRestartDuplicateClicked)
        ChoiceDialogKind.FILE_CONFLICT -> vm.onEvent(DashboardUiEvent.OnConfirmOverwriteClicked)
        ChoiceDialogKind.MAIN_DOWNLOADER -> Unit
        ChoiceDialogKind.PLAYER_LIBRARY -> playerAskSystem()
        ChoiceDialogKind.PDF_READER -> pdfAskSystem()
        ChoiceDialogKind.LIBRARY_DOWNLOAD -> libraryWaitOther()
        ChoiceDialogKind.LINK_REPLACEMENT -> Unit
        ChoiceDialogKind.LINK_REFRESH_NEEDED -> Unit
        ChoiceDialogKind.NONE, null -> Unit
    }
}

internal fun Presenter.choiceDismiss(kind: Int) {
    when (ChoiceDialogKind.entries.getOrNull(kind)) {
        ChoiceDialogKind.DUPLICATE -> vm.onEvent(DashboardUiEvent.OnDismissDuplicateDialog)
        ChoiceDialogKind.FILE_CONFLICT -> vm.onEvent(DashboardUiEvent.OnDismissFileConflictDialog)
        ChoiceDialogKind.MAIN_DOWNLOADER -> mainSetupDecline()
        ChoiceDialogKind.PLAYER_LIBRARY -> playerAsk.value = null
        ChoiceDialogKind.PDF_READER -> pdfAsk.value = null
        ChoiceDialogKind.LIBRARY_DOWNLOAD -> libraryWaitCancel()
        ChoiceDialogKind.LINK_REPLACEMENT -> vm.onEvent(DashboardUiEvent.OnDismissLinkReplacementRestart)
        ChoiceDialogKind.LINK_REFRESH_NEEDED -> vm.onEvent(DashboardUiEvent.OnDismissLinkRefreshNeeded)
        ChoiceDialogKind.NONE, null -> Unit
    }
}

internal fun Presenter.choiceCheck(kind: Int, checked: Boolean) {
    when (ChoiceDialogKind.entries.getOrNull(kind)) {
        ChoiceDialogKind.PLAYER_LIBRARY -> Unit
        else -> Unit
    }
}
