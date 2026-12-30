package com.michelle.raouf.fetch_jet.feature.queue_manager

import com.michelle.raouf.fetch_jet.core.filesystem.relocateAppPath
import com.michelle.raouf.fetch_jet.core.network.CapturedHeaders
import com.michelle.raouf.fetch_jet.core.security.Secrets
import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.michelle.raouf.fetch_jet.domain.model.RetainedSectionState
import com.michelle.raouf.fetch_jet.domain.model.SubtitleTrack
import com.michelle.raouf.fetch_jet.domain.model.TorrentFileEntry
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

@Serializable
internal data class PersistedTask(
    val id: String = "",
    val url: String = "",
    val fileName: String = "",
    val destinationPath: String = "",
    val engineType: String = EngineType.HTTP_DIRECT.name,
    val status: String = DownloadStatus.PAUSED.name,
    val totalBytes: Long = 0L,
    val approximateTotalBytes: Long = 0L,
    val downloadedBytes: Long = 0L,
    val progress: Float = 0f,
    val createdAtEpochMs: Long = 0L,
    val formatId: String = "",
    val originalUrl: String = "",
    val pairedAudioUrl: String = "",
    val clipStart: String = "",
    val clipEnd: String = "",
    val currentStepText: String = "",
    val errorMessage: String = "",
    val disableUpload: Boolean = false,
    val clipByCutting: Boolean = false,
    val serverSupportsResume: String = "",
    val maxDownloadSpeedBytesPerSec: Long = 0L,
    val maxUploadSpeedBytesPerSec: Long = 0L,
    val hdrCookie: String = "",
    val hdrReferer: String = "",
    val hdrUserAgent: String = "",
    val hdrExtra: String = "",
    val torrentFiles: String = "",
    val webSeeds: String = "",
    val scheduledAtMs: Long = 0L,
    val manualPause: Boolean = false,
    val policyPause: Boolean = false,
    val maxConnections: Int = 0,
    val expectedChecksum: String = "",
    val checksumVerified: String = "",
    val scanResult: String = "",
    val subtitles: String = "",
    val embedSubtitles: Boolean = false,
    val subtitleFormat: String = "",
    val priority: Int = 0,
    val playlistId: String = "",
    val playlistTitle: String = "",
    val subtitleLanguages: String = "",
    val subtitlesFromPage: Boolean = false,
    val cutFrom: String = "",
    val cutStartMs: Long = 0L,
    val cutEndMs: Long = 0L,
    val sourceUrl: String = "",
    val hdrSourceCookie: String = "",
    val restartHttpFromZero: Boolean = false,
    val retainedSection: String = "",
    val retainedSectionIdentity: String = "",
    val selectedClipFormat: String = "",
    val clipTimingDifferenceMs: Long = 0L,
    val modelBytes: Long = -1L,
    val modelRoot: String = "",
    val modelRelative: String = "",
    val modelBlob: String = ""
)

internal object TaskCache {
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
        encodeDefaults = true
    }

    fun encode(
        tasks: List<DownloadTask>, manual: Set<String> = emptySet(),
        previous: () -> Map<String, PersistedTask> = { emptyMap() },
        locked: Map<String, PersistedTask> = emptyMap(),
        onProtectionFailure: () -> Unit = {},
        onLockedHeadersRetained: (PersistedTask) -> Unit = {},
        policyPaused: Set<String> = emptySet(),
        protect: (String) -> String = ::sealed
    ): String {
        val old by lazy(previous)
        val records = tasks.map { task ->
            val prior = locked[task.id]
            var failed = false
            fun protectOrEmpty(value: String, onFailure: () -> Unit): String {
                if (value.isEmpty() || Secrets.isProtected(value)) return value
                return try {
                    protect(value).takeIf(Secrets::isProtected) ?: run {
                        onFailure()
                        ""
                    }
                } catch (_: Secrets.ProtectionUnavailable) {
                    onFailure()
                    ""
                }
            }
            val fresh = task.toPersisted { value -> protectOrEmpty(value) { failed = true } }
            if (failed) onProtectionFailure()
            val keep = if (failed) old[task.id] else prior
            val record = when {
                failed && keep != null -> {
                    // A legacy record may mix ciphertext and raw credentials. Never copy
                    // raw fields into the new cache just because a different field failed.
                    var lost = false
                    val safe = keep.mapProtectedFields { value -> protectOrEmpty(value) { lost = true } }
                    if (lost) safe.copy(status = DownloadStatus.ERROR.name, errorMessage = "Secure storage unavailable")
                    else safe
                }
                failed -> fresh.copy(status = DownloadStatus.ERROR.name, errorMessage = "Secure storage unavailable")
                prior != null && matchesStoredLink(prior.url, task.url, fresh.url) -> {
                    // Retain only fields that actually survived this save, not stale
                    // credentials already replaced by a newly confirmed value.
                    val retained = prior.copy(
                        hdrCookie = prior.hdrCookie.takeIf { fresh.hdrCookie.isEmpty() }.orEmpty(),
                        hdrExtra = prior.hdrExtra.takeIf { fresh.hdrExtra.isEmpty() }.orEmpty(),
                        hdrReferer = prior.hdrReferer.takeIf { fresh.hdrReferer.isEmpty() }.orEmpty(),
                        hdrSourceCookie = prior.hdrSourceCookie.takeIf {
                            fresh.hdrSourceCookie.isEmpty() &&
                                matchesStoredLink(prior.sourceUrl, task.sourceUrl.orEmpty(), fresh.sourceUrl)
                        }.orEmpty()
                    )
                    if (listOf(retained.hdrCookie, retained.hdrExtra, retained.hdrReferer, retained.hdrSourceCookie)
                            .any(String::isNotEmpty)) onLockedHeadersRetained(retained)
                    fresh.copy(
                        hdrCookie = fresh.hdrCookie.ifEmpty { retained.hdrCookie },
                        hdrExtra = fresh.hdrExtra.ifEmpty { retained.hdrExtra },
                        hdrReferer = fresh.hdrReferer.ifEmpty { retained.hdrReferer },
                        hdrSourceCookie = fresh.hdrSourceCookie.ifEmpty { retained.hdrSourceCookie }
                    )
                }
                else -> fresh
            }
            val isManualPause = task.id in manual && task.status == DownloadStatus.PAUSED
            val isPolicyPause = task.id in policyPaused &&
                (task.status == DownloadStatus.PAUSED || task.status == DownloadStatus.ERROR) &&
                task.id !in manual
            record.copy(manualPause = isManualPause, policyPause = isPolicyPause)
        }
        return json.encodeToString(ListSerializer(PersistedTask.serializer()), records)
    }

    // A legacy or malformed backup must not duplicate raw protected-field values.
    fun backupContent(previous: String, current: String): String {
        var broken = false
        val records = runCatching {
            val raw = json.parseToJsonElement(previous).jsonArray
            decode(previous) { broken = true }.also { if (it.size != raw.size) broken = true }
        }.getOrNull()
        return if (records != null && !broken && records.all { record ->
            record.mapProtectedFields { value -> value.takeIf { it.isEmpty() || Secrets.isProtected(it) }.orEmpty() } == record
        }) json.encodeToString(ListSerializer(PersistedTask.serializer()), records) else current
    }

    fun decode(text: String, onBroken: (Throwable) -> Unit = {}): List<PersistedTask> =
        json.parseToJsonElement(text).jsonArray.mapNotNull { element ->
            try {
                json.decodeFromJsonElement(PersistedTask.serializer(), element)
                    .takeIf { it.id.isNotBlank() }
            } catch (e: Throwable) {
                onBroken(e)
                null
            }
        }
}

// Keep the previous record's identity/metadata; migrate or clear only the fields
// that are encrypted by toPersisted. Subtitle metadata is not a URL.
private fun PersistedTask.mapProtectedFields(transform: (String) -> String) = copy(
    url = transform(url),
    originalUrl = transform(originalUrl),
    pairedAudioUrl = transform(pairedAudioUrl),
    hdrCookie = transform(hdrCookie),
    hdrReferer = transform(hdrReferer),
    hdrExtra = transform(hdrExtra),
    sourceUrl = transform(sourceUrl),
    hdrSourceCookie = transform(hdrSourceCookie),
    webSeeds = webSeeds.split(' ').filter(String::isNotBlank).map(transform)
        .filter(String::isNotBlank).joinToString(" "),
    subtitles = subtitles.split('\u0002').mapNotNull { entry ->
        val fields = entry.split('\u0001')
        if (fields.size != 6) null
        else (fields.take(5) + transform(fields[5])).joinToString("\u0001")
    }.joinToString("\u0002")
)

// Ciphertext can vary after restart even when the underlying link is the same.
private fun matchesStoredLink(stored: String, clear: String, resealed: String): Boolean =
    stored == resealed || Secrets.reveal(stored) == clear

internal fun PersistedTask.lockedHeaders(): PersistedTask? {
    fun locked(text: String) = text.takeIf { Secrets.isProtected(it) && Secrets.reveal(it) == null }.orEmpty()
    val fields = PersistedTask(id = id, url = url, sourceUrl = sourceUrl, hdrCookie = locked(hdrCookie), hdrReferer = locked(hdrReferer),
        hdrSourceCookie = locked(hdrSourceCookie), hdrExtra = locked(hdrExtra))
    return fields.takeIf { listOf(it.hdrCookie, it.hdrReferer, it.hdrExtra, it.hdrSourceCookie).any(String::isNotEmpty) }
}

internal fun DownloadTask.toPersisted(sealed: (String) -> String = ::sealed) = PersistedTask(
    id = id,
    url = sealed(url),
    modelBytes = modelBytes, modelRoot = modelRoot, modelRelative = modelRelative, modelBlob = modelBlob,
    fileName = fileName,
    destinationPath = destinationPath,
    engineType = engineType.name,
    status = status.name,
    totalBytes = totalBytes,
    approximateTotalBytes = approximateTotalBytes,
    downloadedBytes = downloadedBytes,
    progress = progress,
    createdAtEpochMs = createdAtEpochMs,
    formatId = formatId.orEmpty(),
    originalUrl = sealed(originalUrl.orEmpty()),
    pairedAudioUrl = sealed(pairedAudioUrl.orEmpty()),
    clipStart = clipStart.orEmpty(),
    clipEnd = clipEnd.orEmpty(),
    currentStepText = currentStepText.orEmpty(),
    errorMessage = errorMessage.orEmpty(),
    disableUpload = disableUpload,
    clipByCutting = clipByCutting,
    serverSupportsResume = serverSupportsResume?.toString().orEmpty(),
    maxDownloadSpeedBytesPerSec = maxDownloadSpeedBytesPerSec,
    maxUploadSpeedBytesPerSec = maxUploadSpeedBytesPerSec,
    hdrCookie = sealed(requestHeaders["Cookie"].orEmpty()),
    hdrReferer = sealed(requestHeaders["Referer"].orEmpty()),
    hdrUserAgent = requestHeaders["User-Agent"].orEmpty(),
    hdrExtra = sealed(encodeCaptured(requestHeaders)),
    torrentFiles = torrentFiles.joinToString(";") {
        "${it.index}:${if (it.isSelected) 1 else 0}:${it.priority}"
    },
    webSeeds = webSeedUrls.joinToString(" ") { sealed(it) },
    scheduledAtMs = scheduledAtMs,
    maxConnections = maxConnections,
    expectedChecksum = expectedChecksum.orEmpty(),
    checksumVerified = checksumVerified?.toString().orEmpty(),
    scanResult = scanResult.orEmpty(),
    subtitles = subtitleTracks.joinToString("\u0002") { t ->
        listOf(
            t.langCode, t.langName, t.ext,
            if (t.isAuto) "1" else "0", if (t.isSelected) "1" else "0", sealed(t.url)
        ).joinToString("\u0001")
    },
    embedSubtitles = embedSubtitles,
    subtitleFormat = if (subtitleFormat == "srt") "" else subtitleFormat,
    priority = priority,
    playlistId = playlistId,
    playlistTitle = playlistTitle,
    subtitleLanguages = subtitleLanguages,
    subtitlesFromPage = subtitlesFromPage,
    cutFrom = cutFromTaskId,
    cutStartMs = cutStartMs,
    cutEndMs = cutEndMs,
    sourceUrl = sealed(sourceUrl.orEmpty()),
    hdrSourceCookie = sealed(sourceCookie.orEmpty()),
    restartHttpFromZero = restartHttpFromZero,
    retainedSection = retainedSection?.name.orEmpty(),
    retainedSectionIdentity = retainedSectionIdentity,
    selectedClipFormat = selectedClipFormat,
    clipTimingDifferenceMs = clipTimingDifferenceMs
)

internal fun PersistedTask.toTask(
    defaultDestination: String,
    forceStatus: DownloadStatus? = null
): DownloadTask {
    val engine = runCatching { EngineType.valueOf(engineType) }.getOrDefault(EngineType.HTTP_DIRECT)
    val stored = runCatching { DownloadStatus.valueOf(status) }.getOrDefault(DownloadStatus.PAUSED)
    val restoredStatus = forceStatus ?: when (stored) {
        DownloadStatus.DOWNLOADING, DownloadStatus.CONNECTING -> DownloadStatus.PAUSED
        else -> stored
    }
    return DownloadTask(
        id = id,
        modelBytes = modelBytes, modelRoot = relocateAppPath(modelRoot), modelRelative = modelRelative, modelBlob = modelBlob,
        url = Secrets.reveal(url) ?: url,
        fileName = fileName,
        destinationPath = relocateAppPath(destinationPath.ifBlank { defaultDestination }),
        engineType = engine,
        status = restoredStatus,
        totalBytes = totalBytes,
        approximateTotalBytes = approximateTotalBytes,
        downloadedBytes = downloadedBytes,
        progress = progress,
        createdAtEpochMs = createdAtEpochMs,
        formatId = formatId.ifBlank { null },
        originalUrl = (Secrets.reveal(originalUrl) ?: originalUrl).ifBlank { null },
        pairedAudioUrl = (Secrets.reveal(pairedAudioUrl) ?: pairedAudioUrl).ifBlank { null },
        clipStart = clipStart.ifBlank { null },
        clipEnd = clipEnd.ifBlank { null },
        clipByCutting = clipByCutting,
        serverSupportsResume = serverSupportsResume.toBooleanStrictOrNull(),
        currentStepText = currentStepText.ifBlank { null },
        errorMessage = errorMessage.ifBlank { null }
            ?.takeIf { restoredStatus == DownloadStatus.ERROR },
        disableUpload = disableUpload,
        maxDownloadSpeedBytesPerSec = maxDownloadSpeedBytesPerSec,
        maxUploadSpeedBytesPerSec = maxUploadSpeedBytesPerSec,
        requestHeaders = buildMap {
            Secrets.reveal(hdrCookie)?.ifBlank { null }?.let { put("Cookie", it) }
            Secrets.reveal(hdrReferer)?.ifBlank { null }?.let { put("Referer", it) }
            hdrUserAgent.ifBlank { null }?.let { put("User-Agent", it) }
            Secrets.reveal(hdrExtra)?.ifBlank { null }?.let { putAll(decodeCaptured(it)) }
        },
        torrentFiles = torrentFiles.ifBlank { null }?.split(';')?.mapNotNull { entry ->
            val f = entry.split(':')
            val index = f.getOrNull(0)?.toIntOrNull() ?: return@mapNotNull null
            TorrentFileEntry(
                index = index,
                path = "",
                size = 0L,
                isSelected = f.getOrNull(1) != "0",
                priority = f.getOrNull(2)?.toIntOrNull() ?: 0
            )
        } ?: emptyList(),
        webSeedUrls = webSeeds.split(' ').filter { it.isNotBlank() }.map { Secrets.reveal(it) ?: it },
        scheduledAtMs = scheduledAtMs,
        maxConnections = maxConnections,
        expectedChecksum = expectedChecksum.ifBlank { null },
        checksumVerified = checksumVerified.toBooleanStrictOrNull(),
        scanResult = scanResult.ifBlank { null },
        subtitleTracks = subtitles.ifBlank { null }?.split('\u0002')?.mapNotNull { entry ->
            val f = entry.split('\u0001')
            val code = f.getOrNull(0)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val url = f.getOrNull(5).orEmpty()
            SubtitleTrack(
                langCode = code,
                langName = f.getOrNull(1).orEmpty().ifBlank { code },
                ext = f.getOrNull(2).orEmpty(),
                url = Secrets.reveal(url) ?: url,
                isAuto = f.getOrNull(3) == "1",
                isSelected = f.getOrNull(4) != "0"
            )
        } ?: emptyList(),
        embedSubtitles = embedSubtitles,
        subtitleFormat = subtitleFormat.ifBlank { "srt" },
        priority = priority,
        playlistId = playlistId,
        playlistTitle = playlistTitle,
        subtitleLanguages = subtitleLanguages,
        subtitlesFromPage = subtitlesFromPage,
        cutFromTaskId = cutFrom,
        cutStartMs = cutStartMs,
        cutEndMs = cutEndMs,
        restartHttpFromZero = restartHttpFromZero,
        sourceUrl = (Secrets.reveal(sourceUrl) ?: sourceUrl).ifBlank { null },
        sourceCookie = Secrets.reveal(hdrSourceCookie)?.ifBlank { null },
        retainedSectionIdentity = retainedSectionIdentity,
        selectedClipFormat = selectedClipFormat,
        clipTimingDifferenceMs = clipTimingDifferenceMs,
        retainedSection = retainedSection.ifBlank { null }?.let { name ->
            runCatching { RetainedSectionState.valueOf(name) }.getOrNull()
        }
    )
}

// Links (signed tokens, session ids) and cookies are stored encrypted. The cache is written
// every second: encrypt each value once, not on every write.
private val sealedValues = MutableStateFlow<Map<String, String>>(emptyMap())

private val capturedSerializer = MapSerializer(String.serializer(), String.serializer())

private fun encodeCaptured(headers: Map<String, String>): String {
    val scope = headers[CapturedHeaders.SCOPE] ?: return ""
    val names = scope.substringAfter('|').split(',').toSet() + CapturedHeaders.SCOPE
    return Json.encodeToString(capturedSerializer, headers.filterKeys { it in names })
}

private fun decodeCaptured(text: String): Map<String, String> =
    runCatching { Json.decodeFromString(capturedSerializer, text) }.getOrDefault(emptyMap())

private fun sealed(value: String): String {
    if (value.isEmpty()) return ""
    return sealedValues.value[value] ?: Secrets.protect(value).also { protected ->
        if (protected != value && protected.isNotEmpty()) sealedValues.update { cached ->
            if (cached.size >= 2000) mapOf(value to protected) else cached + (value to protected)
        }
    }
}
