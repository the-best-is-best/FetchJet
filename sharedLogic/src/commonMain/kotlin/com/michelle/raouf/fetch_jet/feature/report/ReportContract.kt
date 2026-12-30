package com.michelle.raouf.fetch_jet.feature.report

data class ReportUiState(
    val selectedPeriod: ReportPeriod = ReportPeriod.THIS_MONTH,
    val rangeStart: DayKey? = null,
    val rangeEnd: DayKey? = null,
    val report: RangeReport = RangeReport(null, null, 0, 0L, 0, emptyList()),
    val hasAnyTasks: Boolean = false,
    val isCustomPickerOpen: Boolean = false
)

sealed interface ReportUiEvent {
    data class SelectPeriod(val period: ReportPeriod) : ReportUiEvent
    data object OpenCustomPicker : ReportUiEvent
    data object DismissCustomPicker : ReportUiEvent
    data class ApplyCustomRange(val start: DayKey, val end: DayKey) : ReportUiEvent
}
