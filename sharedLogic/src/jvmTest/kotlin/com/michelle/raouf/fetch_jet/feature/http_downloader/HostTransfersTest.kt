package com.michelle.raouf.fetch_jet.feature.http_downloader

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class HostTransfersTest {
    private val url = "https://cdn.example/video"
    private var revision = 0
    private val hosts = HostTransfers { revision }

    @Test
    fun sharedLimitAndFairnessAcrossEngines() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        var peak = 0
        var active = 0
        val jobs = List(32) { index ->
            val owner = if (index < 16) "hls" else "http"
            launch(start = CoroutineStart.UNDISPATCHED) {
                hosts.transfer("$url/$index", owner, 4, hls = owner == "hls") {
                    order.add(owner)
                    peak = maxOf(peak, ++active)
                    release.await()
                    delay(10)
                    active--
                }
            }
        }
        assertEquals(4, active)
        release.complete(Unit)
        withTimeout(3000) { jobs.forEach { it.join() } }
        assertEquals(4, peak)
        assertEquals(16, order.count { it == "http" })
        assertTrue(order.take(12).count { it == "http" } >= 4, order.toString())
    }

    @Test
    fun cancellationReleasesQueuedAndRunningRequests() = runBlocking {
        val held = CompletableDeferred<Unit>()
        val running = launch(start = CoroutineStart.UNDISPATCHED) {
            hosts.transfer(url, "first", 1) { held.await() }
        }
        val waiting = launch(start = CoroutineStart.UNDISPATCHED) {
            hosts.transfer(url, "second", 1) { error("cancelled waiter ran") }
        }
        waiting.cancelAndJoin()
        val next = async(start = CoroutineStart.UNDISPATCHED) { hosts.transfer(url, "third", 1) { 42 } }
        running.cancelAndJoin()
        assertEquals(42, withTimeout(1000) { next.await() })
    }

    @Test
    fun busyResponseSlowsOnlyThatHostAndWakesExistingWaiters() = runBlocking {
        val start = CompletableDeferred<Unit>()
        val busy = List(4) {
            async(start = CoroutineStart.UNDISPATCHED) {
                assertFailsWith<ServerBusyException> {
                    hosts.transfer(url, "first", 16, true) {
                        start.await()
                        throw ServerBusyException("503", 250)
                    }
                }
            }
        }
        val queued = async(start = CoroutineStart.UNDISPATCHED) {
            hosts.transfer("https://cdn.example/audio", "other", 16, true) { it }
        }
        val began = System.nanoTime()
        start.complete(Unit)
        busy.awaitAll()
        assertEquals(4, hosts.transfer("https://other.example/video", "other", 16, true) { it })
        assertTrue(!queued.isCompleted)
        assertEquals(2, withTimeout(2000) { queued.await() })
        assertTrue((System.nanoTime() - began) / 1_000_000 >= 245)
        assertEquals(2, hosts.transfer("$url?next", "second", 16, true) { it })
        revision++
        assertEquals(4, hosts.transfer(url, "third", 16, true) { it })
    }

    @Test
    fun recoveredCapacityStaysUnderTheTaskLimit() = runBlocking {
        assertFailsWith<ServerBusyException> {
            hosts.transfer(url, "first", 16, true) { throw ServerBusyException("429", 0) }
        }
        val history = List(20) { hosts.transfer(url, "another", 3, true) { it } }
        assertEquals(1, history.first())
        assertEquals(3, history.last())
        assertTrue(history.all { it in 1..3 })
    }

    @Test
    fun hlsPendingOutsideSlotQueueKeepsCapacityTuningActive() = runBlocking {
        suspend fun peak(pending: Int): Int {
            val transfers = HostTransfers { 0 }
            val segment = ByteArray(1024 * 1024)
            var peak = 0
            withTimeout(9000) {
                val workers = List(4) {
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        repeat(28) {
                            transfers.transfer<ByteArray>(url, "hls", 16, hls = true, pending = pending) { capacity ->
                                peak = maxOf(peak, capacity)
                                delay(170)
                                segment
                            }
                        }
                    }
                }
                workers.forEach { it.join() }
            }
            return peak
        }
        assertEquals(4, peak(pending = 0))
        assertTrue(peak(pending = 16) > 4, "Removed slot queue does not mean the media has finished")
    }
}
