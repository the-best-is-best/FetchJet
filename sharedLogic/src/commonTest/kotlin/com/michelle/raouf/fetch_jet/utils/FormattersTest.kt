package com.michelle.raouf.fetch_jet.utils

import kotlin.test.Test
import kotlin.test.assertEquals

class FormattersTest {
    @Test
    fun ltrWrapsOnlyNonEmptyText() {
        assertEquals("", ltr(""))
        assertEquals("\u206612 MB\u2069", ltr("12 MB"))
    }

    @Test
    fun formatBytesHandlesZeroUnitsAndNegative() {
        assertEquals("\u20660 B\u2069", formatBytes(0L))
        assertEquals("\u20660 B\u2069", formatBytes(-10L))
        assertEquals("\u2066512.0 B\u2069", formatBytes(512L))
        assertEquals("\u20661.5 KB\u2069", formatBytes(1536L))
        assertEquals("\u20662.0 MB\u2069", formatBytes(2L * 1024L * 1024L))
    }

    @Test
    fun formatSizeDisplayHandlesEmptyKbAndMb() {
        assertEquals("", formatSizeDisplay(0L))
        assertEquals("", formatSizeDisplay(-5L))
        assertEquals("\u20662 KB\u2069", formatSizeDisplay(2048L))
        assertEquals("\u20661.5 MB\u2069", formatSizeDisplay((1.5 * 1024 * 1024).toLong()))
    }

    @Test
    fun formatSpeedHandlesUnitsAndLegacyAliases() {
        assertEquals("\u20660 KB/s\u2069", formatSpeed(0L, "MB/s"))
        assertEquals("\u20660 KB/s\u2069", formatSpeed(0L, "BYTES_PER_SEC"))
        assertEquals("\u20660 Mbps\u2069", formatSpeed(0L, "BITS_PER_SEC"))
        assertEquals("\u20660 Kbps\u2069", formatSpeed(0L, "Kbps"))
        assertEquals("\u2066500 B/s\u2069", formatSpeed(500L, "MB/s"))
        assertEquals("\u20662.0 KB/s\u2069", formatSpeed(2048L, "KB/s"))
        assertEquals("\u20661.5 MB/s\u2069", formatSpeed((1.5 * 1024 * 1024).toLong(), "BOTH"))
        assertEquals("\u20668.0 Kbps\u2069", formatSpeed(1000L, "Kbps"))
        assertEquals("\u206680.0 Kbps\u2069", formatSpeed(10_000L, "Mbps"))
        assertEquals("\u20668.0 Mbps\u2069", formatSpeed(1_000_000L, "Mbps"))
    }

    @Test
    fun decodeUnicodeTextHandlesBothEscapePrefixes() {
        assertEquals("ا", decodeUnicodeText("""\u0627"""))
        assertEquals("ا", decodeUnicodeText("_u0627"))
        assertEquals("plain _uZZZZ text", decodeUnicodeText("plain _uZZZZ text"))
    }

    @Test
    fun durationAndClockHelpersPreserveFormatting() {
        assertEquals("01:02:03", formatSecondsToHhMm(3723L))
        assertEquals(3723L, parseHhMmToSeconds("01:02:03"))
        assertEquals("0s", formatSecondsToDisplayFriendly(-3L))
        assertEquals("1h 2m 3s", formatSecondsToDisplayFriendly(3723L))
        assertEquals("1h 2m", formatSecondsToDisplayFriendly(3720L))
        assertEquals("1h 3s", formatSecondsToDisplayFriendly(3603L))
        assertEquals("1h", formatSecondsToDisplayFriendly(3600L))
        assertEquals("2m 3s", formatSecondsToDisplayFriendly(123L))
        assertEquals("2m", formatSecondsToDisplayFriendly(120L))
        assertEquals("45s", formatSecondsToDisplayFriendly(45L))
    }
}
