package com.michelle.raouf.fetch_jet.core.network.torrent

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

class TorrentConnectivityTest {
    @Test
    fun oldOrEmptySettingsUseSafeDefaults() {
        assertEquals(TorrentConnectivity(false, true, false),
            Json.decodeFromString(TorrentConnectivity.serializer(), "{}"))
    }

    @Test
    fun userChoiceIsPreservedButProxyMasksLocalNetworking() {
        val preferred = TorrentConnectivity(true, true, true)
        assertEquals(TorrentConnectivity(true, true, true), preferred.effective(false, false))
        assertEquals(TorrentConnectivity(false, false, false), preferred.effective(true, true))
        assertEquals(TorrentConnectivity(false, true, false), preferred.effective(true, false))
        assertEquals(TorrentConnectivity(true, true, true), preferred.effective(false, false))
    }

    @Test
    fun explicitDhtOffSurvivesProxyChangesAndSerialization() {
        val preferred = TorrentConnectivity(true, false, false)
        assertEquals(TorrentConnectivity(false, false, false), preferred.effective(true, false))
        assertEquals(TorrentConnectivity(true, false, false), preferred.effective(false, false))
        assertEquals(preferred, Json.decodeFromString(TorrentConnectivity.serializer(),
            Json.encodeToString(TorrentConnectivity.serializer(), preferred)))
    }
}
