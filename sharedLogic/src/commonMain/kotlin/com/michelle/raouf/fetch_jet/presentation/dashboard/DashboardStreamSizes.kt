package com.michelle.raouf.fetch_jet.presentation.dashboard

import com.michelle.raouf.fetch_jet.domain.model.playlistToMeasure
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The list shows at once; each ticked stream quality then gets the size its own parts say. */
internal fun DashboardViewModel.observeStreamSizes() {
    val measured = mutableMapOf<String, Long>()
    scope.launch {
        _uiState
            .map { state ->
                state.inputUrl to state.inspectedMediaQualities.filter {
                    it.isSelected && !it.sizeMeasured && it.playlistToMeasure != null
                }
            }
            .distinctUntilChanged()
            .collect { (pageUrl, wanted) ->
                for (quality in wanted) {
                    val playlist = quality.playlistToMeasure ?: continue
                    val known = measured[playlist]
                    if (known != null) {
                        showMeasuredSize(playlist, known)
                        continue
                    }
                    measured[playlist] = -1L
                    launch {
                        val bytes = queueRepository.measuredStreamSize(quality, pageUrl, headersForLink(pageUrl))
                        measured[playlist] = bytes
                        showMeasuredSize(playlist, bytes)
                    }
                }
            }
    }
}

private fun DashboardViewModel.showMeasuredSize(playlist: String, bytes: Long) {
    if (bytes <= 0L) return
    _uiState.update { state ->
        state.copy(
            inspectedMediaQualities = state.inspectedMediaQualities.map {
                if (it.playlistToMeasure == playlist)
                    it.copy(size = bytes, streamSize = bytes, sizeApprox = true, sizeMeasured = true)
                else it
            }
        )
    }
}
