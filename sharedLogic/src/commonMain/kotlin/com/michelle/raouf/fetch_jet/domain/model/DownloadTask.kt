package com.michelle.raouf.fetch_jet.domain.model

import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.tbib.kmp_localization.LocalizationManager

enum class RetainedSectionState {
    UNVERIFIED,
    VERIFIED,
    BOUNDED,
    TRIM_READY,
    MISSING_START
}

enum class DownloadStatus {
    IDLE,
    QUEUED,
    CONNECTING,
    DOWNLOADING,
    PAUSED,
    COMPLETED,
    ERROR
}

data class DownloadChunk(
    val chunkIndex: Int,
    val startByte: Long,
    val endByte: Long,
    val downloadedBytes: Long,
    val isCompleted: Boolean = false,
    /** A connection is writing this piece right now. */
    val isActive: Boolean = false,
    val speedBytesPerSec: Long = 0L,
    /** Why the piece is waiting ("HTTP 429"), null when fine. */
    val note: String? = null
)

data class TorrentFileEntry(
    val index: Int,
    val path: String,
    val size: Long,
    val isSelected: Boolean = true,
    val downloadedBytes: Long = 0L,
    val isCompleted: Boolean = false,
    val priority: Int = 0 // 0: Normal, 1: High, -1: Low
)

data class DownloadTask(
    val id: String,
    val url: String,
    val fileName: String,
    val destinationPath: String,
    val engineType: EngineType,
    val status: DownloadStatus = DownloadStatus.IDLE,
    val totalBytes: Long = 0L,
    val downloadedBytes: Long = 0L,
    val downloadSpeedBytesPerSec: Long = 0L,
    val uploadSpeedBytesPerSec: Long = 0L,
    val disableUpload: Boolean = false,
    val progress: Float = 0f,
    val chunks: List<DownloadChunk> = emptyList(),
    /** Connections the user asked for (0 = app setting / automatic). */
    val maxConnections: Int = 0,
    /** Connections actually used for this download. */
    val connections: Int = 0,
    val priority: Int = 0,
    val errorMessage: String? = null,
    val createdAtEpochMs: Long = 0L,
    val torrentFiles: List<TorrentFileEntry> = emptyList(),
    val webSeedUrls: List<String> = emptyList(),
    val maxDownloadSpeedBytesPerSec: Long = 0L,
    val maxUploadSpeedBytesPerSec: Long = 0L,
    val formatId: String? = null,
    val originalUrl: String? = null,
    /** A captured video-only stream's audio stream: both are fetched and merged by ffmpeg. */
    val pairedAudioUrl: String? = null,
    /** The link [url] came from by redirects: asked again when [url] stops working. */
    val sourceUrl: String? = null,
    val sourceCookie: String? = null,
    val subtitleTracks: List<SubtitleTrack> = emptyList(),
    val embedSubtitles: Boolean = false,
    val subtitleFormat: String = "srt",
    /** A finished video that came from another device as a plain file: its page link still offers subtitles. */
    val subtitlesFromPage: Boolean = false,
    /** Added with a playlist: its id and name, for one notice when the whole list is done. */
    val playlistId: String = "",
    val playlistTitle: String = "",
    /** Subtitle languages wanted for a playlist video whose tracks were not read yet (comma list). */
    val subtitleLanguages: String = "",
    val currentStepText: String? = null,
    val clipStart: String? = null,
    val clipEnd: String? = null,
    /** Clip mode chosen when the task was added: full-speed download + local cut (see enqueueTask). */
    val clipByCutting: Boolean = false,
    val approximateTotalBytes: Long = 0L,
    /**
     * Request headers the browser extension captured for this link (Cookie, Referer,
     * User-Agent). Sent with every HTTP request of the task so logged-in / hot-linked
     * downloads work exactly as they did in the browser.
     */
    val requestHeaders: Map<String, String> = emptyMap(),
    /**
     * Second progress line for the work after the download (merging video + audio, MP3
     * conversion, moving the file into place). null = no such step running.
     */
    val postProcessLabel: String? = null,
    /** 0..1, or -1 while the step runs but its length is unknown. */
    val postProcessProgress: Float = -1f,
    val postProcessStartedAtMs: Long = 0L,
    /** HTTP only: whether the server accepts byte ranges (null = not connected yet). */
    val serverSupportsResume: Boolean? = null,
    /** Start no earlier than this time (epoch ms); 0 = as soon as a slot is free. */
    val scheduledAtMs: Long = 0L,
    /**
     * Waiting in FetchJet's queue (not started yet): either for its scheduled time or for a free
     * slot (Settings -> downloads at the same time). Set by the queue, not stored.
     */
    val waitingInQueue: Boolean = false,
    /** 1-based place in the queue among the waiting downloads that are due; 0 = none. */
    val queuePosition: Int = 0,
    /** Optional checksum the user entered to verify the finished file ("sha256:..", "md5:..", or a
     *  bare hex string whose length picks the algorithm). Blank/null = no verification. */
    val expectedChecksum: String? = null,
    /** Result of the checksum check: true = matched, false = mismatch, null = not checked yet. */
    val checksumVerified: Boolean? = null,
    val scanResult: String? = null,
    val hidden: Boolean = false,
    val cutFromTaskId: String = "",
    val cutStartMs: Long = 0L,
    val cutEndMs: Long = 0L,
    val restartHttpFromZero: Boolean = false,
    val httpLinkUnavailable: Boolean = false,
    val retainedSection: RetainedSectionState? = null,
    val retainedSectionIdentity: String = "",
    val selectedClipFormat: String = "",
    val clipTimingDifferenceMs: Long = 0L,
    val modelBytes: Long = -1L,
    val modelRoot: String = "",
    val modelRelative: String = "",
    val modelBlob: String = "",
    val waitingForWifi: Boolean = false
) {
    val clipTimingNotice: String?
        get() = if (status == DownloadStatus.COMPLETED && engineType == EngineType.MEDIA_STREAM &&
            !clipByCutting && (!clipStart.isNullOrBlank() || !clipEnd.isNullOrBlank()) && clipTimingDifferenceMs in 1L..24L
        ) LocalizationManager.Strings.clipSavedTiming.replace("%1", clipTimingDifferenceMs.toString()) else null
}

const val STEP_PREPARING_FILE = "Preparing file"

fun DownloadTask.isPreparingFile(): Boolean =
    currentStepText == STEP_PREPARING_FILE &&
            (status == DownloadStatus.QUEUED || status == DownloadStatus.IDLE || status == DownloadStatus.CONNECTING)

fun DownloadTask.withoutStalePreparingStep(): DownloadTask =
    if (currentStepText == STEP_PREPARING_FILE && !isPreparingFile()) copy(currentStepText = null) else this

/**
 * Whether Pause keeps what was downloaded (true), throws it away so Resume starts from zero
 * (false), or is not known yet (null: an HTTP link before the first connection).
 */
fun DownloadTask.canResume(): Boolean? = when (engineType) {
    EngineType.BITTORRENT -> true
    // yt-dlp continues its .part files; a clip fetched as a section (ffmpeg) restarts.
    EngineType.MEDIA_STREAM -> clipByCutting || (clipStart.isNullOrBlank() && clipEnd.isNullOrBlank()) || serverSupportsResume == true
    // Needs "Accept-Ranges: bytes" and a known length, else the file is streamed again from 0.
    EngineType.HTTP_DIRECT -> serverSupportsResume
}

/** "Send to device": never a torrent; otherwise a finished download or one that keeps its bytes. */
fun DownloadTask.canSendToDevice(): Boolean =
    !hidden && engineType != EngineType.BITTORRENT &&
            (status == DownloadStatus.COMPLETED ||
                (canResume() != false && !url.startsWith("fjenc1:") &&
                    (engineType != EngineType.MEDIA_STREAM || clipByCutting || (clipStart.isNullOrBlank() && clipEnd.isNullOrBlank()))))

/** The finished file, or the bytes fetched so far, can travel and the other device continues. */
fun DownloadTask.canTransferToDevice(): Boolean =
    canSendToDevice() && (status == DownloadStatus.COMPLETED || canResume() == true)

/** Seconds left at the current speed, null when it cannot be estimated. */
fun DownloadTask.etaSeconds(): Long? {
    if (status != DownloadStatus.DOWNLOADING || postProcessLabel != null) return null
    if (currentStepText?.let {
            it.contains(
                "Merging",
                true
            ) || it.contains("Step 3 of 3")
        } == true) return null
    val speed = downloadSpeedBytesPerSec
    if (speed <= 0L) return null
    val section = engineType == EngineType.MEDIA_STREAM && canResume() == false
    val remaining = when {
        // A section has an estimated total, or a measured fraction of its requested time.
        section && totalBytes > downloadedBytes && totalBytes > 0L -> totalBytes - downloadedBytes
        section && totalBytes > 0L -> return null
        section -> if (progress in 0.02f..0.999f && downloadedBytes > 0L)
            (downloadedBytes * (1f - progress) / progress).toLong() else return null
        totalBytes > 0L -> (totalBytes - downloadedBytes).coerceAtLeast(0L)
        else -> return null
    }
    return if (section && remaining > 0L) (remaining - 1L) / speed + 1L
    else if (section) null else remaining / speed
}

fun DownloadTask.displayChunks(): List<DownloadChunk> {
    val running = status == DownloadStatus.DOWNLOADING || status == DownloadStatus.CONNECTING
    val sorted = chunks.sortedBy { it.startByte }
    return if (running) sorted else sorted.map { it.copy(isActive = false, speedBytesPerSec = 0L, note = null) }
}

fun DownloadTask.isPausableInBatch(nowMs: Long): Boolean =
    status == DownloadStatus.DOWNLOADING ||
        status == DownloadStatus.CONNECTING ||
        (status == DownloadStatus.QUEUED && scheduledAtMs <= nowMs)

fun DownloadTask.isResumableInBatch(nowMs: Long): Boolean {
    if (scheduledAtMs > nowMs) return false
    if (status == DownloadStatus.PAUSED) return retainedSection == null
    if (status == DownloadStatus.ERROR) {
        return DownloadErrorClassifier.classify(this)?.action == DownloadErrorAction.RETRY &&
            (downloadedBytes == 0L || canResume() == true)
    }
    return false
}
