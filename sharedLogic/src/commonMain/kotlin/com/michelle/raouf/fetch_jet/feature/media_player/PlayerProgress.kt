package com.michelle.raouf.fetch_jet.feature.media_player

import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.core.filesystem.PathResolver
import com.michelle.raouf.fetch_jet.feature.hidden.newStoreLock
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import okio.ByteString.Companion.encodeUtf8
import okio.Path
import okio.Path.Companion.toPath
import kotlin.math.abs

object PlayerProgress {
    private const val MIN_POSITION_MS = 5_000L
    private const val MAX_END_MARGIN_MS = 15_000L
    private const val SAVE_STEP_MS = 3_000L
    private const val MAX_POSITIONS = 2_000

    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = MapSerializer(String.serializer(), String.serializer())
    private val lock = newStoreLock()

    @kotlin.concurrent.Volatile
    internal var fileOverride: String? = null

    private var loaded = false
    private var last: Map<String, String> = emptyMap()

    private var positionsLoaded = false
    private var positions: Map<String, String> = emptyMap()

    private val file get() = (fileOverride ?: "${PathResolver().getSettingsDirectory()}/player_progress.json").toPath()
    private val positionsFile get() = "${file.toString().removeSuffix(".json")}_positions.json".toPath()

    private fun load() {
        if (loaded) return
        loaded = true
        last = try {
            if (AppFileSystem.exists(file)) json.decodeFromString(serializer, AppFileSystem.read(file) { readUtf8() }) else emptyMap()
        } catch (_: Throwable) {
            emptyMap()
        }
    }

    private fun save() = write(file, last)

    private fun write(target: Path, values: Map<String, String>) {
        runCatching {
            target.parent?.let { AppFileSystem.createDirectories(it) }
            val tmp = "$target.tmp".toPath()
            AppFileSystem.write(tmp) { writeUtf8(json.encodeToString(serializer, values)) }
            AppFileSystem.atomicMove(tmp, target)
        }
    }

    private fun loadPositions() {
        if (positionsLoaded) return
        positionsLoaded = true
        positions = try {
            if (AppFileSystem.exists(positionsFile)) json.decodeFromString(serializer, AppFileSystem.read(positionsFile) { readUtf8() }) else emptyMap()
        } catch (_: Throwable) {
            emptyMap()
        }
    }

    private fun positionKey(taskId: String, hidden: Boolean): String =
        if (hidden) "h:" + taskId.encodeUtf8().sha256().hex() else taskId

    fun resumePosition(taskId: String, hidden: Boolean): Long {
        if (taskId.isEmpty()) return 0L
        return lock.withLock {
            loadPositions()
            positions[positionKey(taskId, hidden)]?.toLongOrNull() ?: 0L
        }
    }

    fun savePosition(taskId: String, hidden: Boolean, positionMs: Long, durationMs: Long, force: Boolean) {
        if (taskId.isEmpty() || durationMs <= 0L || positionMs < 0L) return
        val ended = durationMs - positionMs <= minOf(MAX_END_MARGIN_MS, durationMs / 20)
        if (ended || positionMs < MIN_POSITION_MS) return clearPosition(taskId, hidden)
        lock.withLock {
            loadPositions()
            val key = positionKey(taskId, hidden)
            val stored = positions[key]?.toLongOrNull()
            val moved = stored?.let { abs(positionMs - it) } ?: Long.MAX_VALUE
            if (moved == 0L || (!force && moved < SAVE_STEP_MS)) return@withLock
            val next = LinkedHashMap(positions)
            next.remove(key)
            next[key] = positionMs.toString()
            while (next.size > MAX_POSITIONS) next.remove(next.keys.first())
            positions = next
            write(positionsFile, positions)
        }
    }

    fun clearPosition(taskId: String, hidden: Boolean) {
        if (taskId.isEmpty()) return
        lock.withLock {
            loadPositions()
            val key = positionKey(taskId, hidden)
            if (key in positions) {
                positions = positions - key
                write(positionsFile, positions)
            }
        }
    }

    internal fun resetForTest(path: String?) = lock.withLock {
        fileOverride = path
        loaded = false
        last = emptyMap()
        positionsLoaded = false
        positions = emptyMap()
    }

    fun lastPlayed(groupKey: String): String? {
        if (groupKey.isEmpty()) return null
        return lock.withLock {
            load()
            last[groupKey]
        }
    }

    fun remember(groupKey: String, taskId: String) {
        if (groupKey.isEmpty()) return
        lock.withLock {
            load()
            if (last[groupKey] != taskId) {
                last = last + (groupKey to taskId)
                save()
            }
        }
    }

    fun clear(groupKey: String) {
        if (groupKey.isEmpty()) return
        lock.withLock {
            load()
            if (groupKey in last) {
                last = last - groupKey
                save()
            }
        }
    }
}
