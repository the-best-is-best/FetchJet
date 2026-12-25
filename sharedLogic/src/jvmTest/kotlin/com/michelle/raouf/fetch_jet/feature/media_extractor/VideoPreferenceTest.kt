package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.core.filesystem.ImportedPaths
import com.michelle.raouf.fetch_jet.core.filesystem.PathResolver
import com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFalse

class VideoPreferenceTest {
    @Test fun originalAndLegacySettings() {
        assertEquals("ORIGINAL", com.michelle.raouf.fetch_jet.core.settings.VideoPreference.load(null, null).name)
        val dir = Files.createTempDirectory("format-mode").toFile()
        val previous = BehaviorSettings.snapshot()
        val old = System.setProperty("user.home", dir.absolutePath)
        try {
            val paths = ImportedPaths(PathResolver())
            fun restore(values: Map<String, String>, expected: String) {
                BehaviorSettings.restore(values, paths)
                assertEquals(expected, BehaviorSettings.snapshot()["videoPreference"])
            }
            restore(mapOf("videoPlaysEverywhere" to "true"), "COMPATIBLE")
            assertTrue(playsWiderThan("avc1", "av01"))
            restore(mapOf("videoPlaysEverywhere" to "false"), "EFFICIENT")
            assertTrue(playsWiderThan("vp9", "avc1"))
            restore(mapOf("videoPreference" to "ORIGINAL", "videoPlaysEverywhere" to "true"), "ORIGINAL")
            assertFalse(playsWiderThan("vp9", "avc1"))
            assertFalse(playsWiderThan("avc1", "vp9"))
            assertEquals("bestvideo+bestaudio/best", DirectMediaResolver.selector(null, false))
            for (mode in listOf("COMPATIBLE", "EFFICIENT", "ORIGINAL")) {
                restore(mapOf("videoPreference" to mode), mode)
                for (ext in listOf("mp4", "webm")) {
                    val id = if (ext == "webm") "313" else "137"
                    assertEquals("$id+251", videoWithAudioSelector("$id+251", strict = true, container = ext))
                    val choices = videoWithAudioSelector(id, strict = true, container = ext).split("/")
                    assertTrue(choices.all { it.substringBefore('+') == id })
                }
            }
        } finally {
            BehaviorSettings.restore(previous, ImportedPaths(PathResolver()))
            System.setProperty("user.home", old)
            dir.deleteRecursively()
        }
    }

    @Test fun fullWebmKeepsItsContainer() {
        assertEquals("webm", clipMergeFormat("full.webm", false))
    }
}
