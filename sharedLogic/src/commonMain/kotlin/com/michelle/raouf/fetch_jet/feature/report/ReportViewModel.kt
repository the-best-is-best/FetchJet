package com.michelle.raouf.fetch_jet.feature.report

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.michelle.raouf.fetch_jet.core.util.currentEpochMs
import com.michelle.raouf.fetch_jet.core.util.localUtcOffsetMs
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private data class ReportSelection(
    val period: ReportPeriod = ReportPeriod.THIS_MONTH,
    val customFrom: DayKey? = null,
    val customTo: DayKey? = null,
    val isCustomPickerOpen: Boolean = false
)

private fun reduceReportSelection(
    current: ReportSelection,
    event: ReportUiEvent,
    today: DayKey
): ReportSelection = when (event) {
    is ReportUiEvent.SelectPeriod -> {
        if (event.period == ReportPeriod.CUSTOM) {
            val (currentFrom, currentTo) = DownloadReport.rangeOf(
                current.period,
                today,
                current.customFrom,
                current.customTo
            )
            current.copy(
                period = ReportPeriod.CUSTOM,
                customFrom = current.customFrom ?: (currentFrom ?: today.monthKey.firstDay),
                customTo = current.customTo ?: (currentTo ?: today),
                isCustomPickerOpen = true
            )
        } else {
            current.copy(period = event.period)
        }
    }

    ReportUiEvent.OpenCustomPicker -> {
        val (currentFrom, currentTo) = DownloadReport.rangeOf(
            current.period,
            today,
            current.customFrom,
            current.customTo
        )
        current.copy(
            customFrom = current.customFrom ?: (currentFrom ?: today.monthKey.firstDay),
            customTo = current.customTo ?: (currentTo ?: today),
            isCustomPickerOpen = true
        )
    }

    ReportUiEvent.DismissCustomPicker -> current.copy(isCustomPickerOpen = false)

    is ReportUiEvent.ApplyCustomRange -> {
        val (normalizedFrom, normalizedTo) = DownloadReport.rangeOf(
            ReportPeriod.CUSTOM,
            today,
            event.start,
            event.end
        )
        current.copy(
            period = ReportPeriod.CUSTOM,
            customFrom = normalizedFrom,
            customTo = normalizedTo,
            isCustomPickerOpen = false
        )
    }
}

internal fun buildReportUiState(
    tasks: List<DownloadTask>,
    period: ReportPeriod,
    today: DayKey,
    customFrom: DayKey?,
    customTo: DayKey?,
    utcOffsetMs: Long,
    isCustomPickerOpen: Boolean
): ReportUiState {
    val (from, to) = DownloadReport.rangeOf(period, today, customFrom, customTo)
    return ReportUiState(
        selectedPeriod = period,
        rangeStart = from,
        rangeEnd = to,
        report = DownloadReport.forRange(tasks, from, to, utcOffsetMs),
        hasAnyTasks = tasks.isNotEmpty(),
        isCustomPickerOpen = isCustomPickerOpen
    )
}

class ReportViewModel(
    private val tasksFlow: StateFlow<List<DownloadTask>>,
    todayProvider: () -> DayKey = { DayKey.of(currentEpochMs(), localUtcOffsetMs()) },
    private val utcOffsetMsProvider: () -> Long = { localUtcOffsetMs() },
    dispatcher: CoroutineDispatcher = Dispatchers.Default
) : ViewModel() {
    private val today: DayKey = todayProvider()
    private val _selection = MutableStateFlow(ReportSelection())

    private val _uiState = MutableStateFlow(computeState(tasksFlow.value, _selection.value))
    val uiState: StateFlow<ReportUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch(dispatcher) {
            combine(tasksFlow, _selection) { tasks, selection ->
                computeState(tasks, selection)
            }.collect { state ->
                _uiState.value = state
            }
        }
    }

    fun onEvent(event: ReportUiEvent) {
        _selection.update { current -> reduceReportSelection(current, event, today) }
    }

    private fun computeState(tasks: List<DownloadTask>, selection: ReportSelection): ReportUiState =
        buildReportUiState(
            tasks = tasks,
            period = selection.period,
            today = today,
            customFrom = selection.customFrom,
            customTo = selection.customTo,
            utcOffsetMs = utcOffsetMsProvider(),
            isCustomPickerOpen = selection.isCustomPickerOpen
        )
}
