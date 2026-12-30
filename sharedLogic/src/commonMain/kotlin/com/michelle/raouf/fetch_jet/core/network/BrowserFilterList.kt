package com.michelle.raouf.fetch_jet.core.network

import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.core.filesystem.PathResolver
import com.michelle.raouf.fetch_jet.core.util.currentEpochMs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okio.Path.Companion.toPath

@Serializable
private data class StoredFilterList(
    val hosts: List<String> = emptyList(),
    val updatedAtMs: Long = 0L
)

object BrowserFilterListStore {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val file get() = "${PathResolver().getSettingsDirectory()}/browser-filter-list.json".toPath()

    private val initial = load()
    private val _hostList = MutableStateFlow(BrowserHostList.of(initial.hosts) ?: BrowserHostList.empty)
    val hostList: StateFlow<BrowserHostList> = _hostList.asStateFlow()

    private val _domains = MutableStateFlow(initial.hosts)
    val domains: StateFlow<List<String>> = _domains.asStateFlow()

    private val _domainCount = MutableStateFlow(_hostList.value.size)
    val domainCount: StateFlow<Int> = _domainCount.asStateFlow()

    private val _updatedAtMs = MutableStateFlow(initial.updatedAtMs)
    val updatedAtMs: StateFlow<Long> = _updatedAtMs.asStateFlow()

    fun effectiveDomains(): List<String> = (BrowserFilter.domains + _domains.value).distinct()

    fun parseListText(raw: String): List<String> {
        if (raw.length > 2_000_000) return emptyList()
        val parsed = LinkedHashSet<String>()
        for (line in raw.lineSequence()) {
            if (parsed.size >= BrowserHostList.MAX) break
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!") || trimmed.startsWith("[")) continue
            val host = when {
                trimmed.startsWith("||") -> trimmed.removePrefix("||").substringBefore('^').substringBefore('$').substringBefore('/')
                trimmed.startsWith("0.0.0.0 ") || trimmed.startsWith("127.0.0.1 ") ->
                    trimmed.substringAfter(' ').substringBefore('#').trim()
                else -> trimmed.substringBefore('#').trim()
            }.lowercase()
            if (host.isEmpty() || '*' in host || ' ' in host || host == "localhost") continue
            if (BrowserHostList.of(listOf(host)) != null) parsed.add(host)
        }
        return parsed.toList()
    }

    fun applyListText(raw: String, nowMs: Long = currentEpochMs()): Boolean {
        val hosts = parseListText(raw)
        val built = BrowserHostList.of(hosts) ?: return false
        return persist(StoredFilterList(hosts = hosts, updatedAtMs = nowMs), built)
    }

    fun reset(): Boolean = persist(StoredFilterList(), BrowserHostList.empty)

    private fun load(): StoredFilterList = try {
        if (!AppFileSystem.exists(file)) StoredFilterList()
        else {
            val decoded = json.decodeFromString(StoredFilterList.serializer(), AppFileSystem.read(file) { readUtf8() })
            if (BrowserHostList.of(decoded.hosts) != null) decoded else StoredFilterList()
        }
    } catch (_: Throwable) {
        StoredFilterList()
    }

    private fun persist(stored: StoredFilterList, built: BrowserHostList): Boolean = try {
        val target = file
        target.parent?.let { AppFileSystem.createDirectories(it) }
        val tmp = "$target.tmp".toPath()
        AppFileSystem.write(tmp) {
            writeUtf8(json.encodeToString(StoredFilterList.serializer(), stored))
        }
        AppFileSystem.atomicMove(tmp, target)
        _domains.value = stored.hosts
        _hostList.value = built
        _domainCount.value = built.size
        _updatedAtMs.value = stored.updatedAtMs
        true
    } catch (_: Throwable) {
        false
    }
}

object BrowserBlockingStats {
    private val file get() = "${PathResolver().getSettingsDirectory()}/browser-blocking-stats.txt".toPath()
    private val _totalBlocked = MutableStateFlow(load())
    val totalBlocked: StateFlow<Long> = _totalBlocked.asStateFlow()

    fun recordBlocked(isPrivate: Boolean = false) {
        if (isPrivate) return
        val next = (_totalBlocked.value + 1L).coerceAtLeast(0L)
        _totalBlocked.value = next
        persist(next)
    }

    fun reset() {
        _totalBlocked.value = 0L
        persist(0L)
    }

    private fun load(): Long = try {
        if (!AppFileSystem.exists(file)) 0L
        else AppFileSystem.read(file) { readUtf8() }.trim().toLongOrNull()?.coerceAtLeast(0L) ?: 0L
    } catch (_: Throwable) {
        0L
    }

    private fun persist(value: Long) {
        try {
            val target = file
            target.parent?.let { AppFileSystem.createDirectories(it) }
            val tmp = "$target.tmp".toPath()
            AppFileSystem.write(tmp) { writeUtf8(value.toString()) }
            AppFileSystem.atomicMove(tmp, target)
        } catch (_: Throwable) {
        }
    }
}
