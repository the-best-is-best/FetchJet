package com.michelle.raouf.fetch_jet.domain.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MediaStreamSizeTest {

    @Test
    fun aRefusedFileShowsTheStreamSizeAndKeepsItsFormat() {
        val list = mutableListOf(
            MediaQualityEntry(0, "480p", "https://x.test/a.mp4", "mp4", size = 84_000_000L, formatId = "h264-480p"),
            MediaQualityEntry(1, "240p", "https://x.test/b.mp4", "mp4", size = 40_000_000L, formatId = "h264-240p")
        )
        fillSizeEstimates(list, mapOf("480p" to StreamEstimate(107_000_000L, "https://x.test/480.m3u8")))
        assertEquals(84_000_000L, list[0].size)
        val shown = showStreamSizes(list)
        assertEquals(107_000_000L, shown[0].size)
        assertTrue(shown[0].sizeIsEstimate)
        assertEquals("h264-480p", shown[0].formatId)
        assertEquals(40_000_000L, shown[1].size)
        assertEquals(null, list[0].playlistToMeasure)
        assertEquals("https://x.test/480.m3u8", shown[0].playlistToMeasure)
        assertEquals(null, shown[1].playlistToMeasure)
    }

    @Test
    fun aFileThatDoesNotTellItsSizeIsMeasuredFromTheStream() {
        val list = mutableListOf(
            MediaQualityEntry(0, "480p", "https://x.test/a.mp4", "mp4", size = -1L, formatId = "h264-480p")
        )
        fillSizeEstimates(list, mapOf("480p" to StreamEstimate(84_000_000L, "https://x.test/480.m3u8", "hls-573-1")))
        assertEquals(84_000_000L, list[0].size)
        assertTrue(list[0].sizeIsEstimate)
        assertEquals("https://x.test/480.m3u8", list[0].playlistToMeasure)
    }
}
