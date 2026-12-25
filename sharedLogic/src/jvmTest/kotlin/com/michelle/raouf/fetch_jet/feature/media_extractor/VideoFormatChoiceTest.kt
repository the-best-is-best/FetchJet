package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings
import com.michelle.raouf.fetch_jet.core.settings.VideoPreference
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VideoFormatChoiceTest {
    private fun withPreference(mode: VideoPreference, check: () -> Unit) {
        val previous = BehaviorSettings.videoPreference.value
        val home = Files.createTempDirectory("format-choice").toFile()
        val oldHome = System.setProperty("user.home", home.absolutePath)
        try {
            BehaviorSettings.setVideoPreference(mode)
            check()
        } finally {
            BehaviorSettings.setVideoPreference(previous)
            System.setProperty("user.home", oldHome)
            home.deleteRecursively()
        }
    }

    @Test
    fun theDefaultKeepsTheSelectedCodec() = withPreference(VideoPreference.load(null, null)) {
        assertEquals(VideoPreference.ORIGINAL, BehaviorSettings.videoPreference.value)
        assertFalse(playsWiderThan("av01.0.00M.08", "avc1.4D400C"))
        assertFalse(playsWiderThan("vp9", "avc1.4D400C"))
        assertFalse(playsWiderThan("avc1.4D400C", "vp9"))
        assertEquals("133+251", videoWithAudioSelector("133+251", strict = true))
    }

    @Test
    fun efficientKeepsTheSmallerCodecAndTheBestSound() = withPreference(VideoPreference.EFFICIENT) {
        assertTrue(playsWiderThan("av01.0.00M.08", "avc1.4D400C"))
        assertTrue(playsWiderThan("vp9", "avc1.4D400C"))
        assertFalse(playsWiderThan("avc1.4D400C", "av01.0.00M.08"))
        assertFalse(playsWiderThan("av01.0.00M.08", "vp9"))
        assertEquals("133+bestaudio/133+bestaudio[ext=m4a]/133/best", videoWithAudioSelector("133"))
        assertEquals("bestvideo[height<=240][protocol^=http]+bestaudio[protocol^=http]/best[height<=240][protocol^=http]", httpsFallbackSelector(240, false))
        assertEquals("240p (Low - MP4) · SD", com.michelle.raouf.fetch_jet.domain.model.withQualityTag("240p (Low - MP4)"))
    }

    @Test
    fun refusedFormatNeverJumpsAboveTheChosenHeight() {
        assertEquals("bestvideo[height<=480]+bestaudio/best[height<=480]/worst/best", anyUpToChosen("h264-480p"))
        assertEquals("best", anyUpToChosen("133"))
    }
}
