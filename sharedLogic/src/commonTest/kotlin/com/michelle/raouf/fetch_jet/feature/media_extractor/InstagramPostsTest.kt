package com.michelle.raouf.fetch_jet.feature.media_extractor

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class InstagramPostsTest {
    @Test
    fun onlyPostLinksAreRead() {
        assertTrue(isInstagramPostUrl("https://www.instagram.com/p/DgK7VmOjQcq/?utm_source=ig_web_copy_link"))
        assertTrue(isInstagramPostUrl("https://instagram.com/someone/p/DgK7VmOjQcq/"))
        assertFalse(isInstagramPostUrl("https://www.instagram.com/reel/DgaCMAlIK01/?avpt=x"))
        assertFalse(isInstagramPostUrl("https://www.instagram.com/someone/"))
    }

    @Test
    fun pluginPatchesTheProductReader() {
        assertTrue("InstagramBaseIE._extract_product = _extract_product" in FETCHJET_INSTAGRAM_POST_PLUGIN_PY)
        assertTrue("fetchjet_photo_post=True" in FETCHJET_INSTAGRAM_POST_PLUGIN_PY)
    }
}
