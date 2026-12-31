package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.SubtitleTrack
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.update
import okio.Path
import okio.Path.Companion.toPath

internal suspend fun MediaStreamDownloader.resolveMediaFileName(
    initialTask: DownloadTask,
    effectiveUrl: String
): String {
    val resolvedTitle = if (isCccRecordingId(initialTask.formatId)) null else try {
        if (isYouTubeUrl(effectiveUrl)) fetchYouTubeTitle(effectiveUrl) else fetchGenericMediaTitle(
            effectiveUrl
        )
    } catch (_: Exception) {
        null
    }
    val mediaTitle = resolvedTitle ?: extractMediaTitle(effectiveUrl)
    val isInvalidExtension = initialTask.fileName.matches(
        Regex(
            """.*\.(php|asp|aspx|jsp|html|htm|cgi|do|action)$""",
            RegexOption.IGNORE_CASE
        )
    )
    // An HLS / DASH playlist (.m3u8 / .mpd, e.g. captured by the browser extension on Udemy)
    // is downloaded and merged into one video: the file must not keep the playlist's name.
    val isPlaylistName =
        initialTask.fileName.matches(Regex(""".*\.(m3u8|mpd)$""", RegexOption.IGNORE_CASE))
    val rawFileName = when {
        initialTask.fileName.isNotBlank() && isPlaylistName ->
            initialTask.fileName.replace(
                Regex("""\.(m3u8|mpd)$""", RegexOption.IGNORE_CASE),
                ".mp4"
            )

        initialTask.fileName.isNotBlank() && !isInvalidExtension -> initialTask.fileName
        else -> "$mediaTitle.mp4"
    }
    val clean = pathResolver.sanitizeFileName(rawFileName)
    val selected = initialTask.selectedClipFormat.takeIf { it in clipVideoFormats } ?: "mp4"
    val named = if (initialTask.selectedClipFormat in clipVideoFormats && clean.substringAfterLast('.', "").lowercase() in clipVideoFormats)
        clean.substringBeforeLast('.') + "." + selected else withMediaExtension(clean, selected)
    if (named == clean) return named
    // The format was added here, after any "file exists" question: never take another file's name.
    var free = named
    var n = 1
    while (AppFileSystem.exists("${initialTask.destinationPath}/$free".toPath())) {
        free = "${named.substringBeforeLast('.')} (${n++}).${named.substringAfterLast('.')}"
    }
    return free
}

internal suspend fun MediaStreamDownloader.downloadWithOwnHls(
    taskId: String,
    initialTask: DownloadTask,
    downloadSourceUrl: String,
    cacheDir: String,
    cacheTargetPath: Path
): Boolean {
    var step = "Downloading parts…"
    val joined = HlsDownloader.download(
        resumeTask = true,
        audioUrl = initialTask.pairedAudioUrl,
        onVerifiedPart = {
            updateTaskState(taskId) { it.copy(serverSupportsResume = true) }
        },
        onStep = { step = it },
        client = client,
        playlistUrl = downloadSourceUrl,
        headers = HlsDownloader.headersFor(initialTask.url, downloadSourceUrl, initialTask.requestHeaders),
        workDir = cacheDir,
        outputFile = cacheTargetPath.toString(),
        parallel = initialTask.maxConnections.takeIf { it > 0 }
            ?: com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings.connections.value.takeIf { it > 0 }
            ?: 16,
        isCancelled = { tasksState.value[taskId]?.status == DownloadStatus.PAUSED },
        onPieces = { pieces, workers ->
            updateTaskState(taskId) {
                if (it.status == DownloadStatus.PAUSED) it
                else it.copy(chunks = pieces, connections = workers)
            }
        },
        onProgress = { fraction, got, est, speed ->
            updateTaskState(taskId) {
                if (it.status == DownloadStatus.PAUSED) it
                else it.copy(
                    status = DownloadStatus.DOWNLOADING,
                    progress = fraction.coerceIn(0f, 0.99f),
                    downloadedBytes = got,
                    totalBytes = est,
                    approximateTotalBytes = est,
                    downloadSpeedBytesPerSec = speed,
                    currentStepText = step
                )
            }
        },
        onPostProcess = { label, fraction ->
            reportPostProcess(
                taskId,
                label,
                fraction
            )
        },
        clipStartSec = initialTask.clipStart?.takeIf { it.isNotBlank() }
            ?.let { parseTimeToSecondsOrNull(it) },
        clipEndSec = initialTask.clipEnd?.takeIf { it.isNotBlank() }
            ?.let { parseTimeToSecondsOrNull(it) },
        onClipOffset = { offset -> hlsClipOffsetsMs.update { it + (taskId to (offset * 1000.0).toLong()) } }
    )
    if (joined && isClipTask(initialTask) && !initialTask.clipByCutting) {
        updateTaskState(taskId) { it.copy(serverSupportsResume = false) }
    }
    return joined
}

internal fun sectionSizeSeed(size: Long, duration: Double, start: String?, end: String?): Long {
    if (size <= 0 || !duration.isFinite() || duration <= 0) return 0
    val from = if (start.isNullOrBlank()) 0.0 else parseTimeToSecondsOrNull(start) ?: return 0
    val to = if (end.isNullOrBlank()) duration else parseTimeToSecondsOrNull(end) ?: return 0
    if (from !in 0.0..duration || to !in from..duration || to - from >= duration) return 0
    return (size * ((to - from) / duration)).toLong()
}

internal class ClipSizeEstimate(seed: Long) {
    data class Sample(val progress: Float, val bytes: Long, val total: Long)

    private var current = Sample(0f, 0L, seed.coerceAtLeast(0L))
    private var clockProgress = 0f
    private var observations = 0
    private var lastUpdate = 0f

    fun observe(time: Float, bytes: Long, reportedTotal: Long = 0L): Sample {
        val previous = current
        val previousClock = clockProgress
        if (time.isFinite() && time in clockProgress..1f) clockProgress = time
        val got = maxOf(previous.bytes, bytes)
        var total = previous.total.takeIf { it > 0L } ?: reportedTotal.takeIf { it > got } ?: 0L
        if (clockProgress > previousClock && bytes > previous.bytes) {
            observations++
            if (observations >= 3 && clockProgress >= 0.15f && clockProgress - lastUpdate >= 0.05f - 1e-6f) {
                val projected = got / clockProgress.toDouble()
                total = if (total == 0L) projected.toLong() else {
                    val change = (projected - total) * 0.2
                    val limit = total * 0.05
                    (total + change.coerceIn(-limit, limit)).toLong()
                }
                lastUpdate = clockProgress
            }
        }
        if (total > 0L && got >= total && clockProgress == 0f) total = 0L
        else if (total > 0L && got > total) total = got
        // Without a real timestamp, use a valid size estimate; after it is exceeded,
        // progress is unknown rather than nearly complete.
        val progress = if (clockProgress > 0f) clockProgress
        else if (total > got && got > 0L) (got.toDouble() / total).toFloat().coerceIn(0f, 0.98f)
        else 0f
        return Sample(progress, got, total).also { current = it }
    }
}

internal suspend fun MediaStreamDownloader.downloadWithYtDlp(
    taskId: String,
    initialTask: DownloadTask,
    downloadSourceUrl: String,
    cacheDir: String,
    fileName: String,
    isClipping: Boolean,
    currentLimit: Long,
    streams: MultiStreamProgress
): Boolean {
    val estimate = if (isClipping) ClipSizeEstimate(initialTask.approximateTotalBytes) else null
    return downloadMediaWithPlatformTool(
        url = downloadSourceUrl,
        destinationDir = cacheDir,
        fileName = fileName,
        formatId = initialTask.formatId,
        clipStart = initialTask.clipStart,
        clipEnd = initialTask.clipEnd,
        clipByCutting = initialTask.clipByCutting,
        speedLimitBytesPerSec = currentLimit,
        speedLimitProvider = { speedLimitProvider(taskId) },
        requestHeaders = initialTask.requestHeaders,
        onProgress = { progress, downloadedBytes, reportedTotalBytes, speedBytesPerSec, stepText ->
            if (tasksState.value[taskId]?.status != DownloadStatus.PAUSED) {
                val sample = estimate?.observe(progress, downloadedBytes, reportedTotalBytes)
                val combined = if (isClipping) null
                else streams.update(
                    progress,
                    downloadedBytes,
                    reportedTotalBytes,
                    stepText
                )
                updateTaskState(taskId) {
                    if (it.status == DownloadStatus.PAUSED) it
                    else if (combined != null) {
                        // Video + audio counted together: bar == downloaded / total.
                        it.copy(
                            status = DownloadStatus.DOWNLOADING,
                            progress = combined.fraction,
                            downloadedBytes = combined.downloaded,
                            totalBytes = combined.total,
                            approximateTotalBytes = if (combined.totalIsEstimate) combined.total else 0L,
                            downloadSpeedBytesPerSec = if (speedBytesPerSec > 0L) speedBytesPerSec else it.downloadSpeedBytesPerSec,
                            currentStepText = stepText ?: it.currentStepText
                        )
                    } else if (sample != null) {
                        it.copy(
                            status = DownloadStatus.DOWNLOADING,
                            progress = sample.progress.coerceAtMost(0.99f),
                            downloadedBytes = sample.bytes,
                            totalBytes = sample.total,
                            approximateTotalBytes = sample.total,
                            downloadSpeedBytesPerSec = if (speedBytesPerSec > 0L) speedBytesPerSec else it.downloadSpeedBytesPerSec,
                            currentStepText = stepText ?: it.currentStepText
                        )
                    } else {
                        val newTotal = when {
                            it.totalBytes > 0L -> it.totalBytes
                            reportedTotalBytes > 0L -> reportedTotalBytes
                            else -> 0L
                        }

                        val finalProgress = if (progress > 0f) progress
                        else if (newTotal > 0L && downloadedBytes > 0L) {
                            (downloadedBytes.toFloat() / newTotal.toFloat()).coerceIn(
                                0f,
                                0.99f
                            )
                        } else it.progress

                        it.copy(
                            status = DownloadStatus.DOWNLOADING,
                            progress = finalProgress,
                            downloadedBytes = if (downloadedBytes > 0) downloadedBytes else it.downloadedBytes,
                            totalBytes = newTotal,
                            downloadSpeedBytesPerSec = if (speedBytesPerSec > 0L) speedBytesPerSec else it.downloadSpeedBytesPerSec,
                            currentStepText = stepText ?: it.currentStepText
                        )
                    }
                }
            }
        },
        onPostProcess = { label, fraction ->
            reportPostProcess(
                taskId,
                label,
                fraction
            )
        }
    )
}

internal fun findFinishedFileInCache(
    cacheDir: String,
    cacheTargetPath: Path,
    fileName: String
): Path? {
    val baseName = fileName.substringBeforeLast(".")
    val searchPrefix = baseName.take(15)
    var foundCachePath: Path? = null
    if (AppFileSystem.exists(cacheTargetPath)) {
        foundCachePath = cacheTargetPath
    } else {
        try {
            val list = AppFileSystem.list(cacheDir.toPath())
            foundCachePath = list.firstOrNull {
                val n = it.name
                !n.endsWith(".part") && !n.endsWith(".ytdl") && !n.endsWith(".temp") &&
                        !Regex("""\.f\d+\.\w+$""").containsMatchIn(n) &&
                        (n == fileName || n.startsWith(baseName) || n.startsWith(
                            searchPrefix
                        ) || baseName.startsWith(n.substringBeforeLast(".")))
            } ?: list.filter {
                val n = it.name.lowercase()
                !n.endsWith(".part") && !n.endsWith(".ytdl") && !n.endsWith(".temp") &&
                        n.substringAfterLast('.') in listOf(
                            "mp4", "mkv", "webm", "m4a", "mp3", "opus", "ogg", "flac", "wav", "aac", "mka"
                        )
            }.maxByOrNull {
                try {
                    AppFileSystem.metadata(it).lastModifiedAtMillis ?: 0L
                } catch (_: Exception) {
                    0L
                }
            }
        } catch (_: Exception) {
        }
    }
    return foundCachePath
}

internal suspend fun MediaStreamDownloader.moveFinishedFileIntoPlace(
    taskId: String,
    initialTask: DownloadTask,
    foundCachePath: Path?,
    finalTargetPath: Path,
    cacheDir: String,
    timingDifferenceMs: Long = 0L
): Boolean {
    var downloadedRealFile = false
    if (foundCachePath != null && AppFileSystem.exists(foundCachePath)) {
        val completedSize = try {
            AppFileSystem.metadata(foundCachePath).size ?: 0L
        } catch (_: Exception) {
            0L
        }
        if (completedSize > 1024L) {
            try {
                finalTargetPath.parent?.let { AppFileSystem.createDirectories(it) }
            } catch (_: Exception) {
            }
            val actualFinalPath = com.michelle.raouf.fetch_jet.feature.hidden.retargetFinal(
                tasksState.value[taskId]?.destinationPath,
                "${initialTask.destinationPath}/${foundCachePath.name}".toPath()
            )
            try {
                actualFinalPath.parent?.let { AppFileSystem.createDirectories(it) }
            } catch (_: Exception) {
            }
            val savedPath = moveIntoPlace(taskId, foundCachePath, actualFinalPath)
            deleteRecursively(cacheDir.toPath())
            updateTaskState(taskId) {
                it.copy(
                    fileName = savedPath.name,
                    status = DownloadStatus.COMPLETED,
                    progress = 1.0f,
                    downloadedBytes = completedSize,
                    totalBytes = completedSize,
                    approximateTotalBytes = 0L,
                    downloadSpeedBytesPerSec = 0L,
                    currentStepText = "Completed",
                    retainedSection = null,
                    retainedSectionIdentity = "",
                    clipTimingDifferenceMs = timingDifferenceMs
                )
            }
            downloadedRealFile = true
        }
    }
    return downloadedRealFile
}

internal suspend fun MediaStreamDownloader.fetchSubtitleAnswer(
    track: SubtitleTrack,
    requestHeaders: Map<String, String>
): SubtitleAnswer {
    val response = client.get(track.url) {
        header(HttpHeaders.UserAgent, desktopUserAgent)
        requestHeaders.forEach { (k, v) ->
            if (k.isNotBlank() && v.isNotBlank()) header(k, v)
        }
    }
    return when {
        response.status.value == 429 -> SubtitleAnswer.TooManyRequests
        response.status.isSuccess() -> SubtitleAnswer.Text(response.bodyAsText())
        else -> SubtitleAnswer.Failed
    }
}

internal suspend fun MediaStreamDownloader.fetchSubtitlesInto(
    tracks: List<SubtitleTrack>,
    tempDir: Path,
    requestHeaders: Map<String, String>,
    format: String = "srt",
    onTrackDone: (Int) -> Unit = {}
): SubtitleFetchResult {
    try {
        AppFileSystem.createDirectories(tempDir)
    } catch (_: Exception) {
    }
    return fetchSubtitleFiles(
        tracks = tracks,
        tempDir = tempDir,
        fetch = { fetchSubtitleAnswer(it, requestHeaders) },
        convert = { from, to -> runLocalFfmpeg(listOf("-y", "-i", from.toString(), to.toString())) },
        format = format,
        onTrackDone = onTrackDone
    )
}

/**
 * After the video is on disk: fetches the selected subtitle tracks one at a time, then muxes them
 * into the video (embed) or writes them next to it as `name.<lang>.srt`. Best-effort: any failure
 * leaves the video untouched. The task keeps only the tracks that reached the file.
 */
internal suspend fun MediaStreamDownloader.processSubtitles(
    taskId: String,
    initialTask: DownloadTask
) {
    val tracks = initialTask.subtitleTracks.filter { it.isSelected }.ifEmpty {
        tracksForWantedLanguages(taskId, initialTask)
    }
    if (tracks.isEmpty()) return
    val task = tasksState.value[taskId] ?: return
    val destDir = task.destinationPath
    val videoName = task.fileName
    if (videoName.isBlank()) return
    val videoPath = "$destDir/$videoName".toPath()
    if (!AppFileSystem.exists(videoPath)) return

    reportPostProcess(taskId, "Subtitles", -1f)
    val tempDir = subtitleTempDir(destDir, taskId)
    try {
        val result = fetchSubtitlesInto(tracks, tempDir, initialTask.requestHeaders, if (initialTask.embedSubtitles) "srt" else initialTask.subtitleFormat)
        if (result.files.isNotEmpty()) {
            val embedded = initialTask.embedSubtitles && embedSubtitleFiles(videoPath, result.files, tempDir)
            val reached = if (embedded) result.files.map { it.first } else placeSubtitleFilesBeside(videoPath, result.files)
            val kept = reached.map { it.langCode to it.isAuto }.toSet()
            updateTaskState(taskId) { t ->
                t.copy(
                    embedSubtitles = embedded,
                    subtitleTracks = t.subtitleTracks.filter { (it.langCode to it.isAuto) in kept }
                )
            }
        } else {
            updateTaskState(taskId) { it.copy(subtitleTracks = emptyList()) }
        }
    } catch (e: CancellationException) {
        deleteRecursively(tempDir)
        throw e
    } catch (_: Exception) {
    }
    deleteRecursively(tempDir)
    reportPostProcess(taskId, "Subtitles", POST_PROCESS_CLEAR)
}

/**
 * A playlist video queued before its tracks were read: reads them now and keeps the wanted
 * languages it has. A video without them gets none, without an error.
 */
private suspend fun MediaStreamDownloader.tracksForWantedLanguages(taskId: String, task: DownloadTask): List<SubtitleTrack> {
    val wanted = subtitleLanguageList(task.subtitleLanguages)
    if (wanted.isEmpty()) return emptyList()
    val page = task.originalUrl?.takeIf { it.isNotBlank() } ?: task.url
    val tracks = try {
        inspectMediaQualities(page, task.requestHeaders)
        subtitlesFoundFor(page).forLanguages(wanted)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyList()
    }
    updateTaskState(taskId) { it.copy(subtitleTracks = tracks, subtitleLanguages = "") }
    return tracks
}

class SubtitleAddResult(
    val added: List<SubtitleTrack>,
    val refused: List<SubtitleTrack>,
    val failed: List<SubtitleTrack>,
    val embedded: Boolean,
)

/** Adds subtitle tracks to a finished video: into the file when the task embeds them, else next to it. */
suspend fun MediaStreamDownloader.addSubtitlesToFinished(
    task: DownloadTask,
    tracks: List<SubtitleTrack>,
    onTrackDone: (Int) -> Unit = {}
): SubtitleAddResult {
    val videoPath = "${task.destinationPath.trimEnd('/', '\\')}/${task.fileName}".toPath()
    if (tracks.isEmpty() || !AppFileSystem.exists(videoPath)) return SubtitleAddResult(emptyList(), emptyList(), tracks, false)
    val tempDir = subtitleTempDir(task.destinationPath, "${task.id}_add")
    try {
        val result = fetchSubtitlesInto(tracks, tempDir, task.requestHeaders, if (task.embedSubtitles) "srt" else task.subtitleFormat, onTrackDone)
        if (result.files.isEmpty()) return SubtitleAddResult(emptyList(), result.refused, result.failed, task.embedSubtitles)
        result.files.forEach { (_, file) -> SubtitleShift.shiftFile(file, task) }
        val embedded = task.embedSubtitles && embedSubtitleFiles(videoPath, result.files, tempDir)
        val added = if (embedded) result.files.map { it.first } else placeSubtitleFilesBeside(videoPath, result.files)
        val notPlaced = result.files.map { it.first }.filter { it !in added }
        return SubtitleAddResult(added, result.refused, result.failed + notPlaced, embedded)
    } finally {
        deleteRecursively(tempDir)
    }
}

internal suspend fun MediaStreamDownloader.downloadWithHttpFallback(
    taskId: String,
    initialTask: DownloadTask,
    effectiveUrl: String,
    cacheDir: String,
    cacheTargetPath: Path,
    finalTargetPath: Path
): Boolean {
    var downloadedRealFile = false
    if (isYouTubeUrl(effectiveUrl) && isMediaExtractorToolInstalled()) {
        throw Exception("Failed to download YouTube media. Verify the URL or select a different quality.")
    }

    val isDirectVideo =
        initialTask.url.contains("googlevideo.com") || initialTask.url.contains("fbcdn.net") || initialTask.url.contains(
            "video-downloads"
        ) || initialTask.url.endsWith(".mp4") || initialTask.url.endsWith(".webm") || initialTask.url.contains(
            "manifest"
        ) || initialTask.url.contains("m3u8") || initialTask.url.contains("videoplayback")

    val finalTargetPath = com.michelle.raouf.fetch_jet.feature.hidden.retargetDir(tasksState.value[taskId]?.destinationPath, finalTargetPath)
    val directStreamUrl = if (isDirectVideo) {
        initialTask.url
    } else if (isYouTubeUrl(effectiveUrl)) {
        resolveAnyValidYouTubeStream(effectiveUrl)
    } else {
        client.prepareGet(effectiveUrl) {
            header(HttpHeaders.UserAgent, desktopUserAgent)
            header(
                HttpHeaders.Accept,
                "text/html,application/xhtml+xml,application/xml;q=0.9,video/*,*/*;q=0.8"
            )
        }.execute { response ->
            if (response.status.isSuccess()) {
                val contentType = response.headers[HttpHeaders.ContentType] ?: ""
                if (contentType.contains("video") || contentType.contains("octet-stream")) {
                    downloadStreamToPath(taskId, response, cacheTargetPath)
                    try {
                        finalTargetPath.parent?.let { AppFileSystem.createDirectories(it) }
                    } catch (_: Exception) {
                    }
                    if (AppFileSystem.exists(finalTargetPath)) {
                        AppFileSystem.delete(finalTargetPath)
                    }
                    AppFileSystem.copy(cacheTargetPath, finalTargetPath)
                    deleteRecursively(cacheDir.toPath())
                    downloadedRealFile = true
                    null
                } else {
                    val htmlBody = response.bodyAsText()
                    extractHighQualityVideoUrl(effectiveUrl, htmlBody)
                }
            } else null
        }
    }

    if (!downloadedRealFile && !directStreamUrl.isNullOrBlank()) {
        try {
            client.prepareGet(directStreamUrl) {
                header(
                    HttpHeaders.UserAgent,
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
                )
                header(HttpHeaders.Accept, "*/*")
                header("Sec-Fetch-Mode", "navigate")
                if (directStreamUrl.contains("googlevideo.com")) {
                    header("Referer", "https://www.youtube.com/")
                    header("Origin", "https://www.youtube.com")
                } else if (directStreamUrl.contains("fbcdn.net") || directStreamUrl.contains(
                        "facebook.com"
                    )
                ) {
                    header("Referer", "https://www.facebook.com/")
                    header("Origin", "https://www.facebook.com")
                }
            }.execute { videoResponse ->
                if (videoResponse.status.isSuccess()) {
                    downloadStreamToPath(taskId, videoResponse, cacheTargetPath)
                    try {
                        finalTargetPath.parent?.let { AppFileSystem.createDirectories(it) }
                    } catch (_: Exception) {
                    }
                    if (AppFileSystem.exists(finalTargetPath)) {
                        AppFileSystem.delete(finalTargetPath)
                    }
                    AppFileSystem.copy(cacheTargetPath, finalTargetPath)
                    deleteRecursively(cacheDir.toPath())
                    downloadedRealFile = true
                } else {
                    throw Exception("HTTP Error: ${videoResponse.status.value}")
                }
            }
        } catch (innerE: CancellationException) {
            throw innerE
        } catch (innerE: Exception) {
            throw Exception("Failed to fetch stream: ${innerE.message}")
        }
    }
    return downloadedRealFile
}
