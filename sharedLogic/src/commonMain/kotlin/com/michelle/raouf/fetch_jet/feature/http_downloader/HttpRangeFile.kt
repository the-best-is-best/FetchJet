package com.michelle.raouf.fetch_jet.feature.http_downloader

import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.domain.model.DownloadChunk
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.HashingSink
import okio.Path
import okio.Path.Companion.toPath
import okio.blackholeSink
import okio.buffer
import okio.use

internal data class RangeRecord(val index: Int, val start: Long, val end: Long, val count: Long, val hash: String) {
    fun asChunk() = DownloadChunk(index, start, end, count, count == end - start + 1)
}

internal fun readRanges(base: Path, total: Long): List<RangeRecord> {
    val text = AppFileSystem.read("$base.ranges".toPath()) { readUtf8() }
    val records = text.lines().mapIndexed { index, line ->
        val fields = line.split(' ')
        check(fields.size == 4)
        val (start, end, count, hash) = fields
        RangeRecord(index, start.toLong(), end.toLong(), count.toLong(), hash)
    }
    var next = 0L
    for (record in records) {
        check(record.start == next && record.end in next until Long.MAX_VALUE)
        check(record.count in 0..(record.end - next + 1))
        check(if (record.count == 0L) record.hash == "-" else record.hash.length == 64)
        next = record.end + 1
    }
    check(total <= 0 || next == total)
    return records
}

internal suspend fun rangeHash(path: Path, offset: Long, length: Long): String {
    if (length == 0L) return "-"
    val context = currentCoroutineContext()
    val digest = HashingSink.sha256(blackholeSink())
    AppFileSystem.openReadOnly(path).use { file ->
        digest.buffer().use { sink ->
            var done = 0L
            val buffer = ByteArray(minOf(IO_BLOCK.toLong(), length).toInt())
            while (done < length) {
                context.ensureActive()
                val n = file.read(offset + done, buffer, 0, minOf(length - done, buffer.size.toLong()).toInt())
                check(n > 0) { "Staged range ended early" }
                sink.write(buffer, 0, n)
                done += n
            }
        }
    }
    return digest.hash.hex()
}

internal class HttpRangeFile(val path: Path) {
    private val map = "$path.ranges".toPath()
    private val mutex = Mutex()
    private var records = listOf<RangeRecord>()

    suspend fun open(total: Long, connections: Int): List<DownloadChunk> {
        check(total > 0)
        val size = AppFileSystem.metadataOrNull(path)?.size ?: 0L
        if (AppFileSystem.exists(map)) {
            check(size <= total) { "Staged download is larger than expected" }
            records = readRanges(path, total).map { record ->
                if (record.count == 0L || (record.start + record.count <= size &&
                        rangeHash(path, record.start, record.count) == record.hash)) record
                else record.copy(count = 0, hash = "-")
            }
        } else {
            check(!AppFileSystem.exists(path)) { "Unrecognized staging file" }
            val count = maxOf(connections.toLong(), (total - 1) / (16L * IO_BLOCK) + 1)
                .coerceAtMost(minOf(2048L, total)).toInt()
            val width = total / count
            records = List(count) { index ->
                RangeRecord(index, width * index, if (index == count - 1) total - 1 else width * (index + 1) - 1, 0, "-")
            }
        }
        if (!AppFileSystem.exists(path)) AppFileSystem.openReadWrite(path, mustCreate = true).close()
        persist(records)
        return records.map { it.asChunk() }
    }

    private fun persist(next: List<RangeRecord>) {
        val temp = "$map.tmp".toPath()
        val bytes = next.joinToString("\n") { "${it.start} ${it.end} ${it.count} ${it.hash}" }.encodeToByteArray()
        AppFileSystem.openReadWrite(temp).use {
            it.resize(0)
            it.write(0L, bytes, 0, bytes.size)
            it.flush()
        }
        AppFileSystem.atomicMove(temp, map)
        records = next
    }

    suspend fun checkpoint(piece: ChunkLayout.Piece) {
        val count = piece.downloaded
        check(count in 0..piece.length)
        val hash = rangeHash(path, piece.start, count)
        mutex.withLock {
            val old = records[piece.index]
            check(piece.start == old.start && piece.end == old.end)
            val next = records.toMutableList()
            next[piece.index] = old.copy(count = count, hash = hash)
            persist(next)
        }
    }

    fun requireComplete(total: Long) {
        check(records.isNotEmpty() && records.all { it.asChunk().isCompleted } &&
            AppFileSystem.metadata(path).size == total) { "Incomplete staged download" }
    }
}

internal class ExportRange(val name: String, val path: Path, val record: RangeRecord) {
    suspend fun send(blockSize: Int, emit: suspend (ByteArray) -> Unit) {
        val context = currentCoroutineContext()
        stream(blockSize) {
            context.ensureActive()
            emit(it)
        }
    }

    inline fun stream(blockSize: Int, emit: (ByteArray) -> Unit) {
        require(blockSize > 0)
        val digest = HashingSink.sha256(blackholeSink())
        AppFileSystem.openReadOnly(path).use { file ->
            digest.buffer().use { hash ->
                var sent = 0L
                while (sent < record.count) {
                    val buffer = ByteArray(minOf(record.count - sent, blockSize.toLong()).toInt())
                    val n = file.read(record.start + sent, buffer, 0, buffer.size)
                    check(n > 0) { "Incomplete partial transfer" }
                    hash.write(buffer, 0, n)
                    emit(if (n == buffer.size) buffer else buffer.copyOf(n))
                    sent += n
                }
            }
        }
        check(digest.hash.hex() == record.hash) { "Partial transfer changed" }
    }
}

internal fun exportRanges(map: String): Pair<ByteArray, List<ExportRange>> {
    val base = map.removeSuffix(".ranges").toPath()
    val records = readRanges(base, 0)
    val text = records.joinToString("\n") { "${it.index} ${it.start} ${it.end}" }
    return text.encodeToByteArray() to records.filter { it.count > 0 }.map {
        ExportRange("${base.name}.part${it.index}", base, it)
    }
}
