package com.michelle.raouf.fetch_jet.core.network

import com.michelle.raouf.fetch_jet.core.util.currentEpochMs
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

@OptIn(ExperimentalUuidApi::class)
class BrowserHandoff {
    val instance = Uuid.random().toString()
    private val lock = Mutex()
    private val decisions = mutableMapOf<Pair<String, String>, Decision>()

    private data class Decision(val state: String, val expires: Long)

    suspend fun decide(origin: String, body: Map<String, Any?>, accept: suspend () -> Boolean): String {
        if (body["instance"] != instance) return "unknown"
        val id = body["id"] as? String ?: return "unknown"
        val issued = id.substringBefore(':').toLongOrNull() ?: return "unknown"
        if (id.length > 80 || ':' !in id) return "unknown"
        val action = body["action"]
        if (action != "submit" && action != "resolve") return "unknown"
        return withContext(NonCancellable) {
            lock.withLock {
                val now = currentEpochMs()
                val expires = issued + 30 * 60 * 1000L
                if (issued < now - 30 * 60 * 1000L || issued > now + 60_000L) return@withLock "unknown"
                val key = origin to id
                decisions[key]?.let { return@withLock it.state }
                decisions.entries.removeAll { it.value.expires < now }
                if (decisions.size >= 4096) return@withLock "unknown"
                val state = if (action == "submit" && accept()) "accepted" else "declined"
                decisions[key] = Decision(state, expires)
                state
            }
        }
    }
}
