package com.michelle.raouf.fetch_jet.feature.media_extractor

import kotlin.test.Test
import kotlin.test.assertEquals

class MediaTimeAndUrlTest {
    @Test
    fun parseTimeToSecondsCoversAllPartCountsAndInvalidInput() {
        assertEquals(0.0, parseTimeToSeconds(null))
        assertEquals(0.0, parseTimeToSeconds("  "))
        assertEquals(42.5, parseTimeToSeconds("42.5"))
        assertEquals(125.5, parseTimeToSeconds("02:05.5"))
        assertEquals(3723.25, parseTimeToSeconds(" 01:02:03.25 "))
        assertEquals(0.0, parseTimeToSeconds("1:2:3:4"))
    }

    @Test
    fun formatDurationSecondsCoversHoursMinutesAndNegative() {
        assertEquals("00:00", formatDurationSeconds(-10L))
        assertEquals("02:05", formatDurationSeconds(125L))
        assertEquals("01:02:03", formatDurationSeconds(3723L))
    }

    @Test
    fun parseDurationFromFfmpegOutputRoundsSeconds() {
        assertEquals(0L, parseDurationFromFfmpegOutput("no duration line"))
        assertEquals(3724L, parseDurationFromFfmpegOutput("  Duration: 01:02:03.60, start: 0.000000"))
        assertEquals(3723L, parseDurationFromFfmpegOutput("Duration: 01:02:03.40"))
    }

    @Test
    fun encodeMediaProbeUrlVsStrictProbeUrlPreservesPlatformRules() {
        val raw = " https://example.com/a b/[x]/فيديو.mp4?k=1&v=2 "
        val encodedDesktop = encodeMediaProbeUrl(raw)
        val encodedAndroid = encodeStrictProbeUrl(raw)

        assertEquals(
            "https://example.com/a%20b/[x]/%D9%81%D9%8A%D8%AF%D9%8A%D9%88.mp4?k=1&v=2",
            encodedDesktop
        )
        assertEquals(
            "https://example.com/a%20b/%5Bx%5D/%D9%81%D9%8A%D8%AF%D9%8A%D9%88.mp4?k=1&v=2",
            encodedAndroid
        )
    }
}
