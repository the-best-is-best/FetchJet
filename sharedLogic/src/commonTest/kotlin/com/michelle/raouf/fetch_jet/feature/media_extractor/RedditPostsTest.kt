package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.michelle.raouf.fetch_jet.feature.queue_manager.DetectLinkTypeUseCase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RedditPostsTest {
    @Test
    fun postAndGalleryLinksUseTheSecureRedditOrigin() {
        assertEquals(
            "https://www.reddit.com/r/example/comments/abc123/title/",
            redditPostUrl("https://old.reddit.com/r/example/comments/abc123/title/")
        )
        assertEquals(
            "https://www.reddit.com/r/example/s/AbC/",
            redditPostUrl("https://reddit.com/r/example/s/AbC/")
        )
        assertEquals("https://www.reddit.com/comments/abc123/", redditPostUrl("https://redd.it/abc123"))
        assertEquals("https://www.reddit.com/comments/abc123/", redditPostUrl("https://www.reddit.com/gallery/abc123"))
        assertEquals(EngineType.MEDIA_STREAM, DetectLinkTypeUseCase()("https://redd.it/abc123"))
    }

    @Test
    fun unrelatedPagesAndDirectMediaKeepTheirOwnUrls() {
        assertNull(redditPostUrl("https://reddit.com/r/example/"))
        assertNull(redditPostUrl("https://i.redd.it/abc123.png"))
        assertNull(redditPostUrl("https://v.redd.it/abc123"))
        assertNull(redditPostUrl("https://reddit.com.example.org/r/example/comments/abc123/"))
    }

    @Test
    fun shareResolutionAcceptsOnlyARedditPostTarget() {
        val share = "https://www.reddit.com/r/example/s/Ab_C-1/?share_id=fixture"
        assertTrue(isRedditShareUrl(share))
        assertNull(canonicalRedditShareTarget(share))
        assertNull(canonicalRedditShareTarget("https://www.reddit.com/login"))
        assertNull(canonicalRedditShareTarget("https://example.org/r/test/comments/abc123/"))
        assertEquals(
            "https://www.reddit.com/r/example/comments/abc123/title/",
            canonicalRedditShareTarget("https://old.reddit.com/r/example/comments/abc123/title/")
        )
    }

    @Test
    fun profileShareLinksAreResolvedAsPostsBeforeScanningMedia() {
        val share = "https://www.reddit.com/u/example/s/AbC123xyZ0"
        assertEquals(share, redditPostUrl(share))
        assertTrue(isRedditShareUrl(share))
        assertNull(canonicalRedditShareTarget(share))
        assertEquals(
            "https://www.reddit.com/user/example/comments/abc123/title/",
            canonicalRedditShareTarget("https://www.reddit.com/u/example/comments/abc123/title/")
        )
    }
}
