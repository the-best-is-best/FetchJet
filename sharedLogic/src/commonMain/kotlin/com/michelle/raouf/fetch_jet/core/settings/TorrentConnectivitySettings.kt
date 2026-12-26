package com.michelle.raouf.fetch_jet.core.settings

import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.core.filesystem.PathResolver
import com.michelle.raouf.fetch_jet.core.log.AppLog
import com.michelle.raouf.fetch_jet.core.network.torrent.TorrentConnectivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import okio.Path.Companion.toPath

/** A separate non-secret file avoids rewriting saved proxy credentials or site logins. */
object TorrentConnectivitySettings {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val file get() = "${PathResolver().getSettingsDirectory()}/torrent-connectivity.json".toPath()
    private val _preferences = MutableStateFlow(load())
    val preferences = _preferences.asStateFlow()

    fun setPortMapping(on: Boolean) = set(_preferences.value.copy(portMapping = on))
    fun setDht(on: Boolean) = set(_preferences.value.copy(dht = on))
    fun setLocalDiscovery(on: Boolean) = set(_preferences.value.copy(localDiscovery = on))

    private fun load(): TorrentConnectivity = try {
        if (AppFileSystem.exists(file)) json.decodeFromString(
            TorrentConnectivity.serializer(), AppFileSystem.read(file) { readUtf8() }
        ) else TorrentConnectivity()
    } catch (_: Exception) {
        TorrentConnectivity()
    }

    private fun set(value: TorrentConnectivity): Boolean {
        if (value == _preferences.value) return true
        return try {
            val target = file
            target.parent?.let { AppFileSystem.createDirectories(it) }
            val temp = "$target.tmp".toPath()
            AppFileSystem.write(temp) {
                writeUtf8(json.encodeToString(TorrentConnectivity.serializer(), value))
            }
            AppFileSystem.atomicMove(temp, target)
            _preferences.value = value
            true
        } catch (_: Exception) {
            AppLog.e("Could not save torrent connectivity preferences")
            false
        }
    }
}
