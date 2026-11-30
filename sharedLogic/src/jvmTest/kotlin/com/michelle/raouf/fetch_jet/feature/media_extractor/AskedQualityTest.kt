package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.domain.model.MediaQualityEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AskedQualityTest {
    private fun hls(url: String) = MediaQualityEntry(0, url, url, "mp4", formatId = "fjhls")

    private val list = listOf(hls("https://c.test/1080/i.m3u8?t=a"), hls("https://c.test/720/i.m3u8?t=a"))

    @Test
    fun theNamedVariantIsTakenNotTheFirstOfTheFormat() {
        assertEquals(list[1], askedQuality(list, "fjhls", "https://c.test/720/i.m3u8?t=a"))
        assertEquals(list[0], askedQuality(list, "fjhls"))
    }

    @Test
    fun aNewSignatureStillFindsTheVariant() {
        assertEquals(list[1], askedQuality(list, "fjhls", "https://c.test/720/i.m3u8?t=b"))
    }

    @Test
    fun anotherQualityIsNeverTakenInstead() {
        assertNull(askedQuality(list, "fjhls", "https://c.test/480/i.m3u8"))
        val sameAddress = listOf(hls("https://c.test/i.m3u8?q=1080"), hls("https://c.test/i.m3u8?q=720"))
        assertNull(askedQuality(sameAddress, "fjhls", "https://c.test/i.m3u8?q=480"))
        assertEquals(sameAddress[1], askedQuality(sameAddress, "fjhls", "https://c.test/i.m3u8?q=720"))
        assertNull(askedQuality(list, "137"))
    }
}
