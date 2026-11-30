package com.michelle.raouf.fetch_jet.feature.media_extractor

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HlsSeparateAudioTest {

    @Test
    fun streamInsideAPlayerPageLink() {
        assertEquals(
            "https://cdn.example/m3u8s/a.m3u8",
            MediaUrls.streamInside("https://site.example/player?format=hls&manifest=https%3A%2F%2Fcdn.example%2Fm3u8s%2Fa.m3u8")
        )
        assertNull(MediaUrls.streamInside("https://site.example/watch?v=abc"))
        assertNull(MediaUrls.streamInside("https://cdn.example/a.m3u8"))
    }

    /** FETCHJET_HLS_URL = a master playlist with separate audio, FETCHJET_HLS_OUT = a work folder. */
    @Test
    fun downloadsAndMergesTheSeparateAudio() = runBlocking {
        val url = System.getenv("FETCHJET_HLS_URL") ?: return@runBlocking
        val out = File(System.getenv("FETCHJET_HLS_OUT")!!).apply { mkdirs() }
        val client = HttpClient(OkHttp)
        val variant = HlsDownloader.listVariants(client, url, emptyMap()).first()
        assertTrue(variant.audioUrl!!.endsWith("audio.m3u8"))
        val cases = listOf(
            Triple("picked.mp4", variant.url, variant.audioUrl),
            Triple("master.mp4", url, null)
        )
        for ((name, link, audio) in cases) {
            val steps = mutableListOf<String>()
            val done = HlsDownloader.download(
                client, link, emptyMap(), File(out, "$name.work").path, File(out, name).path,
                audioUrl = audio, onStep = { steps.add(it) }
            )
            assertTrue(done)
            assertEquals(listOf("Downloading video (1/2)", "Downloading audio (2/2)"), steps)
        }
        client.close()
    }
}
