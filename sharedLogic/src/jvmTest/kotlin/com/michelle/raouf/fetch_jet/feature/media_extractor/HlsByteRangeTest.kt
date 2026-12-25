package com.michelle.raouf.fetch_jet.feature.media_extractor

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails

class HlsByteRangeTest {
    @Test fun offsetsAreResolvedBeforeClipping() {
        val segments = HlsDownloader.readMediaLines("https://fixture.invalid/list", listOf(
            "#EXT-X-MAP:URI=init.mp4,BYTERANGE=4@0",
            "#EXT-X-BYTERANGE:4@4", "track", "#EXT-X-BYTERANGE:4", "track"
        )).first
        assertEquals(listOf("4@0", "4@4", "4@8"), segments.map { it.byteRange })
        assertFails { HlsDownloader.readMediaLines("https://fixture.invalid/list", listOf(
            "#EXT-X-BYTERANGE:4@4", "a", "#EXT-X-BYTERANGE:4", "b"
        )) }
        for (bad in listOf("0@4", "-1@3", "1@-1", "4", "4@9223372036854775807")) {
            assertFails { HlsDownloader.resolvedRange(bad) }
        }
    }

    @Test fun rejectWrongRangeBeforeSaving() {
        HlsDownloader.checkRange("4@8", 206, "bytes 8-11/16", 4)
        assertFails { HlsDownloader.checkRange("4@8", 200, null, 16) }
        assertFails { HlsDownloader.checkRange("4@8", 206, "bytes 0-3/16", 4) }
        assertFails { HlsDownloader.checkRange("4@8", 206, "bytes 8-11/16", 3) }
        assertFails { HlsDownloader.checkRange("4@8", 206, "bytes 8-11/10", 4) }
    }
}
