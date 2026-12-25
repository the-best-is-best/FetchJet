package com.michelle.raouf.fetch_jet.feature.media_extractor

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertNotNull
import kotlinx.coroutines.runBlocking

class GalleryAlbumTest {
    private val sourceUrl = "https://www.flickr.com/photos/nasacommons/albums/72157649059305918/"
    private val source get() = assertNotNull(galleryAlbumSource(sourceUrl))
    private fun row(id: Int, album: String = "72157649059305918", total: Int = 2, width: Int = 800, host: String = "live.staticflickr.com", media: String = "photo", videos: Int = 0): String =
        """[3,"https://$host/123/${id}_abc_b.jpg",{"category":"flickr","subcategory":"album","id":"$id","filename":"${id}_abc_b","extension":"jpg","media":"$media","width":$width,"height":600,"album":{"id":"$album","title":"Fixture album","count_photos":$total,"count_videos":$videos}}]"""
    private fun json(vararg items: String) = items.joinToString(",", "[", "]")
    private fun parse(vararg rows: String, warnings: String = "", exit: Int = 0) =
        parseGalleryAlbum(source, GalleryToolOutput(json(*rows), warnings, exit))

    @Test fun exactAlbumOnly() {
        assertEquals("72157649059305918", source.id)
        assertNull(galleryAlbumSource("https://flickr.com.attacker.org/photos/nasa/albums/123"))
        assertNull(galleryAlbumSource("https://user@www.flickr.com/photos/nasa/albums/123"))
        assertNull(galleryAlbumSource("https://www.flickr.com/photos/nasa/123"))
    }
    @Test fun verifiedCountAndOrder() {
        val result = assertNotNull(parse(row(2), row(1)))
        assertEquals(GalleryCoverage.COMPLETE, result.imageAlbumCoverage?.status)
        assertEquals(listOf("2_abc_b.jpg","1_abc_b.jpg"), result.entries.map { it.fileName })
        assertTrue(result.photoPost)
        assertTrue(result.entries.none { it.isSelected })
    }
    @Test fun partialDespiteExitZero() {
        val rows = (1..25).map { row(it,total=26) }.toTypedArray()
        val result = assertNotNull(parse(*rows,warnings="[flickr][warning] Skipping photo"))
        assertEquals(GalleryCoverage.PARTIAL,result.imageAlbumCoverage?.status)
        assertEquals(26,result.imageAlbumCoverage?.expected)
        assertEquals(25,result.entries.size)
    }
    @Test fun rejectsForeignAlbumAndUnsafeHost() {
        val result=assertNotNull(parse(row(1),row(2,album="999"),row(3,host="127.0.0.1")))
        assertEquals(GalleryCoverage.PARTIAL,result.imageAlbumCoverage?.status)
        assertEquals(1,result.entries.size)
        assertTrue(result.entries[0].url.startsWith("https://live.staticflickr.com/"))
    }
    @Test fun duplicateAndMixedMediaCannotClaimComplete() {
        val result=assertNotNull(parse(row(1,videos=1),row(1,videos=1,width=1200),row(2,videos=1,media="video")))
        assertEquals(GalleryCoverage.PARTIAL,result.imageAlbumCoverage?.status)
        assertEquals(1,result.entries.size)
    }
    @Test fun malformedAndEmptyFailClosed() {
        assertNull(parseGalleryAlbum(source,GalleryToolOutput("[oops","",0)))
        assertNull(parseGalleryAlbum(source,GalleryToolOutput("[]","",0)))
        assertNull(parseGalleryAlbum(source,GalleryToolOutput(json(row(1)),"",0,overflow=true)))
    }
    @Test fun supportedCompletePrefersExternalAndLegacyBypassesUnknownSites() = runBlocking {
        val full=assertNotNull(parse(row(1),row(2)))
        var legacyCalls=0
        val result=routeImageAlbum(sourceUrl,{full},{legacyCalls++;null})
        assertEquals(full,result)
        assertEquals(0,legacyCalls)
        val legacy=MediaPlaylist("old",listOf(PlaylistEntry(0,"video","https://example.org/video")))
        assertEquals(legacy,routeImageAlbum("https://example.org/video",{error("not a gallery")},{legacy}))
    }
    @Test fun partialFallbackDoesNotSubstituteUnrelatedPlaylist() = runBlocking {
        val partial=assertNotNull(parse(row(1)))
        val unrelated=MediaPlaylist("unrelated",listOf(PlaylistEntry(0,"other","https://example.org/other")))
        assertEquals(partial,routeImageAlbum(sourceUrl,{partial},{unrelated}))
        assertNull(routeImageAlbum(sourceUrl,{null},{unrelated}))
        val legacyPhoto=MediaPlaylist("old photos",listOf(PlaylistEntry(0,"photo","https://live.staticflickr.com/1/1_a.jpg",fileName="1.jpg")),photoPost=true)
        assertNull(routeImageAlbum(sourceUrl,{null},{legacyPhoto}))
        val attributed=legacyPhoto.copy(imageAlbumCoverage=GalleryAlbumCoverage(source.id,1,GalleryCoverage.COMPLETE,"legacy"))
        assertEquals(attributed,routeImageAlbum(sourceUrl,{partial},{attributed}))
    }

    @Test fun externalToolRequiresExplicitApprovalAndAbsolutePinnedPath() {
        val digest = "a".repeat(64)
        assertNull(galleryCliApproval(null, "/tmp/gallery-dl", digest))
        assertNull(galleryCliApproval("1", "gallery-dl", digest))
        assertNull(galleryCliApproval("1", "/tmp/other", digest))
        assertNull(galleryCliApproval("1", "/tmp/gallery-dl", "wrong"))
    }
    @Test fun hashMismatchNeverLaunchesAndVersionMismatchNeverReadsAlbum() = runBlocking {
        val approval = GalleryCliApproval("/tmp/gallery-dl", "a".repeat(64))
        assertNull(verifiedGalleryAlbum(source, approval, { false }, { _, _ -> error("not approved") }))
        var calls=0
        val result=verifiedGalleryAlbum(source,approval,{true}) { args, _ ->
            calls++
            assertTrue("--version" in args)
            GalleryToolOutput("0.0.0","",0)
        }
        assertNull(result); assertEquals(1,calls)
    }
    @Test fun approvedToolUsesMetadataOnlyWithMemoryCacheAndNoDefaultConfig() = runBlocking {
        val approval=GalleryCliApproval("/tmp/gallery-dl","b".repeat(64))
        val result=verifiedGalleryAlbum(source,approval,{true}){args,_->
            if("--version" in args) GalleryToolOutput(GALLERY_CLI_VERSION,"",0)
            else {
                assertTrue("--dump-json" in args)
                assertTrue("--config-ignore" in args)
                assertTrue("--no-input" in args)
                assertTrue("--no-postprocessors" in args)
                assertEquals(":memory:",args[args.indexOf("--cache-file")+1])
                assertEquals(source.url,args.last())
                GalleryToolOutput(json(row(1),row(2)),"",0)
            }
        }
        assertEquals(GalleryCoverage.COMPLETE,result?.imageAlbumCoverage?.status)
    }

    @Test fun linkDetectionKeepsDirectImageAndVideoRoutes() {
        val detect = com.michelle.raouf.fetch_jet.feature.queue_manager.DetectLinkTypeUseCase()
        assertEquals(com.michelle.raouf.fetch_jet.domain.model.EngineType.MEDIA_STREAM,detect(sourceUrl))
        assertEquals(com.michelle.raouf.fetch_jet.domain.model.EngineType.HTTP_DIRECT,detect("https://live.staticflickr.com/123/5_x.jpg"))
        assertEquals(com.michelle.raouf.fetch_jet.domain.model.EngineType.MEDIA_STREAM,detect("https://www.youtube.com/watch?v=fixture"))
    }
    @Test fun unknownCountIsNotClaimedComplete() {
        val raw=json(row(1)).replace("\"count_photos\":2,","")
        assertEquals(GalleryCoverage.UNVERIFIED,parseGalleryAlbum(source,GalleryToolOutput(raw,"",0))?.imageAlbumCoverage?.status)
    }

    @Test fun xGalleryOnlyPlainPostAndOriginalImagesInOrder() {
        val x = assertNotNull(galleryAlbumSource("https://x.com/NASAEarthData/status/1787937646100046103?s=20"))
        assertEquals("1787937646100046103",x.id)
        assertNull(galleryAlbumSource(x.url + "/photo/1"))
        assertNull(galleryAlbumSource(x.url + "/video/1"))
        assertNull(galleryAlbumSource("https://x.com.attacker.org/NASA/status/123"))
        val rows = json(xRow(2),xRow(1))
        val result = assertNotNull(parseGalleryAlbum(x,GalleryToolOutput(rows,"",0)))
        assertEquals(GalleryCoverage.UNVERIFIED,result.imageAlbumCoverage?.status)
        assertEquals("x",result.imageAlbumCoverage?.sourceKind)
        assertEquals(listOf("asset1.jpg","asset2.jpg"),result.entries.map { it.fileName })
        assertTrue(result.entries.none { it.isSelected })
    }
    private fun xRow(number:Int, id:String="1787937646100046103", type:String="photo", host:String="pbs.twimg.com", size:String="orig"):String =
        """[3,"https://$host/media/asset$number?format=jpg&name=$size",{"category":"twitter","subcategory":"tweet","tweet_id":$id,"num":$number,"count":2,"type":"$type","extension":"jpg","width":1600,"height":900,"filename":"asset$number","retweet_id":0,"quote_id":0}]"""
    @Test fun xForeignDuplicateAndMissingSlotsCannotClaimComplete() {
        val x = assertNotNull(galleryAlbumSource("https://twitter.com/NASA/status/1787937646100046103"))
        val result = assertNotNull(parseGalleryAlbum(x,GalleryToolOutput(json(xRow(1),xRow(2,id="9"),xRow(2,host="127.0.0.1"),xRow(1)), "",0)))
        assertEquals(GalleryCoverage.PARTIAL,result.imageAlbumCoverage?.status)
        assertEquals(1,result.entries.size)
        assertNull(parseGalleryAlbum(x,GalleryToolOutput(json(xRow(1,size="small")), "",0)))
    }
    @Test fun xMixedVideoFallsToExistingMediaAndMissingGalleryPreservesLegacy() = runBlocking {
        val url="https://twitter.com/NASA/status/1787937646100046103"
        val x=assertNotNull(galleryAlbumSource(url))
        assertNull(parseGalleryAlbum(x,GalleryToolOutput(json(xRow(1),xRow(2,type="video")), "",0)))
        val video=MediaPlaylist("video",listOf(PlaylistEntry(0,"video","https://example.org/video")))
        assertEquals(video,routeImageAlbum(url,{null},{video}))
        val partial=assertNotNull(parseGalleryAlbum(x,GalleryToolOutput(json(xRow(1)), "",0)))
        assertEquals(video,routeImageAlbum(url,{partial},{video}))
    }
    @Test fun xLegacySourceProofConfirmsCompleteAndPreservesVideoPath() = runBlocking {
        val url="https://twitter.com/NASA/status/1787937646100046103"
        val x=assertNotNull(galleryAlbumSource(url))
        val candidate=assertNotNull(parseGalleryAlbum(x,GalleryToolOutput(json(xRow(1),xRow(2)), "",0)))
        assertEquals(GalleryCoverage.UNVERIFIED,candidate.imageAlbumCoverage?.status)
        val root=mapOf("id" to x.id, "title" to "fixture", "fetchjet_source_kind" to "x",
            "fetchjet_source_id" to x.id,"fetchjet_expected_photos" to 2L)
        val rows=(1..2).map { mapOf("url" to "https://pbs.twimg.com/media/asset$it.jpg?name=orig", "fetchjet_ext" to "jpg") }
        val legacy=assertNotNull(photoPostPlaylist(root, rows))
        assertEquals(GalleryCoverage.COMPLETE,legacy.imageAlbumCoverage?.status)
        val actual=assertNotNull(routeImageAlbum(url,{candidate},{legacy}))
        assertEquals(GalleryCoverage.COMPLETE,actual.imageAlbumCoverage?.status)
        assertEquals("gallery-dl+legacy-x",actual.imageAlbumCoverage?.provider)
        assertTrue(actual.entries.none { it.isSelected })
        assertNull(routeImageAlbum(url,{candidate},{null}))
        val video=MediaPlaylist("video",listOf(PlaylistEntry(0,"video","https://example.org/video")))
        assertEquals(video,routeImageAlbum(url,{candidate},{video}))
        val partial=assertNotNull(photoPostPlaylist(root, rows.take(1)))
        assertEquals(GalleryCoverage.PARTIAL,partial.imageAlbumCoverage?.status)
    }
}
