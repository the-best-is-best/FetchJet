package com.michelle.raouf.fetch_jet.feature.media_extractor

import kotlin.test.Test
import kotlin.test.assertEquals

class DisguisedSegmentTest {
    private fun packets(count: Int) = ByteArray(188 * count) { if (it % 188 == 0) 0x47 else 0 }

    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(62)

    @Test
    fun theVideoAfterAPictureIsFound() {
        assertEquals(70, disguiseLength(png + packets(5)))
    }

    @Test
    fun otherPartsAreLeftAlone() {
        assertEquals(0, disguiseLength(packets(5)))
        assertEquals(0, disguiseLength(png + ByteArray(2000)))
        assertEquals(0, disguiseLength(byteArrayOf(0, 0, 0, 24, 0x66, 0x74, 0x79, 0x70) + packets(5)))
        assertEquals(0, disguiseLength(png))
    }
}
