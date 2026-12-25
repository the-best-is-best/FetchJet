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

    @Test fun legacyExactUrlStampMigratesOnlyAfterRemoteProof() = fixture { server,client,base,root ->
        val gets=AtomicInteger()
        server.createContext("/legacy.m3u8") { e ->
            val signature=e.requestURI.rawQuery.orEmpty()
            val text="#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXTINF:2,\n$base/legacy-seg/one?$signature\n#EXTINF:2,\n$base/legacy-seg/two?$signature\n#EXT-X-ENDLIST\n"
            val b=text.encodeToByteArray();e.sendResponseHeaders(200,b.size.toLong());e.responseBody.use{it.write(b)}
        }
        server.createContext("/legacy-seg/") { e ->
            val b=ByteArray(64){it.toByte()};e.responseHeaders.add("ETag","\"v1\"")
            if(e.requestMethod=="HEAD") {e.responseHeaders.add("Content-Length","64");e.sendResponseHeaders(200,-1);e.close()}
            else {gets.incrementAndGet();e.sendResponseHeaders(200,64);e.responseBody.use{it.write(b)}}
        }
        val work=root.resolve("legacy").apply{mkdirs()};val out=root.resolve("legacy.mp4")
        suspend fun pauseAfterOne(signature:String,resume:Boolean) {
            val paused=java.util.concurrent.atomic.AtomicBoolean(false)
            try {
                HlsDownloader.download(client,"$base/legacy.m3u8?signature=$signature",emptyMap(),work.path,out.path,parallel=1,
                    isCancelled={paused.get()},onProgress={_,got,_,_->if(got>0)paused.set(true)},resumeTask=resume)
            } catch (_:CancellationException) { }
            assertFalse(out.exists())
        }
        pauseAfterOne("old",false)
        assertEquals(1,gets.get())
        val record=work.walkTopDown().single{it.name=="seg000000.ts.verified"}
        val file=work.walkTopDown().single{it.name=="seg000000.ts"}
        val original=file.readBytes().toList();val stable=record.readText();val parts=stable.split(' ')
        fun sha(text:String)=java.security.MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).joinToString(""){"%02x".format(it)}
        val legacy=sha("$base/legacy-seg/one?signature=old \"v1\" 64")
        assertTrue(legacy!=parts[2]);record.writeText("${parts[0]} ${parts[1]} $legacy ${parts[3]}")
        gets.set(0);pauseAfterOne("old",true)
        assertEquals(0,gets.get());assertEquals(stable,record.readText());assertEquals(original,file.readBytes().toList())
        gets.set(0);pauseAfterOne("new",true)
        assertEquals(0,gets.get());assertEquals(stable,record.readText());assertEquals(original,file.readBytes().toList())
    }

    @Test fun changedRenditionInitKeyOrValidatorKeepsSavedHlsParts() = fixture { server,client,base,root ->
        val variant = java.util.concurrent.atomic.AtomicReference("original")
        val gets = AtomicInteger()
        server.createContext("/identity.m3u8") { e ->
            val mode = variant.get()
            val signature = e.requestURI.rawQuery.orEmpty().split('&').first { it.startsWith("signature=") }
            val key = if (mode == "encrypted-original" || mode == "changed-key") {
                val keyName = if (mode == "changed-key") "second" else "first"
                "#EXT-X-KEY:METHOD=AES-128,URI=\"$base/identity-key/$keyName?$signature\",IV=0x00000000000000000000000000000001\n"
            } else ""
            val init = if (mode == "changed-init") "initial2" else "initial1"
            val seq = if (mode == "changed-sequence") 6 else 5
            val text = "#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:$seq\n" +
                key + "#EXT-X-MAP:URI=\"$base/identity-seg/$init?$signature\"\n" +
                "#EXTINF:2,\n$base/identity-seg/one?$signature\n#EXTINF:2,\n$base/identity-seg/two?$signature\n#EXT-X-ENDLIST\n"
            val b = text.encodeToByteArray()
            e.sendResponseHeaders(200,b.size.toLong()); e.responseBody.use { it.write(b) }
        }
        server.createContext("/identity-seg/") { e ->
            val mode = variant.get()
            val b = ByteArray(if (mode == "changed-length") 96 else 64) { it.toByte() }
            e.responseHeaders.add("ETag", if (mode == "changed-etag") "\"v2\"" else "\"v1\"")
            if (e.requestMethod == "HEAD") {
                e.responseHeaders.add("Content-Length", b.size.toString()); e.sendResponseHeaders(200,-1); e.close()
            } else {
                gets.incrementAndGet(); e.sendResponseHeaders(200,b.size.toLong()); e.responseBody.use { it.write(b) }
            }
        }
        server.createContext("/identity-key/") { e ->
            gets.incrementAndGet(); val b=ByteArray(16){1}; e.sendResponseHeaders(200,16); e.responseBody.use{it.write(b)}
        }
        fun snapshot(dir: java.io.File) = dir.walkTopDown().filter { it.isFile }.associate { it.relativeTo(dir).path to it.readBytes().toList() }
        for (change in listOf("changed-rendition","changed-init","changed-sequence","changed-key","changed-etag","changed-length")) {
            variant.set(if (change == "changed-key") "encrypted-original" else "original")
            val work = root.resolve(change).apply { mkdirs() }; val out = root.resolve("$change.mp4")
            val oldUrl="$base/identity.m3u8?itag=137&signature=old"
            val paused = java.util.concurrent.atomic.AtomicBoolean(false)
            try {
                HlsDownloader.download(client,oldUrl,emptyMap(),work.path,out.path,parallel=1,
                    isCancelled={paused.get()}, onProgress={_,got,_,_-> if(got>0)paused.set(true)})
            } catch (_: CancellationException) { }
            val saved=snapshot(work)
            assertTrue(saved.keys.any { it.endsWith(".ts") }, change)
            assertFalse(out.exists())
            variant.set(change); gets.set(0)
            val itag=if(change=="changed-rendition")136 else 137
            val failure=assertFailsWith<IllegalStateException> {
                HlsDownloader.download(client,"$base/identity.m3u8?itag=$itag&signature=new",emptyMap(),work.path,out.path,
                    parallel=1,resumeTask=true)
            }
            assertTrue(failure.message.orEmpty().isNotBlank(),change)
            assertEquals(0,gets.get(),change)
            assertEquals(saved,snapshot(work),change)
            assertFalse(out.exists())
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
