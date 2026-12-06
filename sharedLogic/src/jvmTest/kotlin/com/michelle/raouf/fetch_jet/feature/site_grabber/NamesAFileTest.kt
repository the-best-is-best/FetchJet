package com.michelle.raouf.fetch_jet.feature.site_grabber

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NamesAFileTest {
    @Test
    fun everyEndingTheAndroidDialogUsedToHideItForIsStillAFile() {
        listOf(
            ".bin", ".zip", ".rar", ".7z", ".tar", ".gz", ".xz", ".exe", ".msi", ".apk", ".dmg", ".iso", ".pdf",
            ".mp4", ".mkv", ".webm", ".mp3", ".flac", ".wav",
        ).forEach { ending ->
            assertTrue(PageLinks.namesAFile("https://example.com/files/name$ending"), ending)
            assertTrue(PageLinks.namesAFile("https://example.com/files/name$ending?token=a:b&x=1"), "$ending with a query")
        }
    }

    @Test
    fun aPageIsNotAFile() {
        assertFalse(PageLinks.namesAFile("https://example.com/downloads/"))
        assertFalse(PageLinks.namesAFile("https://example.com/watch?v=abc.mp4x"))
        assertFalse(PageLinks.namesAFile("https://www.youtube.com/watch?v=abc"))
    }
}
