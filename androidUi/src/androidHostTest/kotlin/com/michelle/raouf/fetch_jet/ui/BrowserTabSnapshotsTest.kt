package com.michelle.raouf.fetch_jet.ui

import kotlin.test.*

class BrowserTabSnapshotsTest {
    @Test fun capturesOnlyVisibleVerifiedOrdinaryPages() {
        val cache = BrowserTabSnapshots<String>()
        cache.capture(1, verified = true, secureWindow = false) { "page" }
        assertEquals("page", cache[1])
        cache.capture(1, verified = false, secureWindow = false) { error("unverified") }
        assertNull(cache[1])
        cache.capture(1, verified = true, secureWindow = true) { error("secure window") }
        assertNull(cache[1])
    }

    @Test fun evictsOldestAndForgetsClosedPages() {
        val cache = BrowserTabSnapshots<Int>()
        repeat(13) { cache.capture(it, true, false) { it } }
        assertNull(cache[0])
        assertEquals(12, cache[12])
        cache.remove(12)
        assertNull(cache[12])
        cache.clear()
        assertNull(cache[11])
    }

    @Test fun captureFailureNeverLeavesStaleContent() {
        val cache = BrowserTabSnapshots<String>()
        cache.capture(1, true, false) { "old" }
        cache.capture(1, true, false) { null }
        assertNull(cache[1])
    }

    @Test fun titleIsBoundedAndCannotInjectDirectionOrRawUrls() {
        assertEquals("abc", tabDisplayTitle("\u202eabc\n"))
        assertEquals("", tabDisplayTitle("https://example.org/?secret=1"))
        assertTrue(tabDisplayTitle("a".repeat(500)).length <= 120)
    }
}