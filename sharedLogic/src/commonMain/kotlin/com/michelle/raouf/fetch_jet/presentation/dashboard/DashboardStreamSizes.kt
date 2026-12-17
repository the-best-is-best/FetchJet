package com.michelle.raouf.fetch_jet.presentation.dashboard

import com.michelle.raouf.fetch_jet.domain.model.playlistToMeasure
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The list shows at once; each ticked stream quality then gets the size its own parts say. */
internal fun DashboardViewModel.observeStreamSizes() {
    scope.launch {
        val measurements = mutableMapOf<Pair<String, String>, Job>()
        _uiState
            .map { state ->
                state.inputUrl to state.inspectedMediaQualities.filter {
                    it.isSelected && !it.sizeMeasured && it.playlistToMeasure != null
                }
            }
            .distinctUntilChanged()
            .collect { (pageUrl, wanted) ->
                val selected = wanted.associateBy { pageUrl to checkNotNull(it.playlistToMeasure) }
                for (key in measurements.keys - selected.keys) {
                    measurements.remove(key)?.cancel()
                }
                for ((key, quality) in selected) {
                    if (key in measurements) continue
                    measurements[key] = launch {
                        val bytes = measureStreamSizeWithRetry {
                            queueRepository.measuredStreamSize(quality, pageUrl, headersForLink(pageUrl))
                        }
                        currentCoroutineContext().ensureActive()
                        showMeasuredSize(pageUrl, key.second, bytes)
                    }
                }
            }
    }
}

internal suspend fun measureStreamSizeWithRetry(measure: suspend () -> Long): Long {
    val bytes = measure()
    if (bytes > 0L) return bytes
    delay(1500L)
    return measure()
}

private fun DashboardViewModel.showMeasuredSize(pageUrl: String, playlist: String, bytes: Long) {
    if (bytes <= 0L) return
    _uiState.update { state ->
        if (state.inputUrl != pageUrl) return@update state
        state.copy(
            inspectedMediaQualities = state.inspectedMediaQualities.map {
                if (it.playlistToMeasure == playlist)
                    it.copy(size = bytes, streamSize = bytes, sizeApprox = true, sizeMeasured = true)
                else it
            }
        )
    }
}
