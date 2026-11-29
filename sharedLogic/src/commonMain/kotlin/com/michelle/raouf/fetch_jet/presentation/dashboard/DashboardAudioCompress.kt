package com.michelle.raouf.fetch_jet.presentation.dashboard

import com.michelle.raouf.fetch_jet.feature.audio_compress.AudioCompress
import com.michelle.raouf.fetch_jet.feature.audio_compress.AudioCompressMode
import com.michelle.raouf.fetch_jet.feature.audio_compress.AudioCompressSettings
import com.michelle.raouf.fetch_jet.feature.audio_compress.AudioCopiesStore
import com.michelle.raouf.fetch_jet.feature.audio_compress.AudioFitProblem
import com.michelle.raouf.fetch_jet.feature.audio_compress.AudioQuality
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.tbib.kmp_localization.LocalizationManager
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private var lastAudioSettings = AudioCompressSettings()

internal fun DashboardViewModel.observeAudioCopies() {
    scope.launch {
        AudioCopiesStore.load()
        AudioCopiesStore.counts.collect { all ->
            _uiState.update { it.copy(audioCopyCounts = all.mapValues { (_, paths) -> paths.size }) }
            refreshDeleteOriginal()
        }
    }
}

internal fun DashboardViewModel.handleAudioCompressEvent(event: DashboardUiEvent) {
    when (event) {
        is DashboardUiEvent.OnAudioCompressClicked -> openAudioCompress(event.taskId)

        is DashboardUiEvent.OnAudioCompressSettingsChanged -> {
            if (_uiState.value.audioCompress?.running == true) return
            lastAudioSettings = event.settings.copy(format = "")
            _uiState.update { state ->
                val page = state.audioCompress ?: return@update state
                if (page.running) return@update state
                state.copy(audioCompress = page.copy(settings = event.settings, failed = false).withEstimate())
            }
        }

        DashboardUiEvent.OnAudioCompressStartClicked -> startAudioCompress()

        is DashboardUiEvent.OnAudioCompressDeleteCopy -> {
            val page = _uiState.value.audioCompress ?: return
            if (page.running || !AudioCopiesStore.owns(page.taskId, event.path)) return
            AudioCompress.delete(event.path)
            if (AudioCompress.copyOf(event.path) == null) AudioCopiesStore.remove(page.taskId, event.path)
            _uiState.update { state ->
                state.copy(audioCompress = state.audioCompress?.copy(copies = AudioCopiesStore.copies(page.taskId)))
            }
        }

        is DashboardUiEvent.OnAudioCompressDeleteOriginalChanged -> _uiState.update { state ->
            val page = state.audioCompress ?: return@update state
            if (page.running || !page.canDeleteOriginal) state else state.copy(audioCompress = page.copy(deleteOriginal = event.on))
        }

        DashboardUiEvent.OnDismissAudioCompress -> _uiState.update { state ->
            if (state.audioCompress?.running == true) state else state.copy(audioCompress = null)
        }

        else -> Unit
    }
}

private fun AudioCompressUi.withEstimate(): AudioCompressUi {
    val last = AudioCompress.LEVELS.size
    val rates = bitrateChoices
    val fitted = settings.copy(
        level = settings.level.coerceIn(minOf(firstLevel, last), last),
        bitrateKbps = if (rates.isEmpty() || settings.bitrateKbps in rates) settings.bitrateKbps else rates.last()
    )
    val next = copy(settings = fitted)
    return next.copy(
        estimatedBytes = if (next.fitProblem != null) 0L
        else AudioCompress.estimateBytes(durationMs, next.encode, next.format)
    )
}

fun AudioCompressUi.fitStatus(): String? {
    if (!fitting || reading) return null
    val s = LocalizationManager.Strings
    return when (fitProblem) {
        AudioFitProblem.FORMAT -> "\u2068${format.uppercase()}\u2069: ${s.audioFitFormatCant}"
        AudioFitProblem.NO_LENGTH -> s.audioFitNoLength
        AudioFitProblem.TOO_LONG -> s.audioFitTooLong
        null -> {
            val bitrate = encode.bitrateKbps
            val quality = when (AudioCompress.qualityOf(bitrate)) {
                AudioQuality.EXCELLENT -> s.audioQualityExcellent
                AudioQuality.VERY_GOOD -> s.audioQualityVeryGood
                AudioQuality.GOOD -> s.audioQualityGood
                AudioQuality.FAIR -> s.audioQualityFair
                AudioQuality.WEAK -> s.audioQualityWeak
            }
            "${s.audioQualityLabel}: $quality · \u2068$bitrate kbps\u2069"
        }
    }
}

private fun DashboardViewModel.audioTask(taskId: String): DownloadTask? =
    queueRepository.allTasksFlow.value.firstOrNull { it.id == taskId }?.takeIf { AudioCompress.canCompress(it) }

private fun DashboardViewModel.openAudioCompress(taskId: String) {
    val task = audioTask(taskId) ?: return
    val source = AudioCompress.sourcePath(task)
    val bytes = AudioCompress.copyOf(source)?.bytes
    _uiState.update {
        it.copy(
            audioCompress = AudioCompressUi(
                taskId = taskId,
                fileName = task.fileName,
                originalBytes = bytes ?: 0L,
                reading = bytes != null,
                failed = bytes == null,
                settings = if (lastAudioSettings.mode == AudioCompressMode.FIT && !AudioCompress.canFit(bytes ?: 0L))
                    lastAudioSettings.copy(mode = AudioCompressMode.SIMPLE) else lastAudioSettings,
                copies = AudioCopiesStore.copies(taskId),
                canDeleteOriginal = derivedCount(taskId) == 0
            )
        )
    }
    if (bytes == null) return
    scope.launch {
        val duration = AudioCompress.durationMs(source)
        val formats = AudioCompress.availableFormats(source)
        _uiState.update { state ->
            val page = state.audioCompress?.takeIf { it.taskId == taskId } ?: return@update state
            state.copy(audioCompress = page.copy(durationMs = duration, formats = formats, reading = false).withEstimate())
        }
    }
}

private fun DashboardViewModel.startAudioCompress() {
    val page = _uiState.value.audioCompress ?: return
    if (!page.canStart || page.originalBytes <= 0L) return
    val task = audioTask(page.taskId) ?: return
    val source = AudioCompress.sourcePath(task)
    val encode = page.encode
    val output = AudioCompress.freePath(
        task.destinationPath.trimEnd('/', '\\'), AudioCompress.outputName(task.fileName, encode, page.format)
    )
    val replaceSource = page.deleteOriginal && page.canDeleteOriginal && derivedCount(task.id) == 0
    _uiState.update { it.copy(audioCompress = page.copy(running = true, progress = 0f, failed = false)) }
    scope.launch {
        val ok = runCatching {
            AudioCompress.compress(source, output, encode, page.durationMs, page.format) { done ->
                _uiState.update { state ->
                    val current = state.audioCompress?.takeIf { it.taskId == page.taskId && it.running }
                        ?: return@update state
                    state.copy(audioCompress = current.copy(progress = done))
                }
            }
        }.getOrDefault(false)
        if (ok) AudioCopiesStore.add(page.taskId, output)
        if (ok && replaceSource && queueRepository.replaceWithCompressed(page.taskId, output) != null) {
            _uiState.update { state ->
                if (state.audioCompress?.taskId == page.taskId) state.copy(audioCompress = null) else state
            }
            _uiEffect.emit(DashboardUiEffect.ShowToast(LocalizationManager.Strings.audioCompressSaved))
            return@launch
        }
        _uiState.update { state ->
            val current = state.audioCompress?.takeIf { it.taskId == page.taskId } ?: return@update state
            state.copy(
                audioCompress = current.copy(
                    running = false,
                    progress = 0f,
                    failed = !ok,
                    copies = AudioCopiesStore.copies(page.taskId)
                )
            )
        }
    }
}
