package com.michelle.raouf.fetch_jet.feature.audio_compress

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AudioFitTest {
    @Test
    fun fitStaysUnderTheLimitForEveryLength() {
        for (minutes in listOf(1, 5, 10, 20, 30, 45, 60, 90, 120)) {
            val duration = minutes * 60_000L
            for (format in listOf("m4a", "mp3", "opus", "ogg")) {
                val encode = AudioCompress.fitEncode(duration, format) ?: continue
                assertTrue(AudioCompress.estimateBytes(duration, encode, format) <= AudioCompress.FIT_BYTES)
            }
        }
    }

    @Test
    fun losslessAndTooLongFilesAreRefused() {
        assertEquals(AudioFitProblem.FORMAT, AudioCompress.fitProblem(600_000L, "flac"))
        assertEquals(AudioFitProblem.FORMAT, AudioCompress.fitProblem(600_000L, "wav"))
        assertEquals(AudioFitProblem.TOO_LONG, AudioCompress.fitProblem(4 * 3_600_000L, "m4a"))
        assertEquals(AudioFitProblem.NO_LENGTH, AudioCompress.fitProblem(0L, "m4a"))
        assertNull(AudioCompress.fitProblem(600_000L, "m4a"))
        assertTrue(AudioCompress.canFit(AudioCompress.FIT_BYTES + 1))
        assertTrue(!AudioCompress.canFit(AudioCompress.FIT_BYTES))
    }
}
