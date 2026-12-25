package com.michelle.raouf.fetch_jet.feature.http_downloader

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class SpeedometerTest {
    @Test
    fun repeatedAndBackwardSamplesDoNotDistortSpeed() = runBlocking {
        val speed = Speedometer(windowDurationMs = 4000L)
        assertEquals(0L, speed.recordSample(0, 0))
        assertEquals(5000L, speed.recordSample(200, 1000))
        assertEquals(5000L, speed.recordSample(200, 1300))
        assertEquals(5000L, speed.recordSample(150, 1400))
        assertEquals(5000L, speed.recordSample(300, 1500))
    }

    @Test
    fun advanceAndResetKeepIndependentSamplingWindows() = runBlocking {
        val speed = Speedometer(windowDurationMs = 400)
        assertEquals(0L, speed.recordSample(0, 0))
        assertEquals(5000L, speed.recordSample(200, 1000))
        assertEquals(5000L, speed.recordSample(600, 3000))
        speed.reset()
        assertEquals(0L, speed.recordSample(0, 8000))
        assertEquals(0L, speed.recordSample(0, 8100))
        assertEquals(1000L, speed.recordSample(200, 8200))
    }
}
