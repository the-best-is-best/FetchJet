package com.michelle.raouf.fetch_jet.feature.http_downloader

import com.michelle.raouf.fetch_jet.core.network.NetworkSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.TimeSource

internal class HostTransfers(
    private val revision: () -> Int = { NetworkSettings.revision.value }
) {
    private val start = TimeSource.Monotonic.markNow()
    private val mutex = Mutex()
    private val hosts = linkedMapOf<String, Host>()
    private fun now() = start.elapsedNow().inWholeMilliseconds

    private class Request(val owner: Any, val limit: Int, val hls: Boolean) {
        var wake = CompletableDeferred<Unit>()
        var granted = 0
    }

    private class Host(val revision: Int, var lastUsed: Long) {
        val waiting = linkedMapOf<Any, ArrayDeque<Request>>()
        val running = mutableSetOf<Request>()
        val tuner = ConnectionTuner(16)
        var bytes = 0L
        var ceiling = ChunkLayout.MAX_CONNECTIONS
        var healthy = 0
        var until = 0L
        var lastCut = -1000L
        val idle get() = waiting.isEmpty() && running.isEmpty()

        fun limit(request: Request) =
            minOf(ceiling, request.limit, if (request.hls) tuner.cap else ChunkLayout.MAX_CONNECTIONS)

        fun dispatch(time: Long) {
            if (time < until) return
            while (waiting.isNotEmpty()) {
                val cap = maxOf(waiting.values.maxOf { limit(it.first()) }, running.maxOfOrNull { limit(it) } ?: 0)
                if (running.size >= cap) return
                val active = running.groupingBy { it.owner }.eachCount()
                val hlsFull = running.count { it.hls } >= tuner.cap
                val owner = waiting.keys.filter { key ->
                    val request = waiting.getValue(key).first()
                    (!request.hls || !hlsFull) && (active[key] ?: 0) < limit(request)
                }.minByOrNull { active[it] ?: 0 } ?: return
                val queue = waiting.getValue(owner)
                val next = queue.first()
                waiting.remove(owner)
                queue.removeFirst()
                if (queue.isNotEmpty()) waiting[owner] = queue
                running.add(next)
                next.granted = limit(next)
                next.wake.complete(Unit)
            }
        }

        fun busy(time: Long, wait: Long) {
            if (time >= until && time - lastCut >= 1000L) {
                ceiling = maxOf(1, running.size / 2)
                lastCut = time
            }
            healthy = 0
            until = maxOf(until, time + wait.coerceIn(0L, 180_000L))
            waiting.values.forEach { queue -> queue.forEach { it.wake.complete(Unit) } }
        }

        fun completed(time: Long, size: Long, pending: Int) {
            if (time < until) return
            if (ceiling < ChunkLayout.MAX_CONNECTIONS && ++healthy >= maxOf(4, ceiling)) {
                ceiling++
                healthy = 0
            }
            if (size <= 0 || running.any { !it.hls }) return
            bytes += size
            val outstanding = pending.toLong() + running.size - 1 + waiting.values.sumOf { it.size }
            tuner.onSample(time, bytes, running.size, outstanding * size)
        }
    }

    suspend fun <T> transfer(
        url: String, owner: Any, limit: Int, hls: Boolean = false, pending: Int = 0, block: suspend (Int) -> T
    ): T {
        val key = HostLimits.hostOf(url)
        if (key.isEmpty()) return block(limit)
        val request = Request(owner, limit.coerceIn(1, ChunkLayout.MAX_CONNECTIONS), hls)
        val host = mutex.withLock {
            val time = now()
            val rev = revision()
            val previous = hosts[key]
            val state = if (previous == null || previous.idle &&
                (previous.revision != rev || time - previous.lastUsed >= HostLimits.EXPIRE_MS)) {
                if (hosts.size >= 256) {
                    hosts.entries.firstOrNull { it.value.idle }?.let { hosts.remove(it.key) }
                }
                Host(rev, time).also { hosts[key] = it }
            } else previous
            state.waiting.getOrPut(owner) { ArrayDeque() }.addLast(request)
            state.dispatch(time)
            state
        }
        var busy: ServerBusyException? = null
        var success = false
        var size = 0L
        try {
            val capacity = awaitSlot(host, request)
            currentCoroutineContext().ensureActive()
            val result = block(capacity)
            size = (result as? ByteArray)?.size?.toLong() ?: 0L
            success = true
            return result
        } catch (e: ServerBusyException) {
            busy = e
            throw e
        } finally {
            withContext(NonCancellable) {
                mutex.withLock {
                    val time = now()
                    host.lastUsed = time
                    if (request in host.running) {
                        busy?.let { host.busy(time, it.retryAfterMs ?: 500L) }
                        if (success) host.completed(time, size, pending)
                        host.running.remove(request)
                    } else {
                        val queue = host.waiting[owner]
                        queue?.remove(request)
                        if (queue.isNullOrEmpty()) host.waiting.remove(owner)
                    }
                    host.dispatch(time)
                }
            }
        }
    }

    private suspend fun awaitSlot(host: Host, request: Request): Int {
        while (true) {
            val pause = mutex.withLock {
                val time = now()
                host.dispatch(time)
                if (request.granted > 0) return request.granted
                if (request.wake.isCompleted) request.wake = CompletableDeferred()
                host.until - time
            }
            if (pause > 0) delay(pause) else request.wake.await()
        }
    }

    companion object {
        val shared = HostTransfers()
    }
}
