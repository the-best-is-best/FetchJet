package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.michelle.raouf.fetch_jet.feature.queue_manager.DetectLinkTypeUseCase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PinterestPostsTest {
    @Test
    fun pinLinksEnterMediaInspection() {
        val detectLinkType = DetectLinkTypeUseCase()
        val links = listOf(
            "https://www.pinterest.com/pin/123456789/?foo=bar",
            "https://fr.pinterest.fr/pin/123456789/",
            "https://pin.it/aBcD123",
        )
        for (link in links) {
            assertTrue(isPinterestPostUrl(link), link)
            assertEquals(EngineType.MEDIA_STREAM, detectLinkType(link), link)
        }
    }

    @Test
    fun boardsDirectImagesAndLookalikeHostsDoNotEnterPinInspection() {
        assertFalse(isPinterestPostUrl("https://www.pinterest.com/someone/board/"))
        assertFalse(isPinterestPostUrl("https://i.pinimg.com/originals/image.png"))
        assertFalse(isPinterestPostUrl("https://pinterest.com.example.org/pin/123456789/"))
        assertFalse(isPinterestPostUrl("https://www.pinterest.com/pin/123abc/"))
    }
}
