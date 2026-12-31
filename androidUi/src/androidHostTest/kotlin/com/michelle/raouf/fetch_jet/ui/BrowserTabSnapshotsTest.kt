package com.michelle.raouf.fetch_jet.ui

import kotlin.test.*

class BrowserTabSnapshotsTest {
    @Test fun sameSiteCardsFollowTabIdsAcrossReorderingAndClose() {
        val snapshots = BrowserTabSnapshots<TabSnapshot>()
        val first = TabSnapshot("First", null, null)
        val second = TabSnapshot("الثانية", null, null)
        snapshots.capture(10, true, false) { first }
        snapshots.capture(20, true, false) { second }
        val cards = snapshots.cards(listOf(20, 10, 30)) { "same.invalid" }
        assertSame(second, cards[0].snapshot)
        assertSame(first, cards[1].snapshot)
        assertEquals(listOf("الثانية", "First", "same.invalid"), cards.map { it.label })
        snapshots.remove(20)
        assertSame(first, snapshots.cards(listOf(10)) { "same.invalid" }.single().snapshot)
        snapshots.clear()
        assertNull(snapshots.cards(listOf(10)) { "same.invalid" }.single().snapshot)
    }

    @Test fun secureTransitionForgetsEveryTabWithoutReadingPixels() {
        val cache = BrowserTabSnapshots<String>()
        cache.capture(1, true, false) { "first" }
        cache.capture(2, true, false) { "second" }
        cache.capture(2, true, true) { error("secure") }
        assertNull(cache[1])
        assertNull(cache[2])
    }

    @Test fun invalidationDuringCaptureCannotResurrectAnOldDocument() {
        val cache = BrowserTabSnapshots<String>()
        cache.capture(1, true, false) {
            cache.remove(1)
            "closed"
        }
        assertNull(cache[1])
        cache.capture(2, true, false) {
            cache.capture(2, true, false) { "new" }
            "old"
        }
        assertEquals("new", cache[2])
    }

    @Test fun capturesOnlyVisibleVerifiedOrdinaryPages() {
        val cache = BrowserTabSnapshots<String>()
        cache.capture(2, true, false) { "other" }
        cache.capture(1, true, false, privateTab = true) { error("private") }
        assertNull(cache[2])
        assertNull(cache[1])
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
