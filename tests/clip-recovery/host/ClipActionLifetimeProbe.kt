package com.michelle.raouf.fetch_jet

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.Composition
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.rememberCoroutineScope
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.ArabicProvider
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.EnglishProvider
import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.michelle.raouf.fetch_jet.ui.RowAction
import com.michelle.raouf.fetch_jet.ui.rowActionFor
import com.michelle.raouf.fetch_jet.ui.taskStateLine
import com.tbib.kmp_localization.LocalizationManager
import com.michelle.raouf.fetch_jet.feature.media_extractor.MediaStreamDownloader.SectionAction
import com.michelle.raouf.fetch_jet.presentation.dashboard.DashboardUiEvent
import kotlinx.coroutines.*
import kotlin.test.*

class ClipActionLifetimeProbe {
    private class EmptyTree : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(index: Int, instance: Unit) {}
        override fun insertBottomUp(index: Int, instance: Unit) {}
        override fun remove(index: Int, count: Int) {}
        override fun move(from: Int, to: Int, count: Int) {}
        override fun onClear() {}
    }

    @Test
    fun completedClipHasLocalizedNoticeAndOpenAction() {
        LocalizationManager.registerProviders(EnglishProvider, ArabicProvider)
        LocalizationManager.changeLanguage("en")
        val task = DownloadTask(id = "complete", fileName = "clip.webm", url = "http://127.0.0.1/unused",
            engineType = EngineType.MEDIA_STREAM, status = DownloadStatus.COMPLETED, destinationPath = "",
            progress = 1f, clipEnd = "00:00:10", clipTimingDifferenceMs = 7L)
        try {
            assertEquals(RowAction.OPEN, rowActionFor(task))
            assertEquals(EnglishProvider.clipSavedTiming.replace("%1", "7"), taskStateLine(task, "KB"))
            LocalizationManager.changeLanguage("ar")
            assertEquals(ArabicProvider.clipSavedTiming.replace("%1", "7"), taskStateLine(task, "KB"))
            assertNull(task.copy(clipTimingDifferenceMs = 0).clipTimingNotice)
        } finally {
            LocalizationManager.changeLanguage("en")
        }
    }

    @Test
    fun conditionalButtonScope() = simulateAction(true)

    @Test
    fun disposedButtonStillCancelsDirectLaunch() = simulateAction(false, directLaunch = true)

    @Test
    fun screenOwnerControl() = simulateAction(false)

    private fun simulateAction(useButton: Boolean, directLaunch: Boolean = false) = runBlocking {
        val recomposer = Recomposer(coroutineContext)
        val composition = Composition(EmptyTree(), recomposer)
        val running = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val screenOwner = this
        var finished = false
        lateinit var click: () -> Job
        try {
            composition.setContent {
                val buttonOwner = rememberCoroutineScope()
                fun start(owner: CoroutineScope) = owner.launch(Dispatchers.IO) {
                    running.complete(Unit)
                    release.await()
                    finished = true
                }
                lateinit var dispatched: Job
                val recover = recoveryAction("clip") { event ->
                    assertEquals(DashboardUiEvent.OnRecoverSectionClicked("clip", SectionAction.CHECK), event)
                    dispatched = start(screenOwner)
                }
                click = {
                    when {
                        directLaunch -> start(buttonOwner)
                        useButton -> {
                            recover(SectionAction.CHECK)
                            dispatched
                        }
                        else -> start(screenOwner)
                    }
                }
            }
            val work = click()
            withTimeout(3000) { running.await() }
            composition.setContent { }
            release.complete(Unit)
            withTimeout(3000) { work.join() }
            if (directLaunch) {
                assertTrue(work.isCancelled)
                assertFalse(finished)
                return@runBlocking
            }
            assertTrue(finished, "running UI replaced the action, cancelled=" + work.isCancelled)
        } finally {
            release.complete(Unit)
            composition.dispose()
            recomposer.cancel()
        }
    }
}

