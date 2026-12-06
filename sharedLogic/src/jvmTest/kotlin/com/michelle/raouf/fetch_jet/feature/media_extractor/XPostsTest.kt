package com.michelle.raouf.fetch_jet.feature.media_extractor

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class XPostsTest {
    @Test
    fun onlyPostLinksAreRead() {
        assertTrue(isXPostUrl("https://x.com/someone/status/1850000000000000000?s=20"))
        assertTrue(isXPostUrl("https://twitter.com/someone/status/1850000000000000000/photo/2"))
        assertTrue(isXPostUrl("https://mobile.twitter.com/i/web/status/1850000000000000000"))
        assertFalse(isXPostUrl("https://x.com/someone"))
        assertFalse(isXPostUrl("https://x.com/i/spaces/1abcdEFGHijkl"))
    }

    @Test
    fun pluginPatchesTheTweetReader() {
        assertTrue("TwitterIE._real_extract = _real_extract" in FETCHJET_X_POST_PLUGIN_PY)
        assertTrue("fetchjet_photo_post=True" in FETCHJET_X_POST_PLUGIN_PY)
    }
}
