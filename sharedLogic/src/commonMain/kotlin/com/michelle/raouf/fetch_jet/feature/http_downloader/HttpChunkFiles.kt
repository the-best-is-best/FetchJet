package com.michelle.raouf.fetch_jet.feature.http_downloader

import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.core.filesystem.checkCapacity
import com.michelle.raouf.fetch_jet.core.filesystem.storageAt
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.feature.media_extractor.freePathNextTo
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okio.Path
import okio.Path.Companion.toPath
import okio.buffer
import okio.use
import kotlin.math.min

internal fun HttpChunkDownloader.deleteTaskScratchDir(taskId: String) {
    val dir = "${pathResolver.getDownloadTempDirectory(taskId, tasksState.value[taskId]?.destinationPath)}/task_$taskId".toPath()
    if (!AppFileSystem.exists(dir)) return
    AppFileSystem.listOrNull(dir)?.forEach { child ->
        try {
            AppFileSystem.delete(child)
        } catch (_: Exception) {
        }
    }
    try {
        AppFileSystem.delete(dir)
    } catch (_: Exception) {
    }
}

internal fun HttpChunkDownloader.cleanupTempFiles(task: DownloadTask) {
    val cacheDir = pathResolver.getDownloadTempDirectory(task.id, task.destinationPath)
    // Parts are written to <temp>/task_<id>/<name>.partN (see executeDownload).
    val cachePath = "$cacheDir/task_${task.id}/${task.fileName}"
    val name = task.fileName
    try {
        val dir = "$cacheDir/task_${task.id}".toPath()
        AppFileSystem.list(dir).forEach { p ->
            val n = p.name
            if (n.startsWith("$name.part") || n == "$name.chunks") AppFileSystem.delete(p)
        }
    } catch (_: Exception) {
        for (i in 0..ChunkLayout.MAX_CONNECTIONS * 4) {
            try {
                AppFileSystem.delete("${cachePath}.part$i".toPath())
            } catch (_: Exception) {
            }
        }
    }
}

internal suspend fun copyIntoPlace(
    from: Path, target: Path, expectedHash: String? = null,
    model: DownloadTask? = null, onCopy: ((Long, Long) -> Unit)? = null
): Path {
    fun checkDestination() {
        if (model != null) {
            model.checkModelPath(target)
            check(AppFileSystem.metadataOrNull(target) == null) { "Model destination already exists" }
        }
    }
    checkDestination()
    val dir = requireNotNull(target.parent)
    AppFileSystem.createDirectories(dir)
    val size = AppFileSystem.metadata(from).size ?: error("Unknown local file size")
    val context = currentCoroutineContext()
    context.ensureActive()
    val journal = expectedHash?.let { DestinationCopy(from, target, it) }
    if (journal?.recover(size) == true) return target
    val cache = storageAt(from.parent)
    val destination = storageAt(dir)
    checkDestination()
    if ((cache == null || destination == null || cache.id == destination.id) &&
        runCatching { AppFileSystem.atomicMove(from, target) }.isSuccess) return target
    destination?.checkCapacity(size, size, "Destination copy")
    onCopy?.invoke(0L, size)
    val staged = dir / ".fetchjet-${kotlin.random.Random.nextLong()}.fjcopy"
    val handle = AppFileSystem.openReadWrite(staged, mustCreate = true)
    try {
        handle.use { sink ->
            journal?.record(staged)
            AppFileSystem.openReadOnly(from).use { source ->
                val block = ByteArray(IO_BLOCK)
                var offset = 0L
                while (offset < size) {
                    context.ensureActive()
                    val read = source.read(offset, block, 0, min(block.size.toLong(), size - offset).toInt())
                    check(read > 0) { "Incomplete local file" }
                    sink.write(offset, block, 0, read)
                    offset += read
                    onCopy?.invoke(offset, size)
                }
                sink.flush()
                check(sink.size() == size && source.size() == size) { "Local file size changed" }
            }
        }
        check(localDigest(staged) == (expectedHash ?: localDigest(from))) { "Destination copy verification failed" }
        context.ensureActive()
        checkDestination()
        try {
            AppFileSystem.atomicMove(staged, target)
            return target
        } catch (failure: Exception) {
            if (model != null || !AppFileSystem.exists(target)) throw failure
            val next = freePathNextTo(target)
            AppFileSystem.atomicMove(staged, next)
            return next
        }
    } finally {
        runCatching { AppFileSystem.delete(staged) }
    }
}

internal const val IO_BLOCK = 1024 * 1024

/** Copies a file with large reads and writes (the default copy moves 8 KB at a time). */
internal fun copyFileInBlocks(from: okio.Path, to: okio.Path) {
    val source = AppFileSystem.openReadOnly(from)
    try {
        val sink = AppFileSystem.openReadWrite(to)
        try {
            sink.resize(0)
            val block = ByteArray(IO_BLOCK)
            var offset = 0L
            while (true) {
                val read = source.read(offset, block, 0, block.size)
                if (read <= 0) break
                sink.write(offset, block, 0, read)
                offset += read
            }
        } finally {
            sink.close()
        }
    } finally {
        source.close()
    }
}

private const val PART_BUFFER = 256 * 1024
private const val PART_FLUSH_MIN = 128 * 1024
private const val PART_FLUSH_MS = 200L

/**
 * Appends to a part file through one big buffer: the bytes reach the file in writes of at least
 * 128 KB (or after 200 ms), not 8 KB at a time. [flush] and [close] put the rest on disk.
 */
internal class LocalWriteFailure(cause: Exception) : Exception(cause.message, cause)

internal inline fun <T> localWrite(block: () -> T): T = try {
    block()
} catch (failure: kotlinx.coroutines.CancellationException) {
    throw failure
} catch (failure: LocalWriteFailure) {
    throw failure
} catch (failure: Exception) {
    throw LocalWriteFailure(failure)
}

internal class PartWriter(path: okio.Path, truncate: Boolean = false, private val positionAt: Long? = null) {
    private val handle = localWrite { AppFileSystem.openReadWrite(path) }
    private var offset = localWrite {
        try {
            if (truncate) handle.resize(0)
            positionAt ?: handle.size()
        } catch (failure: Exception) {
            handle.close()
            throw failure
        }
    }
    private val buffer = ByteArray(PART_BUFFER)
    private var filled = 0
    private var lastFlush = kotlin.time.TimeSource.Monotonic.markNow()

    /** Free room in the buffer: read straight into [buffer] from [position]. */
    val array: ByteArray get() = buffer
    val position: Int get() = filled
    val room: Int get() = buffer.size - filled

    fun added(count: Int) {
        filled += count
        if (filled >= PART_FLUSH_MIN || (filled > 0 && lastFlush.elapsedNow().inWholeMilliseconds >= PART_FLUSH_MS)) flush()
    }

    fun flush() {
        if (filled > 0) {
            localWrite { handle.write(offset, buffer, 0, filled) }
            offset += filled
            filled = 0
        }
        lastFlush = kotlin.time.TimeSource.Monotonic.markNow()
    }

    fun sync() = localWrite {
        flush()
        handle.flush()
    }

    fun close() = localWrite {
        try {
            flush()
            handle.flush()
        } finally {
            handle.close()
        }
    }
}

internal fun deleteRecursively(path: okio.Path) {
    try {
        if (!AppFileSystem.exists(path)) return
        val metadata = AppFileSystem.metadataOrNull(path)
        if (metadata?.isDirectory == true) {
            AppFileSystem.listOrNull(path)?.forEach { child ->
                deleteRecursively(child)
            }
        }
        AppFileSystem.delete(path)
    } catch (_: Exception) {
    }
}

internal fun trimFile(path: okio.Path, keep: Long) = localWrite {
    AppFileSystem.openReadWrite(path, mustExist = true).use {
        check(keep in 0..it.size())
        it.resize(keep)
        it.flush()
    }
}

/** The split of versions that kept no piece map: their parts on disk follow it. */
internal fun legacyChunkCount(fileSize: Long): Int = when {
    fileSize > 100L * 1024 * 1024 -> 8
    fileSize > 20L * 1024 * 1024 -> 6
    else -> 4
}

internal fun calculateOptimalChunkCount(fileSize: Long): Int {
    return when {
        fileSize > 16L * 1024 * 1024 -> 32
        fileSize > 2L * 1024 * 1024 -> 16
        else -> 4
    }
}
