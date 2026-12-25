package com.michelle.raouf.fetch_jet.feature.media_extractor

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ClipSizeEstimateTest {
    @Test
    fun onlyKnownSectionDurationsSeedTheCounter() {
        assertEquals(125_000L, sectionSizeSeed(1_000_000, 2000.0, "05:55", "10:05"))
        assertEquals(500L, sectionSizeSeed(1000, 30.0, "15", null))
        assertEquals(0L, sectionSizeSeed(1000, 0.0, "2", "10"))
        assertEquals(0L, sectionSizeSeed(1000, 30.0, "bad", "10"))
        assertEquals(0L, sectionSizeSeed(1000, 30.0, "15", "12"))
        assertEquals(0L, sectionSizeSeed(1000, 30.0, "0", "31"))
        assertEquals(0L, sectionSizeSeed(1000, 30.0, "0", "30"))
    }

    @Test
    fun changingBitrateCannotWhipsawTheEstimate() {
        val estimate = ClipSizeEstimate(16000)
        val trace = listOf(
            1 to 400L, 3 to 1200L, 4 to 1210L, 10 to 1300L, 15 to 3600L, 16 to 3700L,
            20 to 3800L, 25 to 3900L, 30 to 4000L, 40 to 4200L, 50 to 8000L,
            60 to 10000L, 80 to 12500L, 95 to 14600L, 99 to 15200L
        )
        var last = 16000L
        for ((percent, bytes) in trace) {
            val sample = estimate.observe(percent / 100f, bytes)
            assertEquals(bytes, sample.bytes)
            assertEquals(percent / 100f, sample.progress)
            if (percent < 15) assertEquals(16000L, sample.total)
            if (percent == 15) assertTrue(sample.total > last)
            if (percent == 16) assertEquals(last, sample.total)
            assertTrue(kotlin.math.abs(sample.total - last) <= last * 0.05 + 1)
            assertTrue(sample.total >= bytes)
            last = sample.total
        }
    }

    @Test
    fun unknownUntilDistinctSamplesAndNoTimerRegression() {
        val estimate = ClipSizeEstimate(0)
        assertEquals(0L, estimate.observe(0.03f, 1000).total)
        repeat(10) { assertEquals(0L, estimate.observe(0.03f, 1000).total) }
        assertEquals(0L, estimate.observe(0.25f, 3000).total)
        val known = estimate.observe(0.5f, 5000)
        assertEquals(10000L, known.total)
        for (time in listOf(0f, -1f, 0.03f, Float.NaN, Float.POSITIVE_INFINITY, 1.1f)) {
            assertEquals(known, estimate.observe(time, 0))
        }
        val overflow = estimate.observe(0.49f, 12000)
        assertEquals(0.5f, overflow.progress)
        assertTrue(overflow.total >= 12000)
        assertEquals(1f, estimate.observe(1f, 13000).progress)
    }

    @Test
    fun independentStreamsKeepTheirOwnTotals() {
        val streams = MultiStreamProgress()
        assertEquals(null, streams.update(0.5f, 500, 1000, "Downloading Media"))
        streams.update(0f, 0, 0, "Downloading Video (Step 1 of 3)")
        streams.update(1f, 1000, 1000, "Downloading Video (Step 1 of 3)")
        val switched = checkNotNull(streams.update(0f, 1000, 1000, "Downloading Audio (Step 2 of 3)"))
        assertEquals(0L, switched.downloaded)
        streams.update(1f, 200, 200, "Downloading Audio (Step 2 of 3)")
        val merged = checkNotNull(streams.update(1f, 0, 0, "Merging (Step 3 of 3)"))
        assertEquals(1200L, merged.total)
        assertEquals(1200L, merged.downloaded)
        assertTrue(!merged.totalIsEstimate)
    }
}
