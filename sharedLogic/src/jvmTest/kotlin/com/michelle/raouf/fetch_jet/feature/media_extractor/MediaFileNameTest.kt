package com.michelle.raouf.fetch_jet.feature.media_extractor

import kotlin.test.Test
import kotlin.test.assertEquals

class MediaFileNameTest {
    @Test
    fun aNameWithoutAFormatGetsOne() {
        assertEquals("film.mp4", withMediaExtension("film"))
        assertEquals("Ep. 3.mp4", withMediaExtension("Ep. 3"))
        assertEquals("film.mp4", withMediaExtension("film."))
        assertEquals("song.m4a", withMediaExtension("song", "m4a"))
        assertEquals("film.mp4", withMediaExtension("film", ""))
    }

    @Test
    fun aVideoOrSoundFormatIsKept() {
        assertEquals("film.MKV", withMediaExtension("film.MKV"))
        assertEquals("song.mp3", withMediaExtension("song.mp3", "mp4"))
    }
}
