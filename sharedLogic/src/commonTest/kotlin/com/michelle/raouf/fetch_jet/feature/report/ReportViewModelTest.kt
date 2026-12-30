package com.michelle.raouf.fetch_jet.feature.report

import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReportViewModelTest {
    private val today = DayKey(2026, 12, 20)

    private fun taskOn(
        id: String,
        day: DayKey,
        url: String,
        bytes: Long,
        status: DownloadStatus = DownloadStatus.COMPLETED
    ) = DownloadTask(
        id = id,
        url = url,
        fileName = "$id.bin",
        destinationPath = "/downloads",
        engineType = EngineType.HTTP_DIRECT,
        status = status,
        totalBytes = bytes,
        createdAtEpochMs = day.epochDay * 86_400_000L + 3_600_000L
    )

    @Test
    fun initialStateAggregatesThisMonthOnlyAndExcludesIncomplete() {
        val tasks = listOf(
            taskOn("t1", DayKey(2026, 12, 5), "https://alpha.example/a.zip", 1000L),
            taskOn("t2", DayKey(2026, 12, 18), "https://beta.example/b.zip", 3000L),
            taskOn("t3", DayKey(2026, 11, 25), "https://gamma.example/c.zip", 9000L),
            taskOn("t4", DayKey(2026, 12, 19), "https://beta.example/p.zip", 5000L, DownloadStatus.PAUSED)
        )
        val vm = ReportViewModel(
            tasksFlow = MutableStateFlow(tasks),
            todayProvider = { today },
            utcOffsetMsProvider = { 0L },
            dispatcher = Dispatchers.Unconfined
        )

        val state = vm.uiState.value
        assertEquals(ReportPeriod.THIS_MONTH, state.selectedPeriod)
        assertEquals(DayKey(2026, 12, 1), state.rangeStart)
        assertEquals(today, state.rangeEnd)
        assertTrue(state.hasAnyTasks)
        assertFalse(state.isCustomPickerOpen)
        assertEquals(2, state.report.files)
        assertEquals(4000L, state.report.bytes)
        assertEquals(2, state.report.siteCount)
        assertEquals(listOf("beta.example", "alpha.example"), state.report.sites.map { it.site })
    }

    @Test
    fun periodSwitchingCoversLastMonthAllAndCustomNormalization() {
        val tasks = listOf(
            taskOn("t1", DayKey(2026, 11, 10), "https://nov.example/1", 2000L),
            taskOn("t2", DayKey(2026, 12, 15), "https://dec.example/2", 500L),
            taskOn("t3", DayKey(2025, 1, 2), "https://old.example/3", 700L)
        )
        val vm = ReportViewModel(
            tasksFlow = MutableStateFlow(tasks),
            todayProvider = { today },
            utcOffsetMsProvider = { 0L },
            dispatcher = Dispatchers.Unconfined
        )

        vm.onEvent(ReportUiEvent.SelectPeriod(ReportPeriod.LAST_MONTH))
        assertEquals(1, vm.uiState.value.report.files)
        assertEquals(2000L, vm.uiState.value.report.bytes)

        vm.onEvent(ReportUiEvent.SelectPeriod(ReportPeriod.ALL))
        assertNull(vm.uiState.value.rangeStart)
        assertNull(vm.uiState.value.rangeEnd)
        assertEquals(3, vm.uiState.value.report.files)
        assertEquals(3200L, vm.uiState.value.report.bytes)

        vm.onEvent(ReportUiEvent.SelectPeriod(ReportPeriod.CUSTOM))
        assertTrue(vm.uiState.value.isCustomPickerOpen)
        vm.onEvent(ReportUiEvent.DismissCustomPicker)
        assertFalse(vm.uiState.value.isCustomPickerOpen)

        vm.onEvent(ReportUiEvent.OpenCustomPicker)
        assertTrue(vm.uiState.value.isCustomPickerOpen)
        vm.onEvent(ReportUiEvent.ApplyCustomRange(DayKey(2026, 12, 16), DayKey(2026, 11, 1)))
        val custom = vm.uiState.value
        assertFalse(custom.isCustomPickerOpen)
        assertEquals(ReportPeriod.CUSTOM, custom.selectedPeriod)
        assertEquals(DayKey(2026, 11, 1), custom.rangeStart)
        assertEquals(DayKey(2026, 12, 16), custom.rangeEnd)
        assertEquals(2, custom.report.files)
        assertEquals(2500L, custom.report.bytes)
    }

    @Test
    fun reactsToTaskFlowEmissionsAndDistinguishesEmptyList() {
        val tasksFlow = MutableStateFlow<List<DownloadTask>>(emptyList())
        val vm = ReportViewModel(
            tasksFlow = tasksFlow,
            todayProvider = { today },
            utcOffsetMsProvider = { 0L },
            dispatcher = Dispatchers.Unconfined
        )

        assertFalse(vm.uiState.value.hasAnyTasks)
        assertEquals(0, vm.uiState.value.report.files)

        tasksFlow.value = listOf(taskOn("old", DayKey(2025, 5, 1), "https://old.example/f", 100L))
        assertTrue(vm.uiState.value.hasAnyTasks)
        assertEquals(0, vm.uiState.value.report.files)

        tasksFlow.value = tasksFlow.value + taskOn("now", DayKey(2026, 12, 19), "https://now.example/f", 512L)
        assertEquals(1, vm.uiState.value.report.files)
        assertEquals(512L, vm.uiState.value.report.bytes)
    }

    @Test
    fun refreshCalendarCrossesYearWithoutTaskEmissionAndPreservesCustomRange() {
        var date = DayKey(2026, 12, 31)
        val tasks = listOf(
            taskOn("dec", DayKey(2026, 12, 31), "https://dec.example/one", 600L),
            taskOn("jan", DayKey(2027, 1, 1), "https://jan.example/two", 900L)
        )
        val vm = ReportViewModel(
            tasksFlow = MutableStateFlow(tasks),
            todayProvider = { date },
            utcOffsetMsProvider = { 0L },
            dispatcher = Dispatchers.Unconfined
        )
        assertEquals(DayKey(2026, 12, 1), vm.uiState.value.rangeStart)
        assertEquals(date, vm.uiState.value.rangeEnd)
        assertEquals(600L, vm.uiState.value.report.bytes)

        date = DayKey(2027, 1, 1)
        vm.refreshCalendar()
        assertEquals(date, vm.uiState.value.rangeStart)
        assertEquals(date, vm.uiState.value.rangeEnd)
        assertEquals(1, vm.uiState.value.report.files)
        assertEquals(900L, vm.uiState.value.report.bytes)

        vm.onEvent(ReportUiEvent.SelectPeriod(ReportPeriod.LAST_MONTH))
        assertEquals(DayKey(2026, 12, 1), vm.uiState.value.rangeStart)
        assertEquals(DayKey(2026, 12, 31), vm.uiState.value.rangeEnd)
        assertEquals(600L, vm.uiState.value.report.bytes)

        vm.onEvent(ReportUiEvent.ApplyCustomRange(DayKey(2026, 12, 31), DayKey(2027, 1, 1)))
        date = DayKey(2027, 2, 1)
        vm.refreshCalendar()
        val custom = vm.uiState.value
        assertEquals(ReportPeriod.CUSTOM, custom.selectedPeriod)
        assertEquals(DayKey(2026, 12, 31), custom.rangeStart)
        assertEquals(DayKey(2027, 1, 1), custom.rangeEnd)
        assertEquals(2, custom.report.files)
        assertEquals(1500L, custom.report.bytes)
    }

    @Test
    fun periodEventUsesCurrentDateBeforeScheduledRefresh() {
        var date = DayKey(2026, 12, 31)
        val vm = ReportViewModel(
            tasksFlow = MutableStateFlow(emptyList()),
            todayProvider = { date },
            utcOffsetMsProvider = { 0L },
            dispatcher = Dispatchers.Unconfined
        )
        date = DayKey(2027, 1, 1)
        vm.onEvent(ReportUiEvent.SelectPeriod(ReportPeriod.LAST_MONTH))
        assertEquals(DayKey(2026, 12, 1), vm.uiState.value.rangeStart)
        assertEquals(DayKey(2026, 12, 31), vm.uiState.value.rangeEnd)
    }


    @Test
    fun sameDayTimeZoneChangeReclassifiesBoundaryTask() {
        val date = DayKey(2027, 1, 1)
        var offset = 0L
        val boundaryTask = taskOn("edge", DayKey(2026, 12, 31), "https://example.com/edge", 32L)
            .copy(createdAtEpochMs = date.epochDay * 86_400_000L - 30 * 60_000L)
        val vm = ReportViewModel(
            tasksFlow = MutableStateFlow(listOf(boundaryTask)),
            todayProvider = { date },
            utcOffsetMsProvider = { offset },
            dispatcher = Dispatchers.Unconfined
        )
        assertEquals(0, vm.uiState.value.report.files)

        offset = 3_600_000L
        vm.refreshCalendar()
        assertEquals(date, vm.uiState.value.rangeEnd)
        assertEquals(1, vm.uiState.value.report.files)
        assertEquals(32L, vm.uiState.value.report.bytes)
    }

}
