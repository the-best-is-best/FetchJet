package com.michelle.raouf.fetch_jet.feature.http_downloader

import com.michelle.raouf.fetch_jet.core.network.CapturedHeaders

/**
 * One live system transfer owns callbacks for each logical task. Callers hold a
 * platform lock across ownership checks and any corresponding file/state changes.
 * Detached tombstones prevent late callbacks or delayed session enumeration
 * from resurrecting a cancelled or superseded transfer.
 */
internal class BackgroundTransferOwnership<T : Any>(private val identifier: (T) -> Long) {
    data class Detached<T>(val task: T?, val generation: Long)
    private data class Slot<T>(val task: T?, val generation: Long)
    private val slots = mutableMapOf<String, Slot<T>>()
    private var sequence = 0L

    fun owner(id: String): T? = slots[id]?.task

    fun adoptIfUnseen(id: String, native: T): Boolean {
        if (id !in slots) {
            slots[id] = Slot(native, ++sequence)
            return true
        }
        return current(id, identifier(native))
    }

    fun replace(id: String, native: T): T? {
        val previous = slots[id]?.task
        slots[id] = Slot(native, ++sequence)
        return previous
    }

    fun detach(id: String): Detached<T> {
        val previous = slots[id]?.task
        val generation = ++sequence
        slots[id] = Slot(null, generation)
        return Detached(previous, generation)
    }

    fun current(id: String, token: Long): Boolean =
        slots[id]?.task?.let(identifier) == token

    fun detachedGenerationMatches(id: String, generation: Long): Boolean =
        slots[id]?.let { it.task == null && it.generation == generation } == true

    fun finishIfCurrent(id: String, token: Long): Boolean {
        if (!current(id, token)) return false
        detach(id)
        return true
    }
}

/** Background NSURLSession cannot honor app proxy or the per-origin header guard. */
internal fun backgroundNeedsForeground(proxyActive: Boolean, savedLogin: Boolean, headers: Map<String, String>): Boolean =
    proxyActive || savedLogin || headers.any { (name, value) ->
        value.isNotBlank() && (name.equals("Cookie", true) ||
            name.equals("Authorization", true) || name.equals("Proxy-Authorization", true) ||
            name.equals(CapturedHeaders.SCOPE, true) || CapturedHeaders.isLogin(name) ||
            name.equals("Referer", true) && linkCarriesAccess(value))
    }

internal fun backgroundResponseIsFile(status: Int?, mime: String?): Boolean =
    status != null && status in 200..299 &&
        !mime.orEmpty().contains("text/html", ignoreCase = true) &&
        !mime.orEmpty().contains("application/xhtml+xml", ignoreCase = true)
