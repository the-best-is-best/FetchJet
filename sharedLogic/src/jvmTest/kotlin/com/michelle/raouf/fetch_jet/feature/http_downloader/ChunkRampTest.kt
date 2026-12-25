package com.michelle.raouf.fetch_jet.feature.http_downloader

import com.michelle.raouf.fetch_jet.domain.model.DownloadChunk
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChunkRampTest {
    private val mb=1024L*1024

    private fun chunks(size:Long, saved:Long)=List(4){i->
        DownloadChunk(i,i*size,(i+1)*size-1,saved)
    }

    @Test fun fourResumedPiecesKeepSpareWorkersUntilTunerClimbs()=runBlocking {
        val length=64*mb
        var now=0L
        val manifest=chunks(16*mb,2*mb).joinToString("\n") { "${it.chunkIndex} ${it.startByte} ${it.endByte}" }
        val resumed=assertNotNull(ChunkLayout.fromManifest(manifest,length){2*mb})
        val tuner=ConnectionTuner(8,4)
        val layout=ChunkLayout(resumed,"resume",HostLimits{now},{now},tuner)
        val active=List(4){assertNotNull(layout.next())}
        assertNull(layout.next())
        assertTrue(layout.hasPending(),"idle workers must wait for the tuner while resumed ranges can split")
        layout.tune(now,layout.total(),length)
        active.forEach { it.downloaded+=mb/2 }
        val saved=layout.total()
        now=ConnectionTuner.WINDOW_MS
        layout.tune(now,saved,length)
        assertEquals(8,tuner.cap)
        repeat(4){assertNotNull(layout.next())}
        assertNull(layout.next())
        val actual=layout.snapshot()
        assertEquals(8,actual.count{it.isActive})
        assertEquals(saved,actual.sumOf{it.downloadedBytes})
        assertEquals(0L,actual.first().startByte)
        assertEquals(length-1,actual.last().endByte)
        assertTrue(actual.zipWithNext().all{(a,b)->a.endByte+1==b.startByte})
        assertEquals(8,actual.map{it.chunkIndex}.distinct().size)
    }

    @Test fun noPollingWhenRemainingAreTooSmallOrCannotSplit()=runBlocking {
        for((input,split) in listOf(chunks(mb,0L) to true,chunks(16*mb,2*mb) to false)){
            val tuner=ConnectionTuner(8,4)
            val layout=ChunkLayout(input,"tail",HostLimits{0L},{0L},tuner,allowSplit=split)
            repeat(4){assertNotNull(layout.next())}
            assertNull(layout.next())
            assertFalse(layout.hasPending(),"truly exhausted spare workers can exit")
        }
    }

    @Test fun realHttpResumeReachesMoreThanFourConnectionsWithoutRefetchingSavedBytes()=runBlocking {
        val size=32*1024*1024
        val pieceSize=size/4
        val saved=1024*1024
        val body=kotlin.random.Random(442).nextBytes(size)
        val root=kotlin.io.path.createTempDirectory("fj-chunk-ramp-").toFile()
        val cache=root.resolve("cache").apply{mkdir()}
        val final=root.resolve("result.bin")
        val path=cache.resolve("resume.bin")
        val initial=List(4){i->DownloadChunk(i,(i*pieceSize).toLong(),((i+1)*pieceSize-1).toLong(),saved.toLong())}
        cache.resolve("resume.bin.chunks").writeText(initial.joinToString("\n"){"${it.chunkIndex} ${it.startByte} ${it.endByte}"})
        initial.forEach { p->cache.resolve("resume.bin.part${p.chunkIndex}").writeBytes(body.copyOfRange(p.startByte.toInt(),p.startByte.toInt()+saved)) }
        val server=com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1",0),64)
        val pool=java.util.concurrent.Executors.newFixedThreadPool(32)
        server.executor=pool
        val active=java.util.concurrent.atomic.AtomicInteger()
        val peak=java.util.concurrent.atomic.AtomicInteger()
        val starts=java.util.concurrent.ConcurrentLinkedQueue<Int>()
        server.createContext("/data"){exchange->
            val range=Regex("""bytes=(\d+)-(\d+)""").matchEntire(exchange.requestHeaders.getFirst("Range").orEmpty())
            if(range==null){exchange.sendResponseHeaders(400,-1);exchange.close()} else {
                val start=range.groupValues[1].toInt()
                val end=range.groupValues[2].toInt()
                starts.add(start)
                val count=active.incrementAndGet()
                peak.updateAndGet{maxOf(it,count)}
                try{
                    exchange.responseHeaders.add("Content-Range","bytes $start-$end/$size")
                    exchange.responseHeaders.add("Accept-Ranges","bytes")
                    exchange.sendResponseHeaders(206,(end-start+1).toLong())
                    var cursor=start
                    while(cursor<=end){
                        val count=minOf(64*1024,end-cursor+1)
                        exchange.responseBody.write(body,cursor,count)
                        exchange.responseBody.flush()
                        cursor+=count
                        Thread.sleep(85)
                    }
                }catch(_:java.io.IOException){}finally{active.decrementAndGet();exchange.close()}
            }
        }
        server.start()
        val url="http://127.0.0.1:${server.address.port}/data"
        val engine=HttpChunkDownloader()
        val id="ramp-"+System.nanoTime()
        try{
            engine.enqueueTask(com.michelle.raouf.fetch_jet.domain.model.DownloadTask(id,url,final.name,root.path,
                com.michelle.raouf.fetch_jet.domain.model.EngineType.HTTP_DIRECT))
            assertTrue(engine.connectionsAreAuto(id))
            val hash=java.security.MessageDigest.getInstance("SHA-256").digest(body).joinToString(""){"%02x".format(it)}
            kotlinx.coroutines.withTimeout(60_000){
                engine.downloadParallelChunks(id,url,path.path,final.path,size.toLong(),serverChecksum=ServerChecksum("sha256",hash,"X-Checksum-Sha256"))
            }
            assertTrue(peak.get()>4,"peak active connections was ${peak.get()}")
            assertTrue(starts.none { at->initial.any{p->at.toLong()>=p.startByte&&at.toLong()<p.startByte+saved} })
            assertTrue(final.readBytes().contentEquals(body))
            println("Actual four-part HTTP resume: peak ${peak.get()} connections, ${starts.size} range requests, all bytes identical.")
        }finally{
            engine.cancel(id)
            server.stop(0)
            pool.shutdownNow()
            if(root.canonicalFile.parentFile==java.io.File(System.getProperty("java.io.tmpdir")).canonicalFile&&root.name.startsWith("fj-chunk-ramp-"))
                root.deleteRecursively()
        }
    }

}
