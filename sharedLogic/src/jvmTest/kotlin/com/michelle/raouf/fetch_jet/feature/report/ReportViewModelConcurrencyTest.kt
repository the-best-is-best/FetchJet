package com.michelle.raouf.fetch_jet.feature.report

import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReportViewModelConcurrencyTest {
    private val today = DayKey(2026, 12, 20)

    private fun taskOn(id: String, day: DayKey, bytes: Long) = DownloadTask(
        id = id,
        url = "https://site.example/$id.bin",
        fileName = "$id.bin",
        destinationPath = "/downloads",
        engineType = EngineType.HTTP_DIRECT,
        status = DownloadStatus.COMPLETED,
        totalBytes = bytes,
        createdAtEpochMs = day.epochDay * 86_400_000L + 3_600_000L
    )

    @Test
    fun concurrentTasksAndEventsConvergeWithoutMixedOrStaleState() = runBlocking {
        val tasksFlow = MutableStateFlow<List<DownloadTask>>(emptyList())
        val vm = ReportViewModel(
            tasksFlow = tasksFlow,
            todayProvider = { today },
            utcOffsetMsProvider = { 0L },
            dispatcher = Dispatchers.Default
        )

        val finalTasks = listOf(
            taskOn("nov", DayKey(2026, 11, 10), 2000L),
            taskOn("dec", DayKey(2026, 12, 15), 500L),
            taskOn("old", DayKey(2025, 1, 2), 700L)
        )

        coroutineScope {
            val emitter = launch(Dispatchers.Default) {
                for (i in 1..200) {
                    tasksFlow.value = if (i % 2 == 0) finalTasks else finalTasks.take(1)
                }
                tasksFlow.value = finalTasks
            }
            val sender = launch(Dispatchers.Default) {
                val periods = ReportPeriod.entries
                for (i in 1..200) {
                    val period = periods[i % periods.size]
                    vm.onEvent(ReportUiEvent.SelectPeriod(period))
                    if (period == ReportPeriod.CUSTOM) {
                        vm.onEvent(ReportUiEvent.DismissCustomPicker)
                    }
                }
                vm.onEvent(ReportUiEvent.ApplyCustomRange(DayKey(2026, 11, 1), DayKey(2026, 12, 16)))
            }
            emitter.join()
            sender.join()
        }

        val converged = withTimeout(5_000L) {
            vm.uiState.first {
                it.selectedPeriod == ReportPeriod.CUSTOM &&
                    it.rangeStart == DayKey(2026, 11, 1) &&
                    it.rangeEnd == DayKey(2026, 12, 16) &&
                    !it.isCustomPickerOpen &&
                    it.report.files == 2 &&
                    it.report.bytes == 2500L
            }
        }

        assertTrue(converged.hasAnyTasks)
        assertFalse(converged.isCustomPickerOpen)
        assertEquals(ReportPeriod.CUSTOM, converged.selectedPeriod)
        assertEquals(DayKey(2026, 11, 1), converged.rangeStart)
        assertEquals(DayKey(2026, 12, 16), converged.rangeEnd)
        assertEquals(2, converged.report.files)
        assertEquals(2500L, converged.report.bytes)
    }
}
