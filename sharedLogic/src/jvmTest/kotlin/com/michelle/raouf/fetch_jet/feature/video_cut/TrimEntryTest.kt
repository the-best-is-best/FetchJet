package com.michelle.raouf.fetch_jet.feature.video_cut

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TrimEntryTest {
    @Test
    fun boundsKeepEndAfterStart() {
        for (startMs in longArrayOf(0L, 400L, 900L, 1_000L, 10_500L, 10_999L)) {
            val first = (TrimEntry.minEndSeconds(startMs, 100L) + 1L) * 1000L
            assertTrue(first - startMs >= 100L, "end for $startMs")
        }
        for (endMs in longArrayOf(100L, 900L, 20_000L, 20_050L)) {
            val last = TrimEntry.maxStartSeconds(endMs, 100L) * 1000L
            assertTrue(endMs - last >= 100L, "start for $endMs")
        }
    }

    @Test
    fun untouchedTimeKeepsItsMilliseconds() {
        assertEquals(10_480L, TrimEntry.pickedMs(false, 10L, 10_480L, 60_000L))
        assertEquals(20_000L, TrimEntry.pickedMs(false, 20L, 10_480L, 60_000L))
    }

    @Test
    fun lastWholeSecondMeansEndOfVideo() {
        assertEquals(60_700L, TrimEntry.pickedMs(true, 60L, 30_000L, 60_700L))
        assertEquals(45_000L, TrimEntry.pickedMs(true, 45L, 30_000L, 60_700L))
    }

    @Test
    fun endStartsOnAValueAfterTheStart() {
        assertEquals(21L, TrimEntry.initialSeconds(true, 20_000L, 20_200L, 60_000L, 100L))
        assertEquals(20L, TrimEntry.initialSeconds(false, 20_000L, 30_000L, 60_000L, 100L))
    }
}
