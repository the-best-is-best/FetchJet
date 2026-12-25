package com.michelle.raouf.fetch_jet.core.network

import com.sun.net.httpserver.HttpServer
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel
import okio.Path.Companion.toPath
import kotlinx.coroutines.withTimeout
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PieceDownloaderTest {
    private fun fixture(test: suspend (HttpServer, HttpClient, String, java.io.File) -> Unit) = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val client = HttpClient(OkHttp)
        val root = createTempDirectory("fj-piece-").toFile()
        try {
            server.start()
            test(server, client, "http://127.0.0.1:${server.address.port}", root)
        } finally {
            client.close()
            server.stop(0)
            root.deleteRecursively()
        }
    }

    @Test
    fun sameRejectedLinkAbortsWithoutRetryStormOrPublishing() = fixture { server, client, base, root ->
        val requests = AtomicInteger()
        val refresh = AtomicInteger()
        val total = 128 * 1024
        server.createContext("/media") { e ->
            requests.incrementAndGet()
            if (e.requestHeaders.getFirst("Range") == "bytes=0-0") {
                e.responseHeaders.add("ETag", "\"v1\"")
                e.responseHeaders.add("Content-Range", "bytes 0-0/$total")
                e.sendResponseHeaders(206, 1)
                e.responseBody.use { it.write(byteArrayOf(0)) }
            } else {
                e.sendResponseHeaders(403, -1)
                e.close()
            }
        }
        val url = "$base/media?token=old"
        val out = root.resolve("output.bin")
        assertFailsWith<PieceDownloader.ExpiredLinkException> {
            withTimeout(10_000) {
                PieceDownloader(client).download({ force -> if (force) refresh.incrementAndGet(); url },
                    emptyMap(), root.resolve("parts").path, out.path, totalLength=total.toLong(), connections=1) {}
            }
        }
        assertEquals(1, refresh.get())
        assertTrue(requests.get() in 2..4, "Unexpected repeat requests: ${requests.get()}")
        assertFalse(out.exists())
    }

    @Test
    fun validRenewalResumesButChangedValidatorRefuses() = fixture { server, client, base, root ->
        val bytes = ByteArray(128 * 1024) { (it % 251).toByte() }
        for (changed in listOf(false, true)) {
            val path = if (changed) "/changed" else "/valid"
            val freshGets = AtomicInteger()
            val refresh = AtomicInteger()
            server.createContext(path) { e ->
                val range = e.requestHeaders.getFirst("Range") ?: ""
                val refreshed = e.requestURI.rawQuery == "token=new"
                if (!refreshed && range != "bytes=0-0") {
                    e.sendResponseHeaders(410, -1); e.close()
                } else {
                    if (range != "bytes=0-0") freshGets.incrementAndGet()
                    val rangeParts = range.removePrefix("bytes=").split('-')
                    val first = rangeParts[0].toInt(); val last = rangeParts[1].toInt()
                    val body = bytes.copyOfRange(first, last + 1)
                    e.responseHeaders.add("ETag", if (refreshed && changed) "\"v2\"" else "\"v1\"")
                    e.responseHeaders.add("Content-Range", "bytes $first-$last/${bytes.size}")
                    e.sendResponseHeaders(206, body.size.toLong()); e.responseBody.use { it.write(body) }
                }
            }
            val out = root.resolve("${changed}.bin")
            suspend fun download() = withTimeout(12_000) {
                PieceDownloader(client).download({ force ->
                    if (force) { refresh.incrementAndGet(); "$base$path?token=new" } else "$base$path?token=old"
                },emptyMap(),root.resolve("parts-$changed").path,out.path,totalLength=bytes.size.toLong(),connections=1){}
            }
            if (changed) {
                assertFailsWith<PieceDownloader.ExpiredLinkException> { download() }
                assertEquals(0,freshGets.get()); assertFalse(out.exists())
            } else {
                download(); assertTrue(out.readBytes().contentEquals(bytes)); assertTrue(freshGets.get()>0)
            }
            assertEquals(1,refresh.get())
        }
    }

    @Test
    fun shorterValidRangesAndOneWrongRangeStillProduceExactBytes() = fixture { server,client,base,root ->
        val bytes=ByteArray(128*1024){(it%251).toByte()};val starts=java.util.concurrent.ConcurrentLinkedQueue<Int>()
        val invalidOnce=java.util.concurrent.atomic.AtomicBoolean(true)
        server.createContext("/capped") { e ->
            val range=e.requestHeaders.getFirst("Range").removePrefix("bytes=").split('-')
            val first=range[0].toInt();val requestedEnd=range[1].toInt()
            val probe=first==0&&requestedEnd==0
            if(!probe)starts.add(first)
            val wrong=!probe&&invalidOnce.compareAndSet(true,false)
            val start=if(wrong)first+1 else first;val last=minOf(requestedEnd,start+8191)
            val body=bytes.copyOfRange(start,last+1)
            e.responseHeaders.add("ETag","\"v1\"");e.responseHeaders.add("Content-Range","bytes $start-$last/${bytes.size}")
            e.sendResponseHeaders(206,body.size.toLong());e.responseBody.use{it.write(body)}
        }
        val out=root.resolve("capped.bin")
        withTimeout(20_000) {PieceDownloader(client).download({"$base/capped"},emptyMap(),root.resolve("parts").path,out.path,connections=1){}}
        assertEquals(listOf(0)+ (0..15).map{it*8192},starts.toList())
        assertTrue(out.readBytes().contentEquals(bytes))
    }

    @Test
    fun emptyRangesDoNotSpinWithoutProgress() = fixture { server,client,base,root ->
        val total=128*1024;val attempts=AtomicInteger()
        server.createContext("/empty") { e ->
            val range=e.requestHeaders.getFirst("Range")
            e.responseHeaders.add("ETag","\"v1\"")
            if(range=="bytes=0-0") {
                e.responseHeaders.add("Content-Range","bytes 0-0/$total");e.sendResponseHeaders(206,1);e.responseBody.use{it.write(byteArrayOf(0))}
            } else {
                attempts.incrementAndGet();e.responseHeaders.add("Content-Range","bytes 0-8191/$total");e.sendResponseHeaders(206,-1);e.close()
            }
        }
        val out=root.resolve("empty.bin")
        assertFailsWith<kotlinx.coroutines.TimeoutCancellationException> {
            withTimeout(2500) {PieceDownloader(client).download({"$base/empty"},emptyMap(),root.resolve("empty-parts").path,out.path,connections=1){}}
        }
        assertTrue(attempts.get() in 1..3,"Empty media responses retried without backoff: ${attempts.get()}")
        println("Empty media responses with backoff: ${attempts.get()}")
        assertFalse(out.exists())
    }

    @Test
    fun refreshedContentSelectorCannotMixTwoFilesWithTheSameTagAndLength() = fixture { server,client,base,root ->
        val a=ByteArray(128*1024){(it%251).toByte()};val b=ByteArray(a.size){42}
        val newBodyGets=AtomicInteger()
        server.createContext("/selected") { e ->
            val query=e.requestURI.rawQuery.orEmpty();val other=query.contains("file=B")
            val range=e.requestHeaders.getFirst("Range").removePrefix("bytes=").split('-')
            val first=range[0].toInt();val requestedEnd=range[1].toInt();val probe=first==0&&requestedEnd==0
            if (!other && !probe && first>0) {e.sendResponseHeaders(403,-1);e.close()}
            else {
                if(other&&!probe)newBodyGets.incrementAndGet()
                val last=if(probe)0 else minOf(requestedEnd,first+8191)
                val data=(if(other)b else a).copyOfRange(first,last+1)
                e.responseHeaders.add("ETag","\"same-tag\"")
                e.responseHeaders.add("Content-Range","bytes $first-$last/${a.size}")
                e.sendResponseHeaders(206,data.size.toLong());e.responseBody.use{it.write(data)}
            }
        }
        val out=root.resolve("mixed.bin")
        val result=runCatching {
            withTimeout(15_000) { PieceDownloader(client).download({force->
                if(force)"$base/selected?file=B&token=new" else "$base/selected?file=A&token=old"
            },emptyMap(),root.resolve("media").path,out.path,connections=1){} }
        }
        if(result.isSuccess) {
            assertTrue(out.readBytes().contentEquals(a.copyOfRange(0,8192)+b.copyOfRange(8192,b.size)))
            kotlin.test.fail("Confirmed mixed file published: 8192 bytes from A and remaining bytes from B")
        }
        assertTrue(result.exceptionOrNull() is PieceDownloader.ExpiredLinkException)
        assertEquals(0,newBodyGets.get());assertFalse(out.exists())
        val part=root.listFiles().orEmpty().single{it.name.endsWith(".part0")}
        assertTrue(part.readBytes().contentEquals(a.copyOf(8192)))
    }

    @Test
    fun invalidSavedMediaMapDoesNotReassignOrDeleteVerifiedPart() = fixture { server, client, base, root ->
        val bytes = ByteArray(128 * 1024) { (it % 251).toByte() }
        val bodyRequests = AtomicInteger()
        server.createContext("/saved-map") { e ->
            val range = e.requestHeaders.getFirst("Range").removePrefix("bytes=").split('-')
            val first = range[0].toInt()
            val end = range[1].toInt()
            val probe = first == 0 && end == 0
            if (!probe) bodyRequests.incrementAndGet()
            if (first > 0) {
                e.sendResponseHeaders(403, -1)
                e.close()
            } else {
                val last = if (probe) 0 else minOf(end, 8191)
                val body = bytes.copyOfRange(first, last + 1)
                e.responseHeaders.add("ETag", "\"v1\"")
                e.responseHeaders.add("Content-Range", "bytes $first-$last/${bytes.size}")
                e.sendResponseHeaders(206, body.size.toLong())
                e.responseBody.use { it.write(body) }
            }
        }
        val url = "$base/saved-map"
        val out = root.resolve("output.bin")
        val partBase = root.resolve("media").path
        assertFailsWith<PieceDownloader.ExpiredLinkException> {
            withTimeout(15_000) {
                PieceDownloader(client).download({ url }, emptyMap(), partBase, out.path, connections = 1) {}
            }
        }
        val part = root.listFiles().orEmpty().single { it.name.endsWith(".part0") }
        val manifest = root.listFiles().orEmpty().single { it.name.endsWith(".chunks") }
        assertTrue(part.readBytes().contentEquals(bytes.copyOf(8192)))
        val saved = part.readBytes()
        val before = bodyRequests.get()
        for (bad in listOf("0 0 8191", "0 0 8191\n0 8192 131071", "0 0 8191\n1 8191 131071")) {
            manifest.writeText(bad)
            assertFailsWith<IllegalStateException> {
                withTimeout(15_000) {
                    PieceDownloader(client).download({ url }, emptyMap(), partBase, out.path, connections = 1) {}
                }
            }
            assertEquals(before, bodyRequests.get())
            assertTrue(part.readBytes().contentEquals(saved))
            assertEquals(bad, manifest.readText())
            assertFalse(out.exists())
        }
    }

    @Test
    fun assemblyCancellationPreservesOriginalPartsAndRetryWritesExactBytes() = runBlocking {
        val root = createTempDirectory("fj-assembly-").toFile()
        try {
            val a = ByteArray(512 * 1024) { 17 }
            val b = ByteArray(512 * 1024) { (it % 251).toByte() }
            val first = root.resolve("media.part0").apply { writeBytes(a) }
            val second = root.resolve("media.part1").apply { writeBytes(b) }
            val out = root.resolve("stream.tmp")
            val parts = listOf(0 to a.size.toLong(), 1 to b.size.toLong())
            val total = a.size.toLong() + b.size
            val paths: (Int) -> okio.Path = { if (it == 0) first.path.toPath() else second.path.toPath() }
            val reached = java.util.concurrent.atomic.AtomicBoolean(false)
            kotlinx.coroutines.coroutineScope {
                val job = launch {
                    val self = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]!!
                    assembleMediaParts(parts, { index ->
                        if (index == 1) {
                            reached.set(true)
                            self.cancel()
                        }
                        paths(index)
                    }, out.path.toPath(), total)
                }
                job.join()
                assertTrue(job.isCancelled)
            }
            assertTrue(reached.get())
            assertTrue(out.length() < total)
            assertTrue(first.readBytes().contentEquals(a))
            assertTrue(second.readBytes().contentEquals(b))
            assembleMediaParts(parts, paths, out.path.toPath(), total)
            assertTrue(out.readBytes().contentEquals(a + b))
            second.writeBytes(b.copyOf(100))
            assertFailsWith<IllegalStateException> { assembleMediaParts(parts, paths, out.path.toPath(), total) }
            assertTrue(first.readBytes().contentEquals(a))
            assertTrue(second.readBytes().contentEquals(b.copyOf(100)))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun directResourceKeyKeepsSelectorsAndOnlyIgnoresKnownCredentials() {
        val key: (String) -> String = { com.michelle.raouf.fetch_jet.feature.http_downloader.httpResourceKey(it) }
        val base="https://example.test:443/download"
        assertEquals(key(base),key("$base?signature=old&token=abc"))
        assertEquals(key("$base?file=A&signature=old"),key("$base?file=A&signature=new"))
        assertTrue(key("$base?file=A&token=old")!=key("$base?file=B&token=new"))
        assertTrue(key("$base?e=video")!=key("$base?e=audio"))
        assertTrue(key("$base?id=1")!=key("https://other.test:443/download?id=1"))
    }
}
