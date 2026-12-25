package com.michelle.raouf.fetch_jet.feature.http_downloader

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PieceContentRangeTest {
    @Test
    fun acceptsMatchingBounds() {
        assertTrue(matchesPieceRange("bytes 100-199/1000", 100, 199))
        assertTrue(matchesPieceRange("Bytes 100-199/*", 100, 199))
    }

    @Test
    fun acceptsAShorterAnswerFromTheAskedStart() {
        assertTrue(matchesPieceRange("bytes 100-198/1000", 100, 199))
        assertTrue(matchesPieceRange("bytes 100-100/1000", 100, 199))
    }

    @Test
    fun rejectsMissingOrMismatchedBounds() {
        assertFalse(matchesPieceRange(null, 100, 199))
        assertFalse(matchesPieceRange("bytes 101-200/1000", 100, 199))
        assertFalse(matchesPieceRange("bytes 100-200/1000", 100, 199))
        assertFalse(matchesPieceRange("bytes 100-99/1000", 100, 199))
        assertFalse(matchesPieceRange("bytes 100-199/199", 100, 199))
        assertFalse(matchesPieceRange("bytes 100-199/999", 100, 199, 1000))
        assertFalse(matchesPieceRange("bytes 100-199/*", 100, 199, 1000))
        assertFalse(matchesPieceRange("bytes */1000", 100, 199))
    }
}
