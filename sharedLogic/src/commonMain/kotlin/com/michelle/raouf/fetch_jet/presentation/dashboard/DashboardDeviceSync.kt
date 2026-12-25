package com.michelle.raouf.fetch_jet.presentation.dashboard

import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.michelle.raouf.fetch_jet.core.notification.SystemNotice
import com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings
import com.michelle.raouf.fetch_jet.feature.device_sync.SendState
import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.michelle.raouf.fetch_jet.domain.model.MediaQualityEntry
import com.michelle.raouf.fetch_jet.domain.model.STEP_PREPARING_FILE
import com.michelle.raouf.fetch_jet.domain.model.canSendToDevice
import com.michelle.raouf.fetch_jet.domain.model.canTransferToDevice
import com.michelle.raouf.fetch_jet.domain.model.SubtitleTrack
import com.michelle.raouf.fetch_jet.feature.device_sync.SOURCE_ENGINE_MEDIA
import com.michelle.raouf.fetch_jet.feature.device_sync.SubtitleTrackWire
import com.michelle.raouf.fetch_jet.feature.device_sync.syncJson
import com.michelle.raouf.fetch_jet.feature.media_extractor.subtitleLanguageList
import com.michelle.raouf.fetch_jet.feature.media_extractor.subtitleSideFiles
import com.michelle.raouf.fetch_jet.feature.device_sync.wantedSubtitleLanguages
import com.michelle.raouf.fetch_jet.feature.device_sync.SendMode
import com.michelle.raouf.fetch_jet.feature.device_sync.SendPayload
import com.michelle.raouf.fetch_jet.feature.device_sync.SendRequest
import com.michelle.raouf.fetch_jet.feature.queue_manager.nowEpochMs
import com.tbib.kmp_localization.LocalizationManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okio.Path.Companion.toPath
import com.michelle.raouf.fetch_jet.feature.http_downloader.exportRanges

/**
 * ViewModel glue for "Send a download to another device" (ROADMAP-1.3.0 item 4). The transport is
 * in [com.michelle.raouf.fetch_jet.feature.device_sync]; here we start it, mirror its flows into the
 * UI state, add a received download to the queue (continuing from the sent bytes when present), and
 * drive the Share sheet / pairing / send events.
 */

internal fun DashboardViewModel.initDeviceSync() {
    removeEmptyReceiveFolders()
    deviceSync.setVisible(BehaviorSettings.visibleToDevices.value)
    deviceSync.start()
    scope.launch {
        BehaviorSettings.visibleToDevices.collect { deviceSync.setVisible(it) }
    }
    scope.launch {
        uiState.map { it.deviceShareTaskId != null }.distinctUntilChanged().collect { deviceSync.setActive(it) }
    }
    scope.launch {
        deviceSync.discovered.collect { list ->
            _uiState.update { it.copy(discoveredDevices = list) }
        }
    }
    scope.launch {
        deviceSync.paired.collect { list ->
            _uiState.update { it.copy(pairedDevices = list) }
        }
    }
    scope.launch {
        deviceSync.blocked.collect { list ->
            _uiState.update { it.copy(blockedDevices = list) }
        }
    }
    scope.launch {
        deviceSync.pairing.collect { state ->
            _uiState.update { it.copy(devicePairing = state) }
        }
    }
    scope.launch {
        deviceSync.sending.collect { state ->
            _uiState.update { it.copy(deviceSending = state) }
        }
    }
    scope.launch {
        deviceSync.receiving.collect { state ->
            _uiState.update { it.copy(deviceReceiving = state) }
        }
    }
}

/** A download arrived from another device. Add it here; continue from the sent bytes if any. */
fun DashboardViewModel.onDeviceReceive(
    payload: SendPayload,
    receivedFiles: List<String>
) {
    val sideNames = payload.sideFiles.toSet()
    val sideFiles = receivedFiles.filter { it.toPath().name in sideNames }
    val localPartialFiles = receivedFiles - sideFiles.toSet()
    scope.launch {
        val engine = runCatching { EngineType.valueOf(payload.engineType) }
            .getOrDefault(EngineType.HTTP_DIRECT)
        // Media is re-resolved from its page; a direct link downloads the URL itself.
        val url = if (engine == EngineType.MEDIA_STREAM && payload.originalUrl.isNotBlank())
            payload.originalUrl else payload.url
        val headers = mutableMapOf<String, String>().apply {
            if (payload.cookie.isNotBlank()) put("Cookie", payload.cookie)
            if (payload.referer.isNotBlank()) put("Referer", payload.referer)
            if (payload.userAgent.isNotBlank()) put("User-Agent", payload.userAgent)
        }
        val transfer = localPartialFiles.isNotEmpty() && engine != EngineType.BITTORRENT
        val fromMedia = transfer && engine == EngineType.HTTP_DIRECT &&
                payload.sourceEngine == SOURCE_ENGINE_MEDIA && payload.originalUrl.isNotBlank()
        val pendingMedia = engine == EngineType.MEDIA_STREAM && payload.subtitleTracks.isNotEmpty()
        // Hold a transfer QUEUED for a moment so we can drop the received parts into its scratch
        // folder before the engine starts; it then resumes from them instead of refetching.
        val scheduledAt = if (transfer) nowEpochMs() + 4000 else 0L
        // Media: the same format as on the sender, so the received pieces belong to that stream.
        val quality = if (engine == EngineType.MEDIA_STREAM && payload.formatId.isNotBlank()) listOf(
            MediaQualityEntry(
                index = 0,
                qualityLabel = "",
                directUrl = url,
                format = payload.fileName.substringAfterLast('.', ""),
                formatId = payload.formatId,
                originalUrl = payload.originalUrl.ifBlank { url }
            )
        ) else emptyList()
        val result = queueRepository.enqueueTask(
            url = url,
            customFileName = payload.fileName.takeIf { it.isNotBlank() }
                ?.let { queueRepository.pathResolver.sanitizeFileName(it) },
            mediaQualities = quality,
            forcedEngineType = engine,
            clipStart = payload.clipStart.takeIf { it.isNotBlank() },
            clipEnd = payload.clipEnd.takeIf { it.isNotBlank() },
            clipByCutting = payload.clipByCutting,
            requestHeaders = headers,
            scheduledAtMs = scheduledAt,
            initialStepText = STEP_PREPARING_FILE,
            displayTotalBytes = payload.totalBytes,
            displayDownloadedBytes = if (transfer) payload.downloadedBytes else 0L,
            keepExistingFiles = true,
            subtitleTracks = if (fromMedia) payload.subtitleTracks.map {
                SubtitleTrack(it.langCode, it.langName.ifBlank { it.langCode }, it.ext, "", it.isAuto, true)
            } else emptyList(),
            embedSubtitles = (fromMedia || pendingMedia) && payload.embedSubtitles,
            subtitleFormat = if (fromMedia || pendingMedia) payload.subtitleFormat.ifBlank { "srt" } else "srt",
            subtitleLanguages = if (pendingMedia) payload.wantedSubtitleLanguages() else "",
            subtitlesFromPage = fromMedia,
            pageUrl = payload.originalUrl
        )
        val task = result.getOrNull()
        if (task != null && sideFiles.isNotEmpty()) {
            placeReceivedSideFiles(task, sideFiles, payload.fileName)
        }
        if (task != null && transfer) {
            placeReceivedParts(task.id, localPartialFiles, payload.fileName, task.fileName)
        }
        val fromName = payload.fromDeviceName.ifBlank { payload.fromDeviceId }
        val message = LocalizationManager.Strings.sysDeviceReceived.replace("{name}", fromName)
        _uiEffect.tryEmit(DashboardUiEffect.ShowToast(message))
        SystemNotice.show("device-recv-${task?.id ?: nowEpochMs()}", message, payload.fileName)
    }
}

/** Empty `recv-<ts>` folders that older versions left after a link-only receive. */
private fun DashboardViewModel.removeEmptyReceiveFolders() {
    val root = "${queueRepository.pathResolver.getSettingsDirectory()}/device-sync-tmp".toPath()
    runCatching {
        AppFileSystem.listOrNull(root)
            ?.filter { it.name.startsWith("recv-") && AppFileSystem.listOrNull(it)?.isEmpty() == true }
            ?.forEach { AppFileSystem.delete(it) }
    }
}

/** Move the received `.partN` / `.chunks` files into the new task's scratch dir so it resumes. */
private fun DashboardViewModel.placeReceivedParts(
    taskId: String,
    files: List<String>,
    sentName: String,
    localName: String
) {
    val destDir = "${queueRepository.pathResolver.getDownloadTempDirectory(taskId, queueRepository.allTasksFlow.value.firstOrNull { it.id == taskId }?.destinationPath)}/task_$taskId"
    runCatching { AppFileSystem.createDirectories(destDir.toPath()) }
    for (path in files) {
        val src = path.toPath()
        val name = renamedPart(src.name, sentName, localName)
        val dst = "$destDir/$name".toPath()
        runCatching {
            if (AppFileSystem.exists(dst)) AppFileSystem.delete(dst)
            // Same volume (both under the app temp dir) → atomic rename; else copy.
            runCatching { AppFileSystem.atomicMove(src, dst) }
                .onFailure {
                    AppFileSystem.copy(src, dst)
                    runCatching { AppFileSystem.delete(src) }
                }
        }
    }
    // The now-empty `recv-<ts>` staging folders would otherwise pile up in the settings dir.
    files.mapNotNull { it.toPath().parent }.distinct().forEach { recv ->
        runCatching { AppFileSystem.deleteRecursively(recv) }
    }
}

/** Subtitle files that came with a finished video go next to it, named after the video's local name. */
private fun DashboardViewModel.placeReceivedSideFiles(task: DownloadTask, files: List<String>, sentName: String) {
    val dir = task.destinationPath.trimEnd('/', '\\')
    runCatching { AppFileSystem.createDirectories(dir.toPath()) }
    val sentBase = sentName.substringBeforeLast('.', sentName)
    val localBase = task.fileName.substringBeforeLast('.', task.fileName)
    for (path in files) {
        val src = path.toPath()
        val name = if (src.name.startsWith("$sentBase.")) localBase + src.name.removePrefix(sentBase) else src.name
        val dst = "$dir/$name".toPath()
        runCatching {
            if (AppFileSystem.exists(dst)) AppFileSystem.delete(dst)
            AppFileSystem.copy(src, dst)
            runCatching { AppFileSystem.delete(src) }
        }
    }
}

/** `<sent name>.part0` ->`<local name>.part0` when the receiver saved under a free name. */
internal fun renamedPart(name: String, sentName: String, localName: String): String =
    if (sentName.isNotEmpty() && localName.isNotEmpty() && sentName != localName && name.startsWith(sentName))
        localName + name.removePrefix(sentName) else name

internal fun DashboardViewModel.handleDeviceSyncEvent(event: DashboardUiEvent) {
    when (event) {
        is DashboardUiEvent.OnShareTaskClicked ->
            _uiState.update {
                it.copy(
                    deviceShareTaskId = event.taskId,
                    deviceShareCanDelete = com.michelle.raouf.fetch_jet.feature.derived.DerivedItems.count(
                        event.taskId, queueRepository.allTasksFlow.value,
                        com.michelle.raouf.fetch_jet.feature.audio_compress.AudioCopiesStore.counts.value
                    ) == 0,
                    deviceSending = null
                )
            }

        DashboardUiEvent.OnDismissShareSheet -> {
            deviceSync.cancelSend()
            _uiState.update { it.copy(deviceShareTaskId = null) }
        }

        is DashboardUiEvent.OnSendToDeviceClicked -> startDeviceSend(event)

        DashboardUiEvent.OnConfirmPairingClicked -> {
            val offer = _uiState.value.devicePairing is com.michelle.raouf.fetch_jet.feature.device_sync.PairingState.Offer
            deviceSync.confirmPairing()
            if (offer) return
            // Send only if the pairing was really stored. One try: while the other user is still
            // reading the code, the send itself waits ("pending"); a refusal there is final, and
            // retrying would only replace its message with "not paired".
            pendingDeviceSend?.let { req ->
                pendingDeviceSend = null
                if (deviceSync.paired.value.any { it.id == req.deviceId }) {
                    scope.launch { sendWithRetry(req, tries = 1) }
                }
            }
        }

        DashboardUiEvent.OnCancelPairingClicked -> {
            val offer = _uiState.value.devicePairing is com.michelle.raouf.fetch_jet.feature.device_sync.PairingState.Offer
            deviceSync.cancelPairing()
            if (!offer) pendingDeviceSend = null
            _uiState.update { it.copy(devicePairing = null) }
        }

        is DashboardUiEvent.OnUnpairDeviceClicked -> deviceSync.unpair(event.deviceId)

        DashboardUiEvent.OnBlockPairingClicked -> {
            deviceSync.blockPairing()
            pendingDeviceSend = null
            _uiState.update { it.copy(devicePairing = null) }
        }

        is DashboardUiEvent.OnUnblockDeviceClicked -> deviceSync.unblock(event.deviceId)

        DashboardUiEvent.OnDismissReceiveClicked -> {
            deviceSync.clearReceiving()
            _uiState.update { it.copy(deviceReceiving = null) }
        }

        is DashboardUiEvent.OnManualConnectClicked -> {
            val ip = event.ip.trim()
            if (ip.isNotEmpty()) deviceSync.startPairingWithHost(ip)
        }

        else -> Unit
    }
}

private fun DashboardViewModel.startDeviceSend(event: DashboardUiEvent.OnSendToDeviceClicked) {
    val task = queueRepository.allTasksFlow.value.firstOrNull { it.id == event.taskId } ?: return
    if (!task.canSendToDevice()) return
    val mode = if (event.mode == SendMode.TRANSFER_AND_CONTINUE && task.canTransferToDevice())
        SendMode.TRANSFER_AND_CONTINUE else SendMode.LINK_ONLY
    val request = buildSendRequest(task, event.deviceId, mode, event.deleteAfterSuccess)
    val alreadyPaired = deviceSync.paired.value.any { it.id == event.deviceId }
    if (alreadyPaired) {
        scope.launch { sendWithRetry(request, tries = 1) }
    } else {
        // First time: pair (both users compare the 6-digit code), then send once confirmed.
        pendingDeviceSend = request
        deviceSync.startPairing(event.deviceId)
    }
}

/** Sends a task to this same app through the wire's data shapes, without sockets (tests). */
fun DashboardViewModel.loopbackDeviceSend(taskId: String): Boolean {
    val task = queueRepository.allTasksFlow.value.firstOrNull { it.id == taskId } ?: return false
    if (!task.canSendToDevice()) return false
    val mode = if (task.canTransferToDevice()) SendMode.TRANSFER_AND_CONTINUE else SendMode.LINK_ONLY
    val request = buildSendRequest(task, "loopback", mode, false)
    val payload = runCatching {
        syncJson.decodeFromString(SendPayload.serializer(), syncJson.encodeToString(SendPayload.serializer(), request.payload))
    }.getOrNull() ?: return false
    val staging = "${queueRepository.pathResolver.getSettingsDirectory()}/device-sync-tmp/recv-${nowEpochMs()}"
    AppFileSystem.createDirectories(staging.toPath())
    val received = mutableListOf<String>()
    fun copyIn(from: String, wireName: String) {
        val target = "$staging/$wireName".toPath()
        AppFileSystem.copy(from.toPath(), target)
        received.add(target.toString())
    }
    when {
        request.partialFiles.isNotEmpty() -> request.partialFiles.forEach { source ->
            val name = source.toPath().name
            if (name == "${payload.fileName}.ranges" && payload.engineType == "HTTP_DIRECT") {
                val (manifest, ranges) = exportRanges(source)
                val map = "$staging/${payload.fileName}.chunks".toPath()
                AppFileSystem.write(map) { write(manifest) }
                received.add(map.toString())
                for (range in ranges) {
                    val path = "$staging/${range.name}".toPath()
                    AppFileSystem.write(path) { range.stream(65536) { write(it) } }
                    received.add(path.toString())
                }
            } else copyIn(source, name)
        }
        request.completedFilePath.isNotBlank() && mode == SendMode.TRANSFER_AND_CONTINUE -> {
            val base = payload.fileName.ifBlank { request.completedFilePath.toPath().name }
            val manifest = "$staging/$base.chunks".toPath()
            val size = AppFileSystem.metadataOrNull(request.completedFilePath.toPath())?.size ?: 0L
            AppFileSystem.write(manifest) { writeUtf8("0 0 ${(size - 1).coerceAtLeast(0L)}") }
            received.add(manifest.toString())
            copyIn(request.completedFilePath, "$base.part0")
            request.extraFiles.forEach { copyIn(it, it.toPath().name) }
        }
    }
    onDeviceReceive(payload.copy(fromDeviceId = "loopback", fromDeviceName = "Loopback"), received)
    return true
}

private fun DashboardViewModel.buildSendRequest(
    task: DownloadTask,
    deviceId: String,
    mode: SendMode,
    deleteAfterSuccess: Boolean
): SendRequest {
    val transfer = mode == SendMode.TRANSFER_AND_CONTINUE
    // Finished: the file itself travels as one complete piece (any engine), and the other device
    // takes it as a finished direct download, with no network. Not finished: the scratch files
    // travel and the other device continues from them, like after a pause.
    val completedFile = if (transfer && task.status == DownloadStatus.COMPLETED)
        completedTransferFile(task) else ""
    val partialFiles = when {
        !transfer || task.status == DownloadStatus.COMPLETED -> emptyList()
        task.engineType == EngineType.HTTP_DIRECT -> gatherPartialFiles(task.id, task.fileName)
        else -> gatherScratchFiles(task.id)
    }
    val headers = task.requestHeaders
    val payload = SendPayload(
        url = task.url,
        fileName = task.fileName,
        engineType = (if (completedFile.isNotBlank()) EngineType.HTTP_DIRECT else task.engineType).name,
        formatId = task.formatId.orEmpty(),
        originalUrl = task.originalUrl.orEmpty(),
        cookie = headers["Cookie"] ?: headers["cookie"] ?: "",
        referer = headers["Referer"] ?: headers["referer"] ?: "",
        userAgent = headers["User-Agent"] ?: headers["user-agent"] ?: "",
        fromDeviceId = deviceSync.selfId,
        fromDeviceName = deviceSync.selfName,
        clipStart = task.clipStart.orEmpty(),
        clipEnd = task.clipEnd.orEmpty(),
        clipByCutting = task.clipByCutting,
        totalBytes = if (task.totalBytes > 0L) task.totalBytes else task.approximateTotalBytes,
        downloadedBytes = when {
            !transfer -> 0L
            task.status == DownloadStatus.COMPLETED -> task.totalBytes
            else -> task.downloadedBytes
        }
    )
    val isVideoFromPage = completedFile.isNotBlank() &&
            task.originalUrl?.isNotBlank() == true &&
            (task.engineType == EngineType.MEDIA_STREAM || task.subtitlesFromPage)
    val sideFiles = if (isVideoFromPage) task.subtitleSideFiles().map { it.toString() } else emptyList()
    val unfinishedMedia = task.status != DownloadStatus.COMPLETED && task.engineType == EngineType.MEDIA_STREAM
    val wantedWire = task.subtitleTracks.filter { it.isSelected }.map {
        SubtitleTrackWire(it.langCode, it.langName, it.ext, it.isAuto)
    }.ifEmpty { subtitleLanguageList(task.subtitleLanguages).map { SubtitleTrackWire(it) } }
    val payloadWithSubtitles = if (unfinishedMedia && wantedWire.isNotEmpty()) payload.copy(
        subtitleTracks = wantedWire,
        embedSubtitles = task.embedSubtitles,
        subtitleFormat = task.subtitleFormat
    ) else if (!isVideoFromPage) payload else payload.copy(
        sourceEngine = SOURCE_ENGINE_MEDIA,
        subtitleTracks = task.subtitleTracks.filter { it.isSelected }.map {
            SubtitleTrackWire(it.langCode, it.langName, it.ext, it.isAuto)
        },
        embedSubtitles = task.embedSubtitles,
        subtitleFormat = task.subtitleFormat,
        sideFiles = sideFiles.map { it.toPath().name }
    )
    return SendRequest(
        deviceId = deviceId,
        payload = payloadWithSubtitles,
        mode = mode,
        deleteAfterSuccess = deleteAfterSuccess,
        partialFiles = partialFiles,
        completedFilePath = completedFile,
        extraFiles = sideFiles,
        sourceTaskId = task.id
    )
}

/** A finished download's saved file, if it is really there. */
private fun DashboardViewModel.completedTransferFile(task: DownloadTask): String {
    if (task.engineType == EngineType.BITTORRENT || task.status != DownloadStatus.COMPLETED) return ""
    if (task.fileName.isBlank()) return ""
    val path = task.destinationPath.trimEnd('/', '\\') + "/" + task.fileName
    return if (AppFileSystem.exists(path.toPath())) path else ""
}

/** Every file in a media task's scratch folder (own-engine pieces, HLS segments, yt-dlp .part). */
private fun DashboardViewModel.gatherScratchFiles(taskId: String): List<String> {
    val dir = "${queueRepository.pathResolver.getDownloadTempDirectory(taskId, queueRepository.allTasksFlow.value.firstOrNull { it.id == taskId }?.destinationPath)}/task_$taskId".toPath()
    if (!AppFileSystem.exists(dir)) return emptyList()
    return runCatching {
        AppFileSystem.list(dir)
            .filter { AppFileSystem.metadataOrNull(it)?.isRegularFile == true }
            .map { it.toString() }
    }.getOrDefault(emptyList())
}

/** The task's downloaded pieces: `<temp>/task_<id>/<name>.partN` + `<name>.chunks`. */
private fun DashboardViewModel.gatherPartialFiles(taskId: String, fileName: String): List<String> {
    val dir = "${queueRepository.pathResolver.getDownloadTempDirectory(taskId, queueRepository.allTasksFlow.value.firstOrNull { it.id == taskId }?.destinationPath)}/task_$taskId".toPath()
    if (!AppFileSystem.exists(dir)) return emptyList()
    return runCatching {
        AppFileSystem.list(dir).filter { p ->
            val n = p.name
            n == "$fileName.ranges" || n == "$fileName.part" ||
                (n.startsWith("$fileName.part") && n.removePrefix("$fileName.part").toIntOrNull() != null) ||
                n == "$fileName.chunks" || n == "$fileName.identity"
        }.map { it.toString() }
    }.getOrDefault(emptyList())
}

private suspend fun DashboardViewModel.sendWithRetry(request: SendRequest, tries: Int) {
    var attempt = 0
    suspend fun attemptOnce() {
        deviceSync.send(request) { ok ->
            if (ok) {
                // Delete here only now that the transfer has fully succeeded (owner's requirement).
                val derived = com.michelle.raouf.fetch_jet.feature.derived.DerivedItems.count(
                    request.sourceTaskId, queueRepository.allTasksFlow.value,
                    com.michelle.raouf.fetch_jet.feature.audio_compress.AudioCopiesStore.counts.value
                )
                if (request.deleteAfterSuccess && request.sourceTaskId.isNotBlank() && derived == 0) {
                    scope.launch {
                        queueRepository.removeTask(request.sourceTaskId, deleteFile = true)
                    }
                }
                _uiState.update { it.copy(deviceShareTaskId = null) }
                val toName = (deviceSync.sending.value as? SendState.Done)?.deviceName
                    ?: deviceSync.paired.value.firstOrNull { it.id == request.deviceId }?.name
                    ?: request.deviceId
                val message = LocalizationManager.Strings.sysDeviceSent.replace("{name}", toName)
                _uiEffect.tryEmit(DashboardUiEffect.ShowToast(message))
                SystemNotice.show("device-sent-${nowEpochMs()}", message, request.payload.fileName)
            } else if (attempt < tries - 1) {
                attempt++
                scope.launch { delay(1500); attemptOnce() }
            }
        }
    }
    attemptOnce()
}
