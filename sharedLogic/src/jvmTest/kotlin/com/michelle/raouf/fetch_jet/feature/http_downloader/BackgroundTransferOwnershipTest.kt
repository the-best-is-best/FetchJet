package com.michelle.raouf.fetch_jet.feature.http_downloader

import com.michelle.raouf.fetch_jet.core.network.CapturedHeaders
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BackgroundTransferOwnershipTest {
    @Test
    fun lateCallbacksCannotRemoveNewOwnerOrWriteOldPauseData() {
        val ownership = BackgroundTransferOwnership<Long> { it }
        assertTrue(ownership.adoptIfUnseen("one", 11))
        val paused = ownership.detach("one")
        assertEquals(11L, paused.task)
        assertTrue(ownership.detachedGenerationMatches("one", paused.generation))
        assertFalse(ownership.adoptIfUnseen("one", 11))
        ownership.replace("one", 22)
        assertFalse(ownership.current("one", 11))
        assertFalse(ownership.finishIfCurrent("one", 11))
        assertFalse(ownership.detachedGenerationMatches("one", paused.generation))
        assertEquals(22L, ownership.owner("one"))
        assertTrue(ownership.finishIfCurrent("one", 22))
        assertNull(ownership.owner("one"))
        assertFalse(ownership.adoptIfUnseen("one", 22))
    }

    @Test
    fun cancellationBeforeSessionEnumerationPreventsResurrection() {
        val ownership = BackgroundTransferOwnership<Long> { it }
        val old = ownership.detach("cancelled")
        assertFalse(ownership.adoptIfUnseen("cancelled", 1))
        val cancelledAgain = ownership.detach("cancelled")
        assertFalse(ownership.detachedGenerationMatches("cancelled", old.generation))
        assertTrue(ownership.detachedGenerationMatches("cancelled", cancelledAgain.generation))
        assertTrue(ownership.adoptIfUnseen("other", 9))
        assertTrue(ownership.adoptIfUnseen("other", 9))
        assertFalse(ownership.adoptIfUnseen("other", 10))
        assertEquals(9L, ownership.owner("other"))
    }

    @Test
    fun protectedRequestsRequireForegroundAndHtmlIsNotPublished() {
        assertTrue(backgroundNeedsForeground(true, false, emptyMap()))
        assertTrue(backgroundNeedsForeground(false, true, emptyMap()))
        for (header in listOf("Cookie", "Authorization", "Proxy-Authorization", "X-Token", CapturedHeaders.SCOPE)) {
            assertTrue(backgroundNeedsForeground(false, false, mapOf(header to "synthetic")))
        }
        assertTrue(backgroundNeedsForeground(false, false, mapOf("Referer" to "https://example.invalid/page?token=synthetic")))
        assertFalse(backgroundNeedsForeground(false, false, mapOf("User-Agent" to "fixture")))
        assertFalse(backgroundResponseIsFile(null, "application/octet-stream"))
        assertFalse(backgroundResponseIsFile(403, "application/octet-stream"))
        assertFalse(backgroundResponseIsFile(200, "TEXT/HTML; charset=utf-8"))
        assertFalse(backgroundResponseIsFile(200, "application/xhtml+xml"))
        assertTrue(backgroundResponseIsFile(200, "application/octet-stream"))
    }
}
