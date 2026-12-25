package com.michelle.raouf.fetch_jet.core.notification

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ForegroundServiceLifecycleTest {
    @Test fun queuedStartIsNotRunningAndCannotDuplicate() {
        val state = ForegroundServiceLifecycle()
        assertTrue(state.requestStart())
        assertFalse(state.running)
        assertFalse(state.requestStart())
        assertTrue(state.foregroundPromoted())
        assertTrue(state.running)
        assertFalse(state.requestStart())
    }

    @Test fun failedPromotionCanBeRetried() {
        val state = ForegroundServiceLifecycle()
        assertTrue(state.requestStart())
        state.ended()
        assertFalse(state.running)
        assertTrue(state.requestStart())
    }

    @Test fun stopBeforePromotionWaitsThenStops() {
        val state = ForegroundServiceLifecycle()
        assertTrue(state.requestStart())
        assertFalse(state.requestStop())
        assertFalse(state.requestStart())
        assertFalse(state.foregroundPromoted())
        assertFalse(state.running)
        assertFalse(state.requestStart())
        state.ended()
        assertTrue(state.requestStart())
    }

    @Test fun timedOutServiceCannotRestartInBackground() {
        val state = ForegroundServiceLifecycle()
        assertTrue(state.requestStart())
        assertTrue(state.foregroundPromoted())
        state.timedOut()
        state.ended()
        assertFalse(state.running)
        assertFalse(state.requestStart())
        assertFalse(state.foregroundPromoted())
        assertFalse(state.foregroundVisible())
        assertFalse(state.requestStart())
        assertTrue(state.timeoutCleanupFinished())
        assertTrue(state.requestStart())
    }

    @Test fun returningDuringTimeoutDoesNotRaceTheOldServiceOrItsWriters() {
        val state = ForegroundServiceLifecycle()
        assertTrue(state.requestStart())
        assertTrue(state.foregroundPromoted())
        state.timedOut()
        assertFalse(state.foregroundVisible())
        assertFalse(state.timedOut())
        assertFalse(state.requestStart())
        assertFalse(state.timeoutCleanupFinished())
        assertFalse(state.requestStart())
        assertTrue(state.ended())
        assertTrue(state.requestStart())
    }

    @Test fun stickyRestartNeedsActualPromotion() {
        val state = ForegroundServiceLifecycle()
        assertFalse(state.running)
        assertTrue(state.foregroundPromoted())
        assertTrue(state.running)
        assertTrue(state.requestStop())
        assertFalse(state.running)
    }
}
