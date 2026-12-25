package com.michelle.raouf.fetch_jet.feature.row_menu

import com.michelle.raouf.fetch_jet.core.i18n.data_provider.AppLocalization
import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.domain.model.DownloadErrorClassifier
import com.michelle.raouf.fetch_jet.domain.model.DownloadErrorAction
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.canSendToDevice
import com.michelle.raouf.fetch_jet.feature.archive_extract.ArchiveTasks
import com.michelle.raouf.fetch_jet.feature.audio_compress.AudioCompress
import com.michelle.raouf.fetch_jet.feature.audio_extract.AudioExtract
import com.michelle.raouf.fetch_jet.feature.http_downloader.canReplaceHttpLink
import com.michelle.raouf.fetch_jet.feature.http_downloader.replacementSourcePage
import com.michelle.raouf.fetch_jet.core.network.BrowserRecapture
import com.michelle.raouf.fetch_jet.feature.media_extractor.canAddSubtitles
import com.michelle.raouf.fetch_jet.feature.video_cut.VideoCut

enum class RowMenuSection { OPEN, MEDIA, DOWNLOAD, MANAGE }

enum class RowMenuEntry(val danger: Boolean = false, val dividerBefore: Boolean = false) {
    OPEN,
    OPEN_FOLDER,
    PAUSE,
    RESUME,
    EXTRACT,
    COMPRESS,
    CUT,
    EXTRACT_AUDIO,
    SUBTITLES,
    SEND_TO_DEVICE,
    COPY_LINK,
    SELECT,
    DETAILS,
    UNHIDE,
    DELETE(danger = true),
    REPLACE_LINK,
    OPEN_SOURCE,
    REFRESH_LINK,
    CANCEL_LINK_REFRESH,
}

val RowMenuEntry.section: RowMenuSection
    get() = when (this) {
        RowMenuEntry.OPEN, RowMenuEntry.OPEN_FOLDER, RowMenuEntry.DETAILS -> RowMenuSection.OPEN
        RowMenuEntry.EXTRACT, RowMenuEntry.COMPRESS, RowMenuEntry.CUT, RowMenuEntry.EXTRACT_AUDIO,
        RowMenuEntry.SUBTITLES -> RowMenuSection.MEDIA
        RowMenuEntry.PAUSE, RowMenuEntry.RESUME, RowMenuEntry.SEND_TO_DEVICE, RowMenuEntry.COPY_LINK,
        RowMenuEntry.REPLACE_LINK, RowMenuEntry.OPEN_SOURCE, RowMenuEntry.REFRESH_LINK,
        RowMenuEntry.CANCEL_LINK_REFRESH -> RowMenuSection.DOWNLOAD
        RowMenuEntry.SELECT, RowMenuEntry.UNHIDE, RowMenuEntry.DELETE -> RowMenuSection.MANAGE
    }

class RowMenuOptions(
    val canSend: Boolean = true,
    val canCompress: Boolean = true,
    val canCut: Boolean = true,
    val canExtractAudio: Boolean = true,
    val selectEntry: Boolean = false,
)

object RowMenu {
    private val PAUSABLE = setOf(DownloadStatus.QUEUED, DownloadStatus.CONNECTING, DownloadStatus.DOWNLOADING)

    fun entries(task: DownloadTask, options: RowMenuOptions = RowMenuOptions()): List<RowMenuEntry> =
        grouped(task, options).sortedBy { it.section.ordinal }

    fun startsSection(entries: List<RowMenuEntry>, index: Int): Boolean =
        index > 0 && entries[index].section != entries[index - 1].section

    private fun grouped(task: DownloadTask, options: RowMenuOptions): List<RowMenuEntry> = buildList {
        val done = task.status == DownloadStatus.COMPLETED
        val busy = task.postProcessLabel != null
        if (task.hidden) {
            if (done && !busy) add(RowMenuEntry.OPEN)
            if (task.status in PAUSABLE && !busy) add(RowMenuEntry.PAUSE)
            if (DownloadErrorClassifier.canResumeFromRow(task)) add(RowMenuEntry.RESUME)
            if (options.selectEntry) add(RowMenuEntry.SELECT)
            add(RowMenuEntry.DETAILS)
            add(RowMenuEntry.UNHIDE)
            add(RowMenuEntry.DELETE)
            return@buildList
        }
        if (done && !busy) add(RowMenuEntry.OPEN)
        if (task.destinationPath.isNotBlank()) add(RowMenuEntry.OPEN_FOLDER)
        if (task.status in PAUSABLE && !busy) add(RowMenuEntry.PAUSE)
        if (DownloadErrorClassifier.canResumeFromRow(task)) add(RowMenuEntry.RESUME)
        if (task.canReplaceHttpLink() && DownloadErrorClassifier.classify(task)?.action != DownloadErrorAction.NONE) {
            if (BrowserRecapture.active()?.taskId == task.id) add(RowMenuEntry.CANCEL_LINK_REFRESH)
            else add(RowMenuEntry.REFRESH_LINK)
            add(RowMenuEntry.REPLACE_LINK)
            if (task.replacementSourcePage() != null) add(RowMenuEntry.OPEN_SOURCE)
        }
        if (done && ArchiveTasks.canExtract(task)) add(RowMenuEntry.EXTRACT)
        if (options.canCompress && !busy && AudioCompress.canCompress(task)) add(RowMenuEntry.COMPRESS)
        if (options.canCut && VideoCut.canCut(task)) add(RowMenuEntry.CUT)
        if (options.canExtractAudio && AudioExtract.canExtract(task)) add(RowMenuEntry.EXTRACT_AUDIO)
        if (!busy && task.canAddSubtitles()) add(RowMenuEntry.SUBTITLES)
        if (options.canSend && task.canSendToDevice()) add(RowMenuEntry.SEND_TO_DEVICE)
        if (task.url.isNotBlank()) add(RowMenuEntry.COPY_LINK)
        if (options.selectEntry) add(RowMenuEntry.SELECT)
        add(RowMenuEntry.DETAILS)
        add(RowMenuEntry.DELETE)
    }

    fun label(entry: RowMenuEntry, s: AppLocalization, task: DownloadTask): String =
        if (entry == RowMenuEntry.CUT && VideoCut.isAudio(task)) s.audioCutTitle else label(entry, s)

    fun label(entry: RowMenuEntry, s: AppLocalization): String = when (entry) {
        RowMenuEntry.OPEN -> s.rowMenuOpen
        RowMenuEntry.OPEN_FOLDER -> s.rowMenuOpenFolder
        RowMenuEntry.PAUSE -> s.rowMenuPause
        RowMenuEntry.RESUME -> s.rowMenuResume
        RowMenuEntry.EXTRACT -> s.rowMenuExtract
        RowMenuEntry.COMPRESS -> s.rowMenuCompress
        RowMenuEntry.CUT -> s.videoCutTitle
        RowMenuEntry.EXTRACT_AUDIO -> s.audioExtractTitle
        RowMenuEntry.SUBTITLES -> s.subtitlesAddButton
        RowMenuEntry.SEND_TO_DEVICE -> s.rowMenuSendToDevice
        RowMenuEntry.COPY_LINK -> s.rowMenuCopyLink
        RowMenuEntry.REPLACE_LINK -> s.replaceLinkFromClipboard
        RowMenuEntry.OPEN_SOURCE -> s.replaceLinkOpenSource
        RowMenuEntry.REFRESH_LINK -> s.refreshLink
        RowMenuEntry.CANCEL_LINK_REFRESH -> s.refreshLinkCancel
        RowMenuEntry.SELECT -> s.rowMenuSelect
        RowMenuEntry.DETAILS -> s.rowMenuDetails
        RowMenuEntry.UNHIDE -> s.hiddenUnhide
        RowMenuEntry.DELETE -> s.rowMenuDelete
    }
}
