package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings
import com.michelle.raouf.fetch_jet.core.settings.VideoPreference
import com.michelle.raouf.fetch_jet.core.util.MiniJson
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MediaInspectParserTest {
    private val testUrl = "https://example.com/watch?v=parser-fixture"

    @AfterTest
    fun cleanUp() {
        MediaSubtitleStore.clear(testUrl)
    }

    @Test
    fun sortsQualitiesReplacesHlsWithDirectMp4AndRecordsSubtitles() = runBlocking {
        val json = """
            {
              "title": "Demo _u0627",
              "duration": 100,
              "subtitles": {
                "en": [{"ext": "vtt", "url": "https://example.com/en.vtt", "name": "English"}, {"ext": "srt", "url": "https://example.com/en.srt", "name": "English"}]
              },
              "automatic_captions": {
                "en": [{"ext": "srt", "url": "https://example.com/en-auto.srt"}],
                "fr": [{"ext": "srt", "url": "https://example.com/fr.srt?tlang=fr"}],
                "ar": [{"ext": "vtt", "url": "https://example.com/ar.vtt", "name": "Arabic"}]
              },
              "formats": [
                {"format_id": "audio-m4a", "ext": "m4a", "vcodec": "none", "acodec": "mp4a.40.2", "filesize": 1000000, "url": "https://example.com/audio.m4a"},
                {"format_id": "hls-720", "ext": "mp4", "height": 720, "width": 1280, "vcodec": "avc1", "protocol": "m3u8_native", "tbr": 2000, "url": "https://example.com/720.m3u8"},
                {"format_id": "mp4-720", "ext": "mp4", "height": 720, "width": 1280, "vcodec": "avc1", "filesize": 25000000, "url": "https://example.com/720.mp4"},
                {"format_id": "mp4-1080-av1", "ext": "mp4", "height": 1080, "width": 1920, "vcodec": "av01.0.08M.08", "filesize": 40000000, "url": "https://example.com/1080-av1.mp4"},
                {"format_id": "mp4-1080-h264", "ext": "mp4", "height": 1080, "width": 1920, "vcodec": "avc1.640028", "filesize": 45000000, "url": "https://example.com/1080-h264.mp4"}
              ]
            }
        """.trimIndent()

        @Suppress("UNCHECKED_CAST")
        val root = MiniJson.parse(json) as Map<String, Any?>
        val previousPref = BehaviorSettings.videoPreference.value
        BehaviorSettings.setVideoPreference(VideoPreference.COMPATIBLE)
        val entries = try {
            parseInspectedMediaQualities(
                parsedRoot = root,
                rawOutput = json,
                subtitleRecordUrl = testUrl,
                originalUrl = testUrl,
                options = MediaInspectOptions.Desktop,
                getCachedContentLength = { -1L }
            )
        } finally {
            BehaviorSettings.setVideoPreference(previousPref)
        }

        assertEquals(3, entries.size)
        assertTrue(entries[0].qualityLabel.startsWith("1080p"))
        assertEquals("mp4-1080-h264", entries[0].formatId)
        assertTrue(entries[0].isSelected)
        assertEquals("Demo ا", entries[0].videoTitle)
        assertTrue(entries[1].qualityLabel.startsWith("720p"))
        assertEquals("mp4-720", entries[1].formatId)
        assertFalse(entries[1].isSelected)
        assertEquals("Audio Only (M4A)", entries[2].qualityLabel)

        val subs = MediaSubtitleStore.last(testUrl)
        assertEquals(listOf("en", "ar"), subs.map { it.langCode })
        assertEquals("srt", subs.first { it.langCode == "en" }.ext)
        assertFalse(subs.first { it.langCode == "en" }.isAuto)
        assertTrue(subs.first { it.langCode == "ar" }.isAuto)
    }

    @Test
    fun androidAndIosAndDesktopPreserveFilesizeClenAndTitleDifferences() = runBlocking {
        val root = mapOf<String, Any?>(
            "title" to "Raw _u0628",
            "duration" to 60L,
            "formats" to listOf(
                mapOf<String, Any?>(
                    "format_id" to "f720",
                    "ext" to "mp4",
                    "height" to 720,
                    "width" to 1280,
                    "vcodec" to "avc1",
                    "filesize_approx" to 12_345_678L,
                    "url" to "https://cdn.example.com/v.mp4?clen=9876543"
                )
            )
        )

        val androidEntries = parseInspectedMediaQualities(
            parsedRoot = root,
            rawOutput = "",
            subtitleRecordUrl = testUrl,
            originalUrl = testUrl,
            options = MediaInspectOptions.Android,
            getCachedContentLength = { 555_555L }
        )
        val iosEntries = parseInspectedMediaQualities(
            parsedRoot = root,
            rawOutput = "",
            subtitleRecordUrl = testUrl,
            originalUrl = testUrl,
            options = MediaInspectOptions.Ios,
            getCachedContentLength = { 555_555L }
        )
        val desktopEntries = parseInspectedMediaQualities(
            parsedRoot = root,
            rawOutput = "",
            subtitleRecordUrl = testUrl,
            originalUrl = testUrl,
            options = MediaInspectOptions.Desktop,
            getCachedContentLength = { 555_555L }
        )

        assertEquals(9_876_543L, androidEntries.single().size)
        assertEquals("Raw _u0628", androidEntries.single().videoTitle)
        assertEquals(12_345_678L, iosEntries.single().size)
        assertEquals("Raw ب", iosEntries.single().videoTitle)
        assertEquals(12_345_678L, desktopEntries.single().size)
        assertEquals("Raw ب", desktopEntries.single().videoTitle)
    }

    @Test
    fun iosChecksFullTitleAndAndroidSkipsApproxFilesize() = runBlocking {
        val root = mapOf<String, Any?>(
            "fulltitle" to "Full _u0627",
            "duration" to 10L,
            "formats" to listOf(
                mapOf<String, Any?>(
                    "format_id" to "sd",
                    "ext" to "mp4",
                    "filesize_approx" to 4_000_000L,
                    "url" to "https://cdn.example.com/sd.mp4"
                )
            )
        )

        val androidEntries = parseInspectedMediaQualities(
            parsedRoot = root,
            rawOutput = "",
            subtitleRecordUrl = testUrl,
            originalUrl = testUrl,
            options = MediaInspectOptions.Android,
            getCachedContentLength = { 777_777L }
        )
        val iosEntries = parseInspectedMediaQualities(
            parsedRoot = root,
            rawOutput = "",
            subtitleRecordUrl = testUrl,
            originalUrl = testUrl,
            options = MediaInspectOptions.Ios,
            getCachedContentLength = { 777_777L }
        )

        assertEquals(null, androidEntries.single().videoTitle)
        assertEquals(777_777L, androidEntries.single().size)
        assertEquals("Full ا", iosEntries.single().videoTitle)
        assertEquals(4_000_000L, iosEntries.single().size)
    }

    @Test
    fun hlsBitrateUsesTbrOnlyOnIosAndVbrFallbackOnDesktopAndAndroid() = runBlocking {
        val root = mapOf<String, Any?>(
            "title" to "HLS",
            "duration" to 100L,
            "formats" to listOf(
                mapOf<String, Any?>(
                    "format_id" to "hls-1",
                    "ext" to "mp4",
                    "height" to 720,
                    "width" to 1280,
                    "protocol" to "m3u8",
                    "vbr" to 1000.0,
                    "abr" to 128.0,
                    "url" to "https://cdn.example.com/master.m3u8"
                )
            )
        )

        val androidEntries = parseInspectedMediaQualities(
            parsedRoot = root,
            rawOutput = "",
            subtitleRecordUrl = testUrl,
            originalUrl = testUrl,
            options = MediaInspectOptions.Android,
            getCachedContentLength = { -1L }
        )
        val iosEntries = parseInspectedMediaQualities(
            parsedRoot = root,
            rawOutput = "",
            subtitleRecordUrl = testUrl,
            originalUrl = testUrl,
            options = MediaInspectOptions.Ios,
            getCachedContentLength = { -1L }
        )

        assertTrue(androidEntries.single().size > 0L)
        assertEquals(-1L, iosEntries.single().size)
    }

    @Test
    fun emptyFormatsFallbacksMatchPlatformContracts() = runBlocking {
        val topLevelPageAsset = mapOf<String, Any?>(
            "url" to "https://example.com/thumb.jpg",
            "ext" to "jpg"
        )
        val androidSkipped = parseInspectedMediaQualities(
            parsedRoot = topLevelPageAsset,
            rawOutput = "",
            subtitleRecordUrl = testUrl,
            originalUrl = testUrl,
            options = MediaInspectOptions.Android,
            getCachedContentLength = { 999L }
        )
        assertTrue(androidSkipped.isEmpty())

        val desktopStream = parseInspectedMediaQualities(
            parsedRoot = mapOf("title" to "Fallback", "duration" to 0L),
            rawOutput = "",
            subtitleRecordUrl = testUrl,
            originalUrl = "https://example.com/file.mp4",
            options = MediaInspectOptions.Desktop,
            getCachedContentLength = { 500_000L },
            probeDuration = { 12L },
            resolveStream = { "https://cdn.example.com/resolved.mp4" }
        )
        assertEquals("Best Quality (yt-dlp Native - MP4)", desktopStream.single().qualityLabel)
        assertEquals(12L, desktopStream.single().durationSeconds)

        val desktopDirect = parseInspectedMediaQualities(
            parsedRoot = emptyMap(),
            rawOutput = "",
            subtitleRecordUrl = testUrl,
            originalUrl = "https://example.com/audio/song.mp3?token=1",
            options = MediaInspectOptions.Desktop,
            getCachedContentLength = { 654_321L },
            probeDuration = { 25L },
            resolveStream = { null }
        )
        assertTrue(desktopDirect.single().qualityLabel.startsWith("Audio Only (MP3)"))
        assertEquals(null, desktopDirect.single().videoTitle)
        assertEquals(654_321L, desktopDirect.single().size)
        assertEquals(25L, desktopDirect.single().durationSeconds)

        val rawFallback = parseInspectedMediaQualities(
            parsedRoot = null,
            rawOutput = """WARN noise {"title":"Regex Title","duration":33.9}""",
            subtitleRecordUrl = testUrl,
            originalUrl = "https://example.com/clip.mp4",
            options = MediaInspectOptions.Desktop,
            getCachedContentLength = { -1L }
        )
        assertEquals("Regex Title", rawFallback.single().videoTitle)
        assertEquals(33L, rawFallback.single().durationSeconds)
    }

    @Test
    fun androidParserCoercesNumericStringsHandlesNullsAndBlankUrlFallback() = runBlocking {
        val json = """
            {
              "title": null,
              "duration": "95.8",
              "formats": [
                {"format_id": null, "ext": "mp4", "height": "720", "url": "https://cdn.example.com/skip.mp4"},
                {
                  "format_id": 18,
                  "ext": null,
                  "height": "720",
                  "width": "1280",
                  "vcodec": null,
                  "filesize": "2097152",
                  "url": "   ",
                  "manifest_url": "https://cdn.example.com/fallback.mp4"
                },
                {
                  "format_id": "hls-vbr",
                  "ext": "mp4",
                  "height": "360.0",
                  "protocol": "m3u8",
                  "vbr": "1000",
                  "abr": null,
                  "url": "https://cdn.example.com/360.m3u8"
                }
              ]
            }
        """.trimIndent()

        @Suppress("UNCHECKED_CAST")
        val root = MiniJson.parse(json) as Map<String, Any?>
        val entries = parseInspectedMediaQualities(
            parsedRoot = root,
            rawOutput = json,
            subtitleRecordUrl = testUrl,
            originalUrl = testUrl,
            options = MediaInspectOptions.Android,
            getCachedContentLength = { -1L }
        )

        assertEquals(2, entries.size)
        val hd = entries[0]
        assertEquals("18", hd.formatId)
        assertEquals("mp4", hd.format)
        assertEquals(2_097_152L, hd.size)
        assertEquals("https://cdn.example.com/fallback.mp4", hd.directUrl)
        assertEquals(null, hd.videoTitle)
        assertEquals(95L, hd.durationSeconds)

        val sd = entries[1]
        assertEquals("hls-vbr", sd.formatId)
        assertTrue(sd.qualityLabel.startsWith("360p"))
        assertTrue(sd.size > 0L)

        val nonObject = try { MiniJson.parse("[1,2,3]") as? Map<*, *> } catch (_: Exception) { null }
        assertEquals(null, nonObject)
        val invalid = try { MiniJson.parse("{bad") as? Map<*, *> } catch (_: Exception) { null }
        assertEquals(null, invalid)
    }

    @Test
    fun extractJsonObjectLineSkipsLogLines() {
        val output = "WARNING: foo\n{\"title\":\"ok\"}\ntrailing"
        assertEquals("{\"title\":\"ok\"}", extractJsonObjectLine(output))
        val multiline = "noise {\n\"a\":1\n} end"
        assertEquals("{\n\"a\":1\n}", extractJsonObjectLine(multiline))
    }
}
