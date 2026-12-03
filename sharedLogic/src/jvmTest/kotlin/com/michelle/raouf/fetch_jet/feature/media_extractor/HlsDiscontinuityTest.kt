package com.michelle.raouf.fetch_jet.feature.media_extractor

import kotlin.test.Test
import kotlin.test.assertEquals

class HlsDiscontinuityTest {
    @Test
    fun localPlaylistRetainsTimelineBoundaries() {
        val (segments, headers) = HlsDownloader.readMediaLines(
            "https://example.test/main.m3u8",
            listOf(
                "#EXTM3U",
                "#EXT-X-MAP:URI=\"init-a.mp4\"",
                "#EXTINF:4,",
                "a.m4s",
                "#EXT-X-DISCONTINUITY",
                "#EXT-X-MAP:URI=\"init-b.mp4\"",
                "#EXTINF:4,",
                "b.m4s",
                "#EXT-X-DISCONTINUITY",
                "#EXTINF:4,",
                "c.m4s"
            )
        )

        val local = HlsDownloader.buildLocalPlaylist(headers, segments, emptyMap()) { "part-$it" }
        assertEquals(
            listOf(
                "#EXTM3U",
                "#EXT-X-MAP:URI=\"part-0\"",
                "#EXTINF:4.0,",
                "part-1",
                "#EXT-X-DISCONTINUITY",
                "#EXT-X-MAP:URI=\"part-2\"",
                "#EXTINF:4.0,",
                "part-3",
                "#EXT-X-DISCONTINUITY",
                "#EXTINF:4.0,",
                "part-4",
                "#EXT-X-ENDLIST"
            ), local.trimEnd().lines()
        )
    }
}
