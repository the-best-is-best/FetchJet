package com.michelle.raouf.fetch_jet.feature.media_extractor

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TikTokPhotosTest {
    @Test
    fun photoAndShortLinksAreKnown() {
        assertTrue(isTikTokPhotoUrl("https://www.tiktok.com/@a.b_c/photo/7369836402751671585?lang=en"))
        assertFalse(isTikTokPhotoUrl("https://www.tiktok.com/@a/video/7369836402751671585"))
        assertTrue(isTikTokShortUrl("https://vm.tiktok.com/ZMabc/"))
        assertTrue(isTikTokShortUrl("https://vt.tiktok.com/ZSabc/"))
        assertTrue(isTikTokShortUrl("https://www.tiktok.com/t/ZTabc/"))
        assertFalse(isTikTokShortUrl("https://www.tiktok.com/@a/video/1"))
    }

    @Test
    fun aPhotoPostBecomesAListOfFiles() {
        val json = """{"_type":"playlist","id":"73","title":"two  pictures","fetchjet_photo_post":true,"entries":[""" +
                """{"_type":"url","url":"https://p.example/1","title":"1","fetchjet_ext":"jpg"},""" +
                """{"_type":"url","url":"https://p.example/2","title":"2","fetchjet_ext":"jpg"},""" +
                """{"_type":"url","url":"https://m.example/s","title":"music","fetchjet_ext":"m4a"}]}"""
        val list = parsePlaylistJson(json)!!
        assertEquals("two pictures", list.title)
        assertTrue(list.fromBrowser)
        assertTrue(list.photoPost)
        assertEquals(listOf("two pictures_1.jpg", "two pictures_2.jpg", "two pictures.m4a"), list.entries.map { it.fileName })
        assertTrue(list.entries.all { it.isFile && it.isSelected })
    }
}
