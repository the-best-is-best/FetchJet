package com.michelle.raouf.fetch_jet.feature.media_extractor

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.assertFalse
import org.junit.Assume

class GalleryCliOptInTest {
    @Test fun approvedIndependentCandidateListsNasaAlbumWithoutDownloading() = runBlocking {
        Assume.assumeTrue("Explicitly approved independent CLI required for live fixture",
            System.getenv("FETCHJET_GALLERY_DL_APPROVED") == "1")
        val source = assertNotNull(galleryAlbumSource("https://www.flickr.com/photos/nasacommons/albums/72157649059305918/"))
        val result = assertNotNull(inspectExternalGalleryAlbum(source))
        assertTrue(result.photoPost)
        assertEquals(26, result.imageAlbumCoverage?.expected)
        assertEquals(GalleryCoverage.PARTIAL, result.imageAlbumCoverage?.status)
        assertEquals(25, result.entries.size)
        assertEquals(25, result.entries.map { it.url }.distinct().size)
        assertTrue(result.entries.all { it.isFile && it.url.startsWith("https://live.staticflickr.com/") && it.imageWidth > 0 && it.imageHeight > 0 })
        assertFalse(result.entries.any { it.isSelected })
    }
    @Test fun approvedIndependentCandidateListsNasaXWithoutDownloading() = runBlocking {
        Assume.assumeTrue("Explicitly approved independent CLI required for live fixture",
            System.getenv("FETCHJET_GALLERY_DL_APPROVED") == "1")
        val source = assertNotNull(galleryAlbumSource("https://twitter.com/NASAEarthData/status/1787937646100046103"))
        val result = assertNotNull(inspectExternalGalleryAlbum(source))
        assertEquals(GalleryCoverage.UNVERIFIED, result.imageAlbumCoverage?.status)
        assertEquals(1, result.imageAlbumCoverage?.expected)
        assertEquals("x", result.imageAlbumCoverage?.sourceKind)
        val image = result.entries.single()
        assertEquals(1600,image.imageWidth)
        assertEquals(900,image.imageHeight)
        assertFalse(image.isSelected)
        assertTrue(image.url.startsWith("https://pbs.twimg.com/media/"))
    }
}
