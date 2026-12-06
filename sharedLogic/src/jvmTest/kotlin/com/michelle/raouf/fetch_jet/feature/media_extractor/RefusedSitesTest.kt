package com.michelle.raouf.fetch_jet.feature.media_extractor

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RefusedSitesTest {
    @Test
    fun sitesYtDlpWillNeverSupportAreRefused() {
        assertEquals(RefusedSites.Reason.REFUSED, RefusedSites.reasonFor("https://suno.com/s/02MPeL67QmUSylhu"))
        assertEquals(RefusedSites.Reason.REFUSED, RefusedSites.reasonFor("https://www.suno.com/song/abc"))
        assertEquals(RefusedSites.Reason.REFUSED, RefusedSites.reasonFor("  http://UDIO.com/songs/x  "))
        assertEquals(RefusedSites.Reason.DRM, RefusedSites.reasonFor("https://open.spotify.com/track/abc"))
        assertEquals(RefusedSites.Reason.DRM, RefusedSites.reasonFor("https://www.hulu.com/watch/abc"))
    }

    @Test
    fun otherSitesAreNot() {
        assertNull(RefusedSites.reasonFor("https://www.youtube.com/watch?v=abc"))
        assertNull(RefusedSites.reasonFor("https://notsuno.com/page"))
        assertNull(RefusedSites.reasonFor("https://example.com/files/a.zip"))
        assertNull(RefusedSites.reasonFor("magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567"))
        assertNull(RefusedSites.reasonFor(""))
    }
}
