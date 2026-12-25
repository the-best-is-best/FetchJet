package com.michelle.raouf.fetch_jet.feature.media_extractor

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MediaToolUpdatePolicyTest {
    private val digest = "a".repeat(64)

    @Test
    fun onlyExactUniquePublishedDigestIsAccepted() {
        val asset = "yt-dlp"
        assertEquals(digest, publishedToolDigest("$digest  $asset\n", asset))
        assertEquals(digest, publishedToolDigest("${digest.uppercase()} *$asset\n", asset))
        assertNull(publishedToolDigest("$digest  $asset.zip\n", asset))
        assertNull(publishedToolDigest("$digest  other-$asset\n", asset))
        assertNull(publishedToolDigest("$digest  $asset\n$digest  $asset\n", asset))
        assertNull(publishedToolDigest("bad  $asset\n", asset))
        assertNull(publishedToolDigest("$digest  $asset\n", "../yt-dlp"))
    }

    @Test
    fun ffmpegVersionPolicyAcceptsStableReleaseAndRejectsOldOrUnknown() {
        assertTrue(ffmpegVersionAtLeast("ffmpeg version n9.1-etv.3", 9, 1))
        assertTrue(ffmpegVersionAtLeast("ffmpeg version n9.1-58-gdc3fa0e87b-20261224", 9, 1))
        assertTrue(ffmpegVersionAtLeast("ffmpeg version 10.0", 9, 1))
        assertFalse(ffmpegVersionAtLeast("ffmpeg version 9.0", 9, 1))
        assertFalse(ffmpegVersionAtLeast("ffmpeg version 8.0.1-3ubuntu2", 9, 1))
        assertFalse(ffmpegVersionAtLeast("ffmpeg version N-12345", 9, 1))
        assertFalse(ffmpegVersionAtLeast("other tool version 9.1", 9, 1))
        assertTrue(ffmpegVersionAtLeast("ffmpeg version 6.1.1", 6, 0))
    }

    @Test
    fun exactReleaseUrlRejectsAliasesAndUnsafePaths() {
        assertEquals("2026.12.24", exactMediaReleaseTag("2026.12.24"))
        assertEquals("v1.32.23", exactMediaReleaseTag("v1.32.23"))
        for (bad in listOf("", "latest", "Latest", "../bad", "v1/other", "v1?x=y", "v1#x", " v1", "v1..2")) {
            assertNull(exactMediaReleaseTag(bad), bad)
        }
    }

    private class Fake(vararg existing: String) {
        val files = existing.toMutableSet()
        val refused = mutableSetOf<Pair<String, String>>()
        val removed = mutableListOf<String>()
        var liveValid = true
        val swap = MediaToolDirectorySwap(
            exists = { it in files },
            move = { from, to ->
                if (from to to in refused || from !in files || to in files) false
                else { files.remove(from); files.add(to); true }
            },
            remove = { path -> removed.add(path); files.remove(path); true }
        )
        fun activate() = swap.activate("live", "new", "old") { liveValid }
    }

    @Test
    fun interruptedRenameRestoresLastWorkingBeforeAnyDeletion() {
        val fs = Fake("old", "new")
        assertTrue(fs.swap.recover("live", "old"))
        assertEquals(setOf("live", "new"), fs.files)
        assertTrue(fs.removed.isEmpty())
    }

    @Test
    fun failedActivationPreservesLastWorkingAndDoesNotPublishCandidate() {
        val fs = Fake("live", "new")
        fs.refused.add("new" to "live")
        assertFalse(fs.activate())
        assertEquals(setOf("live", "new"), fs.files)
    }

    @Test
    fun rollbackFailureKeepsBackupForNextStartup() {
        val fs = Fake("live", "new")
        fs.refused.add("new" to "live")
        fs.refused.add("old" to "live")
        assertFalse(fs.activate())
        assertTrue("old" in fs.files)
        assertTrue("new" in fs.files)
        fs.refused.clear()
        assertTrue(fs.swap.recover("live", "old"))
        assertTrue("live" in fs.files)
    }

    @Test
    fun goodActivationKeepsPriorVersionAndInvalidLiveDoesNotDeleteBackup() {
        val fs = Fake("live", "new")
        assertTrue(fs.activate())
        assertEquals(setOf("live", "old"), fs.files)
        fs.files.add("new")
        fs.liveValid = false
        assertFalse(fs.activate())
        assertEquals(setOf("live", "old", "new"), fs.files)
        assertTrue(fs.removed.isEmpty())
    }
}
