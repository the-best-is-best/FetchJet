package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.sun.net.httpserver.HttpServer
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HlsReliabilityTest {
    private fun fixture(test: suspend (HttpServer, HttpClient, String, java.io.File) -> Unit) = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
        val client = HttpClient(OkHttp)
        val root = createTempDirectory("fj-hls-reliability-").toFile()
        try {
            server.start()
            test(server,client,"http://127.0.0.1:"+server.address.port,root)
        } finally {
            client.close()
            server.stop(0)
            root.deleteRecursively()
        }
    }

    private fun HttpServer.playlist(path: String, body: String) {
        createContext(path) { exchange ->
            val bytes=body.trimIndent().encodeToByteArray()
            exchange.sendResponseHeaders(200,bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
    }

    @Test fun malformedMasterDoesNotStealNextRendition() = fixture { server,client,base,_ ->
        server.playlist("/master.m3u8","""
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=9000000,RESOLUTION=3840x2160
            #EXT-X-STREAM-INF:BANDWIDTH=200000,RESOLUTION=320x180
            small.m3u8
        """)
        val actual=HlsDownloader.listVariants(client,"$base/master.m3u8",emptyMap())
        assertEquals(listOf(180),actual.map { it.height })
        assertEquals(listOf("$base/small.m3u8"),actual.map { it.url })
    }

    @Test fun renditionOnlyAndMalformedMastersFailClearlyInBothPaths() = fixture { server,client,base,root ->
        server.playlist("/empty.m3u8","""
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",URI="audio.m3u8"
        """)
        server.playlist("/missing.m3u8","""
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=200000
        """)
        for(path in listOf("empty","missing")) {
            val url="$base/$path.m3u8"
            val error=assertFailsWith<Exception> { HlsDownloader.listVariants(client,url,emptyMap()) }
            assertTrue(error.message.orEmpty().contains("no streams",true))
            val out=root.resolve("$path.mp4")
            assertFailsWith<Exception> { HlsDownloader.download(client,url,emptyMap(),root.resolve(path).path,out.path) }
            assertFalse(out.exists())
        }
        server.playlist("/media.m3u8","#EXTM3U\n#EXTINF:2,\nseg.ts\n#EXT-X-ENDLIST")
        assertEquals("$base/media.m3u8",HlsDownloader.listVariants(client,"$base/media.m3u8",emptyMap()).single().url)
        server.playlist("/valid.m3u8","#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=100,RESOLUTION=320x180\nlow.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=200,RESOLUTION=640x360\nhigh.m3u8")
        assertEquals(listOf(360,180),HlsDownloader.listVariants(client,"$base/valid.m3u8",emptyMap()).map { it.height })
    }

    @Test fun transientAesKeyFailureRetriesWithoutDownloadingSegmentsBeforeKey() = fixture { server,client,base,root ->
        server.playlist("/encrypted.m3u8","#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n#EXTINF:2,\nseg.ts\n#EXT-X-ENDLIST")
        val keys=AtomicInteger()
        val segments=AtomicInteger()
        val key=ByteArray(16){it.toByte()}
        server.createContext("/key.bin") { exchange ->
            if(keys.incrementAndGet()==1){
                exchange.responseHeaders.add("Retry-After","1")
                exchange.sendResponseHeaders(503,-1)
                exchange.close()
            } else {
                exchange.sendResponseHeaders(200,key.size.toLong())
                exchange.responseBody.use { it.write(key) }
            }
        }
        server.createContext("/seg.ts") { exchange ->
            segments.incrementAndGet()
            exchange.sendResponseHeaders(500,-1)
            exchange.close()
        }
        var paused=false
        val output=root.resolve("out.mp4")
        try {
            val completed=HlsDownloader.download(client,"$base/encrypted.m3u8",emptyMap(),root.resolve("work").path,output.path,
                isCancelled={paused},onProgress={_,_,_,_->paused=true})
            assertFalse(completed)
        } catch (_: CancellationException) {}
        assertEquals(2,keys.get())
        assertEquals(0,segments.get())
        assertTrue(paused)
        assertFalse(output.exists())
        assertTrue(root.walkTopDown().any { it.isFile&&it.name=="key0.bin"&&it.readBytes().contentEquals(key) })
    }

    @Test fun permanentOrExcessiveRetryAndInvalidKeysAreNotRetried() = fixture { server,client,base,root ->
        for ((path,status) in listOf("denied" to 403,"busy" to 429,"invalid" to 200)) {
            val keys=AtomicInteger()
            server.playlist("/$path.m3u8","#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"$path.key\"\n#EXTINF:2,\nseg.ts\n#EXT-X-ENDLIST")
            server.createContext("/$path.key") { exchange ->
                keys.incrementAndGet()
                if (status==429) exchange.responseHeaders.add("Retry-After","120")
                if (status==200) {
                    exchange.sendResponseHeaders(200,15)
                    exchange.responseBody.use { it.write(ByteArray(15)) }
                } else {
                    exchange.sendResponseHeaders(status,-1)
                    exchange.close()
                }
            }
            val out=root.resolve("$path.mp4")
            assertFailsWith<Exception> { HlsDownloader.download(client,"$base/$path.m3u8",emptyMap(),root.resolve(path).path,out.path) }
            assertEquals(1,keys.get(),path)
            assertFalse(out.exists())
        }
    }

    @Test fun pauseDuringKeyBackoffDoesNotWaitForServerDelay() = fixture { server,client,base,root ->
        server.playlist("/paused.m3u8","#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"paused.key\"\n#EXTINF:2,\nseg.ts\n#EXT-X-ENDLIST")
        val keys=AtomicInteger()
        server.createContext("/paused.key") { exchange ->
            keys.incrementAndGet()
            exchange.responseHeaders.add("Retry-After","5")
            exchange.sendResponseHeaders(503,-1)
            exchange.close()
        }
        val out=root.resolve("paused.mp4")
        val e=assertFailsWith<CancellationException> {
            kotlinx.coroutines.withTimeout(2500) {
                HlsDownloader.download(client,"$base/paused.m3u8",emptyMap(),root.resolve("paused").path,out.path,
                    isCancelled={keys.get()>0})
            }
        }
        assertFalse(e is kotlinx.coroutines.TimeoutCancellationException)
        assertEquals(1,keys.get())
        assertFalse(out.exists())
    }


    @Test fun encryptedHlsRecoveredVideoMatchesAllReferenceFrames() = fixture { server,client,base,root ->
        org.junit.Assume.assumeTrue("Opt-in real FFmpeg integration",System.getenv("FETCHJET_RUN_HLS_MEDIA_TEST")=="1")
        val ffmpeg=checkNotNull(getExistingFfmpegBinary()?.absolutePath ?: "ffmpeg".takeIf { isSystemFfmpegInstalled() }) { "Existing FFmpeg required" }
        fun ff(vararg args:String):String {
            val p=ProcessBuilder(listOf(ffmpeg,"-y","-hide_banner","-loglevel","error")+args)
                .directory(root).redirectErrorStream(true).start()
            val text=p.inputStream.bufferedReader().readText()
            check(p.waitFor()==0) { text.takeLast(1000) }
            return text
        }
        val key=ByteArray(16){it.toByte()}
        root.resolve("local-key.bin").writeBytes(key)
        root.resolve("keyinfo.txt").writeText("$base/key.bin\n"+root.resolve("local-key.bin").absolutePath+"\n00000000000000000000000000000000\n")
        ff("-f","lavfi","-i","testsrc=size=96x64:rate=5:duration=3","-an","-c:v","libx264","-g","5","-pix_fmt","yuv420p","reference.mp4")
        ff("-i","reference.mp4","-c","copy","-f","hls","-hls_time","1","-hls_playlist_type","vod",
            "-hls_key_info_file","keyinfo.txt","-hls_segment_filename","segment-%d.ts","vod.m3u8")
        val attempts=AtomicInteger()
        server.createContext("/key.bin") { exchange ->
            if(attempts.incrementAndGet()==1) {
                exchange.responseHeaders.add("Retry-After","1")
                exchange.sendResponseHeaders(503,-1)
                exchange.close()
            } else {
                exchange.sendResponseHeaders(200,key.size.toLong())
                exchange.responseBody.use { it.write(key) }
            }
        }
        server.createContext("/") { exchange ->
            val name=exchange.requestURI.path.substringAfterLast('/')
            val file=root.resolve(name)
            if(name.matches(Regex("""(?:vod\.m3u8|segment-\d+\.ts)"""))&&file.isFile){
                val bytes=file.readBytes()
                exchange.sendResponseHeaders(200,bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            } else {
                exchange.sendResponseHeaders(404,-1)
                exchange.close()
            }
        }
        val out=root.resolve("recovered.mp4")
        assertTrue(HlsDownloader.download(client,"$base/vod.m3u8",emptyMap(),root.resolve("work").path,out.path))
        assertEquals(2,attempts.get())
        val expected=ff("-i","reference.mp4","-map","0:v:0","-f","framemd5","-").lineSequence().filter { it.isNotBlank()&&!it.startsWith("#") }.map { it.substringAfterLast(',').trim() }.toList()
        val actual=ff("-i","recovered.mp4","-map","0:v:0","-f","framemd5","-").lineSequence().filter { it.isNotBlank()&&!it.startsWith("#") }.map { it.substringAfterLast(',').trim() }.toList()
        assertEquals(15,expected.size)
        assertEquals(expected,actual)
        println("HLS actual encrypted video: 2 key attempts; all 15 decoded frames matched reference.")
    }

}
