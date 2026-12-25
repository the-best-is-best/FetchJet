package com.michelle.raouf.fetch_jet.core.network

import com.sun.net.httpserver.HttpServer
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNotSame
import kotlin.test.assertSame

class NetworkClientTest {
    @Test fun concurrentRequestsBuildOnlyOneClientPerRevision() {
        val revision = AtomicInteger(0)
        val builds = AtomicInteger(0)
        val made = mutableListOf<HttpClient>()
        val holder = NetworkClient({ revision.get() }) {
            builds.incrementAndGet()
            HttpClient().also { made += it }
        }
        val executor = Executors.newFixedThreadPool(16)
        fun batch(): List<HttpClient> {
            val gate = CountDownLatch(1)
            val tasks = (1..16).map { executor.submit(Callable { gate.await(); holder.current }) }
            gate.countDown()
            return tasks.map { it.get(20, TimeUnit.SECONDS) }
        }
        try {
            val first = batch()
            assertEquals(1, builds.get())
            first.forEach { assertSame(first[0], it) }
            revision.incrementAndGet()
            val second = batch()
            assertEquals(2, builds.get())
            assertNotSame(first[0], second[0])
            second.forEach { assertSame(second[0], it) }
        } finally {
            executor.shutdownNow()
            made.forEach { it.close() }
        }
    }

    @Test fun changedRevisionDuringBuildNeverReturnsObsoleteClient(): Unit = runBlocking {
        val revision = AtomicInteger(0)
        val made = mutableListOf<HttpClient>()
        val holder = NetworkClient({ revision.get() }) {
            HttpClient().also { client ->
                made += client
                if (made.size == 1) revision.incrementAndGet()
            }
        }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                exchange.sendResponseHeaders(200, 2)
                exchange.responseBody.use { it.write("ok".toByteArray()) }
            }
            start()
        }
        val url = "http://127.0.0.1:${server.address.port}/"
        try {
            val current = holder.current
            assertEquals(2, made.size)
            assertSame(made.last(), current)
            assertEquals("ok", current.get(url).bodyAsText())
            assertFails { made.first().get(url) }
        } finally {
            made.forEach { it.close() }
            server.stop(0)
        }
    }

    @Test fun failedRebuildPreservesPreviousThenClosesItAfterSuccessfulReplacement(): Unit = runBlocking {
        val revision = AtomicInteger(0)
        val made = mutableListOf<HttpClient>()
        var fail = false
        val holder = NetworkClient({ revision.get() }) {
            if (fail) error("synthetic build failure")
            HttpClient().also { made += it }
        }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                exchange.sendResponseHeaders(200, 2)
                exchange.responseBody.use { it.write("ok".toByteArray()) }
            }
            start()
        }
        val url = "http://127.0.0.1:${server.address.port}/"
        try {
            val first = holder.current
            revision.incrementAndGet()
            fail = true
            assertFails { holder.current }
            assertEquals("ok", first.get(url).bodyAsText())
            fail = false
            val second = holder.current
            assertNotSame(first, second)
            assertEquals("ok", second.get(url).bodyAsText())
            assertFails { first.get(url) }
        } finally {
            made.forEach { it.close() }
            server.stop(0)
        }
    }
}
