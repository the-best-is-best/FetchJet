package com.michelle.raouf.fetch_jet.feature.http_downloader

import com.michelle.raouf.fetch_jet.core.util.currentEpochMs
import io.ktor.http.fromHttpToGmtDate

import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.core.filesystem.directBudget
import com.michelle.raouf.fetch_jet.core.filesystem.storageAt
import com.michelle.raouf.fetch_jet.domain.model.DownloadChunk
import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.feature.http_downloader.ChunkLayout.Companion.STALL_FAIL_MS
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import com.michelle.raouf.fetch_jet.core.network.downloadChannel
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okio.Path.Companion.toPath
import kotlin.math.min
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

internal suspend fun HttpChunkDownloader.downloadParallelChunks(
    taskId: String,
    url: String,
    cachePath: String,
    finalDestPath: String,
    totalLength: Long,
    identity: FileIdentity? = null,
    fetchPiece: (suspend (ChunkLayout.Piece, okio.Path, com.michelle.raouf.fetch_jet.core.network.RateLimiter, ChunkLayout) -> Unit)? = null,
    serverChecksum: ServerChecksum? = null
) {
    val destPath = cachePath
    val ifRange = IfRangeState(identity?.ifRange.orEmpty())
    val destOkioPath = destPath.toPath()
    val manifestPath = "$destPath.chunks".toPath()
    fun partPath(index: Int) = "${destPath}.part$index".toPath()
    fun partSize(index: Int): Long =
        if (AppFileSystem.exists(partPath(index))) AppFileSystem.metadataOrNull(
            partPath(
                index
            )
        )?.size ?: 0L else 0L

    try {
        destOkioPath.parent?.let { AppFileSystem.createDirectories(it) }
    } catch (_: Exception) {
    }

    val connections = connectionsFor(taskId, totalLength)

    // Resume the saved piece map if there is one; otherwise start with equal pieces.
    // (Parts without a map come from an older version, which always split equally.)
    val manifestExists = AppFileSystem.exists(manifestPath)
    val resumed = try {
        if (manifestExists)
            ChunkLayout.fromManifest(
                AppFileSystem.read(manifestPath) { readUtf8() },
                totalLength,
                ::partSize
            )
        else null
    } catch (_: Exception) {
        null
    }
    if (manifestExists && resumed == null) {
        throw Exception("Invalid download map. Start over to replace unverified parts.")
    }
    val hasParts = AppFileSystem.list(checkNotNull(destOkioPath.parent)).any {
        it.name.startsWith("${destOkioPath.name}.part")
    }
    val stage = if (fetchPiece == null && identity != null && !manifestExists && !hasParts &&
        (!AppFileSystem.exists(destOkioPath) || AppFileSystem.exists("$destPath.ranges".toPath()))) {
        HttpRangeFile(destOkioPath)
    } else null
    val initialChunks = stage?.open(totalLength, connections) ?: resumed ?: run {
        val n =
            if (AppFileSystem.exists(partPath(0))) legacyChunkCount(totalLength) else connections
        val chunkSize = totalLength / n
        (0 until n).map { i ->
            val start = i * chunkSize
            val end = if (i == n - 1) totalLength - 1 else start + chunkSize - 1
            val have = min(partSize(i), end - start + 1)
            DownloadChunk(i, start, end, have, have >= end - start + 1)
        }
    }
    directBudget.reserve(taskId, storageAt(destOkioPath.parent), storageAt(finalDestPath.toPath().parent),
        totalLength, initialChunks.sumOf { it.downloadedBytes }, stage == null)
    val host = HostLimits.hostOf(url)
    val tuner = if (connectionsAreAuto(taskId) && connections > ConnectionTuner.START_CONNECTIONS)
        ConnectionTuner(connections, ConnectionTuner.learnedFor(host) ?: ConnectionTuner.START_CONNECTIONS)
    else null
    val layout = ChunkLayout(initialChunks, host, tuner = tuner, allowSplit = stage == null)
    // Written through a temp file and moved into place, so a kill mid-write leaves either the
    // old map or the new one, never half of each.
    fun writeManifest(text: String) {
        if (stage != null) return
        val tmp = "$destPath.chunks.tmp".toPath()
        AppFileSystem.write(tmp) { writeUtf8(text) }
        AppFileSystem.atomicMove(tmp, manifestPath)
    }
    writeManifest(layout.manifest())

    val initialTotal = layout.total()
    updateTaskState(taskId) {
        it.copy(
            status = DownloadStatus.DOWNLOADING,
            totalBytes = totalLength,
            downloadedBytes = initialTotal,
            progress = if (totalLength > 0) initialTotal.toFloat() / totalLength.toFloat() else 0f,
            chunks = initialChunks,
            connections = connections
        )
    }

    val timeSource = TimeSource.Monotonic
    val startMark = timeSource.markNow()
    val speedometer = Speedometer(windowDurationMs = 1200L)

    val tickerJob = kotlinx.coroutines.CoroutineScope(currentCoroutineContext()).launch {
        while (isActive) {
            delay(200)
            val nowMs = startMark.elapsedNow().inWholeMilliseconds
            val currentTotal = layout.total()
            layout.tune(nowMs, currentTotal, totalLength)
            val speed = speedometer.recordSample(nowMs, currentTotal)
            val prog =
                if (totalLength > 0) currentTotal.toFloat() / totalLength.toFloat() else 0f
            val currentChunks = layout.snapshot()
            updateTaskState(taskId) { t ->
                t.copy(
                    downloadedBytes = currentTotal,
                    progress = prog,
                    downloadSpeedBytesPerSec = speed,
                    chunks = currentChunks
                )
            }
            layout.persistChanges { localWrite { writeManifest(it) } }
        }
    }

    val taskRateLimiter =
        com.michelle.raouf.fetch_jet.core.network.RateLimiter { speedLimitProvider(taskId) }

    // Children of the task coroutine: pause()/cancel() on the task job cancels every
    // worker. With scope.async they outlived the task and a resume appended to the same
    // .partN files while the old workers were still writing -> corrupted parts.
    coroutineScope {
        layout.lastProgressMs = layout.nowMs()
        val workers = (0 until connections).map {
            async {
                var backoff = 1_000L
                while (true) {
                    val piece = layout.next()
                    if (piece == null) {
                        // Nothing free right now: pieces waiting out a retry delay, or all done.
                        if (!layout.hasPending()) break
                        delay(300); continue
                    }
                    try {
                        if (fetchPiece != null) {
                            fetchPiece(piece, partPath(piece.index), taskRateLimiter, layout)
                        } else {
                            val capacity = layout.activeConnections.takeIf { it > 0 } ?: connections
                            HostTransfers.shared.transfer(url, layout, capacity) {
                                piece.connectedAtMs = layout.nowMs()
                                downloadPiece(taskId, url, piece, partPath(piece.index), taskRateLimiter, layout, ifRange.value, totalLength, stage)
                            }
                        }
                        layout.release(piece)
                        backoff = 1_000L
                    } catch (e: CancellationException) {
                        layout.release(piece); throw e
                    } catch (e: FullResponseToConditionalRange) {
                        layout.release(piece)
                        val now = probeIdentity(taskId, url)
                            ?: throw RangeNotHonouredException("Piece ${piece.index}: server answered 200 to a Range request (no ranges)")
                        val unchanged = identity == null ||
                            if (identity.strongETag != null) identity.canResume(now) else identity.sameAs(now)
                        if (!unchanged) {
                            throw FileChangedException("The file changed on the server while it was downloading")
                        }
                        if (identity?.strongETag != null) {
                            throw RangeNotHonouredException("Piece ${piece.index}: server answered 200 to a conditional Range request")
                        }
                        ifRange.value = ""
                    } catch (e: FileChangedException) {
                        layout.release(piece); throw e
                    } catch (e: HttpLinkUnavailableException) {
                        layout.release(piece)
                        throw e
                    } catch (e: LocalWriteFailure) {
                        layout.release(piece)
                        throw e
                    } catch (e: SlowConnectionException) {
                        layout.restart(piece)
                    } catch (e: RangeNotHonouredException) {
                        layout.release(piece); throw e
                    } catch (e: ServerBusyException) {
                        val stalledMs = layout.nowMs() - layout.lastProgressMs
                        if (stalledMs > STALL_FAIL_MS) throw Exception(
                            "No data for ${stalledMs / 1000}s · ${shortError(e)}"
                        )
                        if (e.retryAfterMs != null && e.retryAfterMs > STALL_FAIL_MS - stalledMs) {
                            throw Exception("${shortError(e)} · Retry-After exceeds the remaining retry window")
                        }
                        layout.serverBusy(piece, shortError(e), e.retryAfterMs)
                        delay(ChunkLayout.BUSY_RETRY_MS.milliseconds)
                    } catch (e: Exception) {
                        // 429 / 503 / a dropped connection: the server will not take this
                        // connection right now. Hand the piece back, wait, try again; the
                        // other connections keep going. Only a download that gets no data at
                        // all for a long time fails.
                        val stalledMs = layout.nowMs() - layout.lastProgressMs
                        if (stalledMs > STALL_FAIL_MS) throw Exception(
                            "No data for ${stalledMs / 1000}s · ${
                                shortError(
                                    e
                                )
                            }"
                        )
                        layout.fail(piece, shortError(e), backoff)
                        delay(backoff.milliseconds)
                        backoff = (backoff * 2).coerceAtMost(20_000L)
                    }
                }
            }
        }
        try {
            workers.awaitAll()
        } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                tickerJob.cancel()
                tickerJob.join()
                writeManifest(layout.manifest())
                layout.rememberTuning()
            }
        }
    }

    // Assemble the pieces in byte order (a part may hold a few bytes past its piece when
    // the piece was split while it was writing: copy exactly the piece length).
    val finalPieces = layout.ordered()
    if (stage == null) assemblePieces(finalPieces, ::partPath, destOkioPath) else stage.requireComplete(totalLength)
    fun deleteParts() {
        for (piece in finalPieces) try {
            AppFileSystem.delete(partPath(piece.index))
        } catch (_: Exception) {
        }
        try {
            AppFileSystem.delete(manifestPath)
        } catch (_: Exception) {
        }
    }

    // Never report a short file as finished.
    val assembledSize = AppFileSystem.metadataOrNull(destOkioPath)?.size ?: 0L
    if (totalLength > 0 && assembledSize != totalLength) {
        throw Exception("Assembled file is $assembledSize bytes, expected $totalLength (a piece is missing)")
    }

    val integrity = checkAssembledFile(taskId, destOkioPath, destOkioPath.name, serverChecksum) { damaged ->
        if (stage != null) {
            val affected = finalPieces.filter { piece -> damaged.any { it.first <= piece.end && it.last >= piece.start } }
            for (piece in affected) {
                piece.downloaded = 0
                stage.checkpoint(piece)
                while (!piece.isCompleted) {
                    downloadPiece(taskId, url, piece, partPath(piece.index), taskRateLimiter, layout, ifRange.value, totalLength, stage)
                }
            }
            stage.requireComplete(totalLength)
            return@checkAssembledFile affected.isNotEmpty()
        }
        val fetched = refetchDamagedRanges(damaged, finalPieces, ::partPath) { piece ->
            if (fetchPiece != null) fetchPiece(piece, partPath(piece.index), taskRateLimiter, layout)
            else downloadPiece(taskId, url, piece, partPath(piece.index), taskRateLimiter, layout, ifRange.value, totalLength)
        }
        if (fetched) assemblePieces(finalPieces, ::partPath, destOkioPath)
        fetched
    }
    val savedPath = publishVerified(taskId, cachePath, false, finalDestPath.toPath(), totalLength, integrity)
    deleteParts()
    destOkioPath.parent?.let { deleteRecursively(it) }

    val doneChunks = layout.snapshot().map {
        it.copy(
            isCompleted = true,
            isActive = false,
            downloadedBytes = it.endByte - it.startByte + 1,
            speedBytesPerSec = 0L
        )
    }
    updateTaskState(taskId) {
        it.copy(
            fileName = savedPath.name,
            status = DownloadStatus.COMPLETED,
            downloadedBytes = totalLength,
            totalBytes = totalLength,
            progress = 1.0f,
            downloadSpeedBytesPerSec = 0L,
            chunks = doneChunks,
            checksumVerified = integrity.verified ?: it.checksumVerified,
            currentStepText = integrity.note ?: it.currentStepText
        )
    }
}

/** Downloads one piece into its part file, stopping at the piece's (possibly shrinking) end. */
internal const val PIECE_STALL_MS = 20_000L

internal suspend fun HttpChunkDownloader.downloadPiece(
    taskId: String,
    url: String,
    piece: ChunkLayout.Piece,
    partPath: okio.Path,
    rateLimiter: com.michelle.raouf.fetch_jet.core.network.RateLimiter,
    layout: ChunkLayout,
    ifRange: String,
    expectedSize: Long,
    stage: HttpRangeFile? = null
) {
    run {
        val existing = if (stage != null) piece.downloaded else
            if (AppFileSystem.exists(partPath)) AppFileSystem.metadataOrNull(partPath)?.size
                ?: 0L else 0L
        // The part file is the truth for how much of the piece is on disk.
        piece.downloaded = min(existing, piece.length)
        if (piece.downloaded < existing) {
            // Part is longer than the piece (split happened while writing): trim it.
            trimFile(partPath, piece.downloaded)
        }
        if (piece.isCompleted) return@run
        val from = piece.start + piece.downloaded
        val to = piece.end

        transferClient(taskId, url).prepareGet(url) {
            timeout {
                connectTimeoutMillis = PIECE_STALL_MS
                socketTimeoutMillis = PIECE_STALL_MS
            }
            applyDownloadHeaders(url, taskHeaders(taskId, url))
            header(HttpHeaders.Range, "bytes=$from-$to")
            if (ifRange.isNotEmpty()) header(HttpHeaders.IfRange, ifRange)
        }.execute { response ->
            // A server that ignores Range answers 200 with the WHOLE file; appending
            // that to a part would corrupt it. Ranged requests must get 206.
            if (response.status.value == 200 && ifRange.isNotEmpty()) throw FullResponseToConditionalRange()
            if (response.status.value == 200) {
                throw RangeNotHonouredException("Piece ${piece.index}: server answered 200 to a Range request (no ranges)")
            }
            if (response.status.value == 429 || response.status.value == 503) {
                throw ServerBusyException(
                    "Piece ${piece.index}: HTTP ${response.status.value}",
                    parseRetryAfterMs(response.headers[HttpHeaders.RetryAfter], currentEpochMs())
                )
            }
            if (response.status.value != 206) {
                if (isHttpLinkUnavailable(response.status.value)) {
                    throw HttpLinkUnavailableException("HTTP ${response.status.value}")
                }
                // 416 / 429 / 5xx: a transient problem, worth the retries.
                throw Exception("Piece ${piece.index}: HTTP ${response.status.value}")
            }
            if (!matchesPieceRange(response.headers[HttpHeaders.ContentRange], from, to, expectedSize)) {
                throw Exception("Piece ${piece.index}: invalid Content-Range for bytes=$from-$to")
            }
            val responseTag = response.headers[HttpHeaders.ETag]
            if (ifRange.startsWith("\"") && responseTag != null && responseTag != ifRange) {
                throw FileChangedException("The file changed on the server while it was downloading")
            }
            val last = response.headers[HttpHeaders.ContentRange]!!.substringBefore('/').substringAfter('-').trim().toLong()
            val before = piece.downloaded
            var durable = before
            val checkpoint: (suspend () -> Unit)? = if (stage != null && ifRange.length >= 2 && ifRange.startsWith("\"") && ifRange.endsWith("\"") && responseTag == ifRange) {
                { localWrite { stage.checkpoint(piece) }; durable = piece.downloaded }
            } else null
            try {
                pumpPiece(response.downloadChannel(), piece, stage?.path ?: partPath, rateLimiter, layout,
                    if (stage == null) null else from, last - from + 1, checkpoint)
                check(piece.downloaded > before) { "No range progress" }
                if (stage != null) localWrite { stage.checkpoint(piece) }
            } catch (e: CancellationException) {
                if (stage != null && piece.downloaded > before && !piece.isCompleted) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                        localWrite { stage.checkpoint(piece) }
                    }
                }
                throw e
            } catch (e: Exception) {
                if (stage != null && e !is LocalWriteFailure &&
                    piece.downloaded > before && !piece.isCompleted && e !is IllegalStateException) {
                    localWrite { stage.checkpoint(piece) }
                } else if (stage != null) {
                    if (e is LocalWriteFailure) piece.downloaded = durable
                    else {
                        piece.downloaded = before
                        if (durable > before) localWrite { stage.checkpoint(piece) }
                    }
                }
                throw e
            }
        }
    }
}

internal fun parseRetryAfterMs(header: String?, nowMs: Long): Long? {
    val value = header?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (value.all { it in '0'..'9' }) {
        val seconds = value.trimStart('0').ifEmpty { "0" }.toLongOrNull() ?: return Long.MAX_VALUE
        return seconds.coerceAtMost(Long.MAX_VALUE / 1000) * 1000
    }
    val deadline = runCatching { value.fromHttpToGmtDate().timestamp }.getOrNull() ?: return null
    return (deadline - nowMs).coerceAtLeast(0)
}

private val pieceContentRange = Regex("""bytes ([0-9]+)-([0-9]+)/(\*|[0-9]+)""", RegexOption.IGNORE_CASE)

internal fun matchesPieceRange(header: String?, start: Long, end: Long, expected: Long = 0L): Boolean {
    val match = header?.trim()?.let(pieceContentRange::matchEntire) ?: return false
    val (first, last, total) = match.destructured
    val sentEnd = last.toLongOrNull() ?: return false
    if (expected > 0 && total.toLongOrNull() != expected) return false
    return first.toLongOrNull() == start && sentEnd in start..end &&
        (total == "*" || total.toLongOrNull()?.let { it > sentEnd } == true)
}

/** Copies a connection's bytes into the piece's part file, up to the piece's (possibly shrinking) end. */
internal suspend fun pumpPiece(
    channel: ByteReadChannel,
    piece: ChunkLayout.Piece,
    partPath: okio.Path,
    rateLimiter: com.michelle.raouf.fetch_jet.core.network.RateLimiter,
    layout: ChunkLayout,
    positionAt: Long? = null,
    responseLength: Long = Long.MAX_VALUE,
    checkpoint: (suspend () -> Unit)? = null
) {
    val writer = PartWriter(partPath, positionAt = positionAt)
    var windowStart = TimeSource.Monotonic.markNow()
    var windowBytes = 0L
    val runStart = TimeSource.Monotonic.markNow()
    val runFrom = piece.downloaded
    fun nextCheckpoint(count: Long) = count + maxOf(2L * IO_BLOCK, count).coerceAtMost(Long.MAX_VALUE - count)
    var checkpointAt = nextCheckpoint(runFrom)
    try {
        while (!channel.isClosedForRead) {
            val read = channel.readAvailable(writer.array, writer.position, writer.room)
            if (read <= 0) break
            // The end may have moved closer (another worker took the tail of this piece).
            val allowed = min(piece.length - piece.downloaded, responseLength - (piece.downloaded - runFrom))
            if (allowed <= 0) break
            if (positionAt != null) check(read <= allowed) { "Range body exceeds declared length" }
            val n = min(read.toLong(), allowed).toInt()
            writer.added(n)
            piece.downloaded += n
            if (checkpoint != null && !piece.isCompleted && piece.downloaded >= checkpointAt) {
                writer.sync()
                checkpoint()
                checkpointAt = nextCheckpoint(piece.downloaded)
            }
            piece.lastError = null
            layout.lastProgressMs = layout.nowMs()
            windowBytes += n
            val elapsed = windowStart.elapsedNow().inWholeMilliseconds
            if (elapsed >= 1000) {
                piece.speedBytesPerSec = windowBytes * 1000 / elapsed
                layout.noteSpeed(piece.speedBytesPerSec)
                windowStart = TimeSource.Monotonic.markNow(); windowBytes = 0
                if (layout.isStraggler(piece, allowEarlyRestart = true)) throw SlowConnectionException()
            }
            rateLimiter.acquire(n)
            if (piece.isCompleted || piece.downloaded - runFrom == responseLength) break
        }
        if (positionAt != null) {
            check(piece.downloaded - runFrom == responseLength) { "Short range response" }
            check(channel.readAvailable(writer.array, 0, 1) == -1) { "Range body exceeds declared length" }
        }
        writer.flush()
        val runMs = runStart.elapsedNow().inWholeMilliseconds
        val got = piece.downloaded - runFrom
        if ((runMs >= 200 && got >= 64 * 1024) || (runMs >= 20 && got >= 256 * 1024)) layout.noteSpeed(got * 1000 / runMs)
    } finally {
        writer.close()
    }
}

/** After a 200 to a conditional range request: what the server says about its file now (null when it does not do ranges at all). */
internal suspend fun HttpChunkDownloader.probeIdentity(taskId: String, url: String): FileIdentity? = try {
    transferClient(taskId, url).prepareGet(url) {
        applyDownloadHeaders(url, taskHeaders(taskId, url))
        header(HttpHeaders.Range, "bytes=0-0")
    }.execute { response ->
        if (response.status.value != 206) null
        else FileIdentity(
            etag = response.headers[HttpHeaders.ETag]?.trim().orEmpty(),
            lastModified = response.headers[HttpHeaders.LastModified]?.trim().orEmpty(),
            size = response.headers[HttpHeaders.ContentRange]?.substringAfterLast('/')?.trim()?.toLongOrNull() ?: -1L
        )
    }
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

/** True when neither the task nor the app setting fixes the connection count: the tuner chooses it. */
internal fun HttpChunkDownloader.connectionsAreAuto(taskId: String): Boolean {
    val task = tasksState.value[taskId]
    return task?.maxConnections?.takeIf { it > 0 } == null &&
            com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings.connections.value <= 0
}

/** Connections for this task: its own setting, else the app setting, else by file size. */
internal fun HttpChunkDownloader.connectionsFor(taskId: String, totalLength: Long): Int {
    val task = tasksState.value[taskId]
    val wanted = task?.maxConnections?.takeIf { it > 0 }
        ?: com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings.connections.value.takeIf { it > 0 }
        ?: calculateOptimalChunkCount(totalLength)
    // No point in more pieces than 512 KB each.
    val byPieceSize = (totalLength / (512L * 1024)).toInt().coerceAtLeast(1)
    return wanted.coerceIn(1, ChunkLayout.MAX_CONNECTIONS).coerceAtMost(byPieceSize)
}

internal suspend fun HttpChunkDownloader.downloadSingleStream(
    taskId: String,
    url: String,
    cachePath: String,
    finalDestPath: String,
    totalLength: Long,
    identity: FileIdentity? = null,
    serverChecksum: ServerChecksum? = null
) {
    val destPath = "$cachePath.part"
    val emptyModel = tasksState.value[taskId]?.modelBytes == 0L
    val targetOkioPath = destPath.toPath()
    try {
        targetOkioPath.parent?.let { parentDir ->
            AppFileSystem.createDirectories(parentDir)
        }
    } catch (_: Exception) {
    }

    var initialExisting = 0L
    if (AppFileSystem.exists(targetOkioPath)) {
        initialExisting = AppFileSystem.metadataOrNull(targetOkioPath)?.size ?: 0L
    }
    directBudget.reserve(taskId, storageAt(targetOkioPath.parent), storageAt(finalDestPath.toPath().parent),
        totalLength, initialExisting, false)
    val validator = identity?.strongETag
    val initialStartByte =
        if (validator != null && initialExisting in 1 until totalLength) initialExisting else 0L

    updateTaskState(taskId) {
        it.copy(
            status = DownloadStatus.DOWNLOADING,
            downloadedBytes = initialStartByte,
            totalBytes = totalLength.coerceAtLeast(0L)
        )
    }

    var completedSize: Long
    do {
        completedSize = fetchWithRetry {
            var existingBytes = 0L
            if (AppFileSystem.exists(targetOkioPath)) {
                existingBytes = AppFileSystem.metadataOrNull(targetOkioPath)?.size ?: 0L
            }
            val startByte =
                if (validator != null && existingBytes in 1 until totalLength) existingBytes else 0L

            val downloaded = HostTransfers.shared.transfer(url, taskId, ConnectionTuner.START_CONNECTIONS) {
                transferClient(taskId, url).prepareGet(url) {
                    applyDownloadHeaders(url, taskHeaders(taskId, url))
                    if (startByte > 0) {
                        header(HttpHeaders.Range, "bytes=$startByte-")
                        header(HttpHeaders.IfRange, checkNotNull(validator))
                    }
                }.execute { response ->
                    if (response.status.value == 429 || response.status.value == 503) {
                        throw ServerBusyException(
                            "HTTP ${response.status.value}",
                            parseRetryAfterMs(response.headers[HttpHeaders.RetryAfter], currentEpochMs())
                        )
                    }
                    if (!response.status.isSuccess() && response.status.value != 206) {
                        if (isHttpLinkUnavailable(response.status.value)) {
                            throw HttpLinkUnavailableException("HTTP ${response.status.value}")
                        }
                        throw Exception("HTTP Error ${response.status.value}")
                    }
                    // Resume asked for a Range but the server sent the whole file (200):
                    // start over from byte 0 instead of appending a second copy.
                    val resumed = startByte > 0 && response.status.value == 206
                    if (response.status.value == 206 && !resumed) {
                        check(totalLength > 0 && matchesPieceRange(response.headers[HttpHeaders.ContentRange],
                            0, totalLength - 1, totalLength)) { "Unexpected partial response" }
                    }
                    val responseTag = response.headers[HttpHeaders.ETag]
                    if (validator != null && responseTag != null && responseTag != validator) {
                        throw FileChangedException("The file changed on the server while it was downloading")
                    }
                    if (resumed && !matchesPieceRange(response.headers[HttpHeaders.ContentRange], startByte, totalLength - 1, totalLength)) {
                        throw Exception("Invalid Content-Range for bytes=$startByte-")
                    }

                    val partial = response.status.value == 206
                    val responseEnd = if (partial) {
                        response.headers[HttpHeaders.ContentRange]!!
                            .substringBefore('/').substringAfter('-').trim().toLong() + 1
                    } else totalLength
                    if (partial && responseEnd < totalLength &&
                        (validator == null || (!resumed && responseTag != validator))) {
                        throw RangeNotHonouredException("Cannot continue partial responses without a verified file identity")
                    }

                    val channel: ByteReadChannel = response.downloadChannel()
                    val writer = PartWriter(targetOkioPath, truncate = !resumed)

                    var downloaded = if (resumed) startByte else 0L
                    val timeSource = TimeSource.Monotonic
                    val startMark = timeSource.markNow()
                    val speedometer = Speedometer(windowDurationMs = 1200L)
                    val rateLimiter = com.michelle.raouf.fetch_jet.core.network.RateLimiter {
                        speedLimitProvider(taskId)
                    }

                    var excess = false
                    try {
                        try {
                            var lastUpdateMs = 0L
                            val updateIntervalMs = 200L

                            while (!channel.isClosedForRead) {
                                val read = channel.readAvailable(writer.array, writer.position, writer.room)
                                if (read <= 0) break

                                if (emptyModel || (responseEnd > 0 && read.toLong() > responseEnd - downloaded)) {
                                    excess = true
                                    error("Response exceeds its declared range or file length")
                                }
                                writer.added(read)
                                downloaded += read
                                rateLimiter.acquire(read)

                                val nowMs = startMark.elapsedNow().inWholeMilliseconds
                                if (nowMs - lastUpdateMs >= updateIntervalMs) {
                                    lastUpdateMs = nowMs
                                    val speed = speedometer.recordSample(nowMs, downloaded)

                                    val prog = if (totalLength > 0) (downloaded.toFloat() / totalLength).coerceIn(0f, 0.99f) else 0f
                                    updateTaskState(taskId) {
                                        it.copy(
                                            downloadedBytes = downloaded,
                                            totalBytes = totalLength.coerceAtLeast(0L),
                                            progress = prog,
                                            downloadSpeedBytesPerSec = speed
                                        )
                                    }
                                }
                            }
                            writer.flush()
                        } finally {
                            writer.close()
                        }

                        if (responseEnd > 0 && downloaded != responseEnd) {
                            throw Exception("Connection closed early: got $downloaded of $responseEnd bytes")
                        }
                    } catch (e: Exception) {
                        if ((partial || excess) && e !is CancellationException && e !is LocalWriteFailure) {
                            trimFile(targetOkioPath, if (resumed) startByte else 0L)
                        }
                        throw e
                    }
                    downloaded
                }
            }

            downloaded
        }
    } while (totalLength > 0 && completedSize < totalLength)

    val integrity = checkAssembledFile(taskId, targetOkioPath, finalDestPath.toPath().name, serverChecksum)
    val savedPath = publishVerified(taskId, cachePath, true, finalDestPath.toPath(), completedSize, integrity)
    targetOkioPath.parent?.let { deleteRecursively(it) }
    updateTaskState(taskId) {
        it.copy(
            fileName = savedPath.name,
            status = DownloadStatus.COMPLETED,
            downloadedBytes = completedSize,
            totalBytes = completedSize,
            progress = 1f,
            downloadSpeedBytesPerSec = 0L,
            checksumVerified = integrity.verified ?: it.checksumVerified,
            currentStepText = integrity.note ?: it.currentStepText
        )
    }
}
