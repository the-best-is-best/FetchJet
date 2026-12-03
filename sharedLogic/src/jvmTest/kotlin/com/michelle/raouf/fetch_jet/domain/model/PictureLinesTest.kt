package com.michelle.raouf.fetch_jet.domain.model

import com.michelle.raouf.fetch_jet.feature.media_extractor.HlsDownloader
import kotlin.test.Test
import kotlin.test.assertEquals

class PictureLinesTest {
    @Test
    fun portraitVideosAreNamedByTheShortSide() {
        assertEquals(720, pictureLines(720, 1280))
        assertEquals(576, pictureLines(576, 1024))
        assertEquals(1080, pictureLines(1920, 1080))
        assertEquals(800, pictureLines(1920, 800))
        assertEquals(1080, pictureLines(0, 1080))
        assertEquals("720p", HlsDownloader.Variant("u", 0L, 720, 1280, "").label)
    }
}
