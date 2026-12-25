package com.michelle.raouf.fetch_jet.feature.media_extractor

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class YouTubeCommunityPostsTest {
    @Test
    fun onlyCommunityPostLinksEnterPhotoInspection() {
        assertEquals(
            "https://www.youtube.com/post/Ugkx_Fixture-1",
            youtubeCommunityPostUrl(" https://m.youtube.com/post/Ugkx_Fixture-1?si=share ")
        )
        assertNull(youtubeCommunityPostUrl("https://www.youtube.com/watch?v=fixture"))
        assertNull(youtubeCommunityPostUrl("https://www.youtube.com/@example/posts"))
        assertNull(youtubeCommunityPostUrl("https://www.youtube.com.example.org/post/Ugkx_Fixture-1"))
    }

    @Test
    fun aSingleCommunityPhotoIsASelectableDirectFile() {
        val playlist = parsePlaylistJson(
            """{"title":"Community photo","fetchjet_photo_post":true,"entries":[""" +
                """{"url":"https://yt3.googleusercontent.com/photo.webp","fetchjet_ext":"webp"}]}"""
        )
        assertEquals(true, playlist?.photoPost)
        assertEquals(true, playlist?.fromBrowser)
        assertEquals("Community photo_1.webp", playlist?.entries?.single()?.fileName)
    }

    @Test
    fun anAttachedVideoKeepsItsWatchUrlAndUsesMediaDownload() {
        val url = "https://www.youtube.com/watch?v=Ba123456789"
        val playlist = parsePlaylistJson(
            """{"title":"Community media","fetchjet_photo_post":true,"entries":[""" +
                """{"url":"https://yt3.googleusercontent.com/photo.webp","fetchjet_ext":"webp"},""" +
                """{"url":"$url","ie_key":"Youtube"}]}"""
        )
        val video = playlist?.entries?.get(1) ?: error("Missing playlist video")
        assertEquals(url, video.url)
        assertEquals("Community media_2", video.title)
        assertFalse(video.isFile)
        assertEquals(true, playlist.photoPost)
    }
}
