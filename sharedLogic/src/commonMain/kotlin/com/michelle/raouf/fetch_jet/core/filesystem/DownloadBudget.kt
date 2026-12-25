package com.michelle.raouf.fetch_jet.core.filesystem

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import okio.Path

internal data class StorageVolume(val id: String, val available: Long, val maxFile: Long = Long.MAX_VALUE)

internal expect fun volumeAt(directory: String): StorageVolume?

internal fun storageAt(path: Path?): StorageVolume? {
    var current = path
    while (current != null) {
        if (AppFileSystem.metadataOrNull(current)?.isDirectory == true) {
            val directory = current.toString()
            return runCatching { volumeAt(directory) }.getOrNull()
        }
        current = current.parent
    }
    return null
}

internal fun StorageVolume.checkCapacity(bytes: Long, fileLength: Long, purpose: String) {
    check(fileLength <= maxFile) { "$purpose ($id) cannot store a file of $fileLength bytes" }
    check(bytes <= available) { "$purpose ($id) needs $bytes more bytes, $available available" }
}

internal class DownloadBudget {
    private val reserved = MutableStateFlow<Map<String, Map<String, Long>>>(emptyMap())

    fun reserve(
        task: String, cache: StorageVolume?, destination: StorageVolume?, total: Long,
        saved: Long, assemble: Boolean
    ) {
        if (total <= 0) return
        val left = total - saved.coerceIn(0L, total)
        val extra = if (assemble) total else 0L
        check(left <= Long.MAX_VALUE - extra)
        val need = left + extra
        reserved.update { current ->
            val others = current - task
            val requested = mutableMapOf<String, Long>()
            fun request(volume: StorageVolume, bytes: Long, purpose: String) {
                val free = others.values.fold(volume.available) { n, pending ->
                    (n - (pending[volume.id] ?: 0L)).coerceAtLeast(0L)
                }
                volume.copy(available = free).checkCapacity(bytes, total, purpose)
                requested[volume.id] = bytes
            }
            if (cache != null) request(cache, need, "Download cache")
            if (destination != null && destination.id != cache?.id) request(destination, total, "Destination")
            others + (task to requested)
        }
    }

    fun release(task: String) {
        reserved.update { it - task }
    }
}

internal val directBudget = DownloadBudget()
