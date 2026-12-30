package com.michelle.raouf.fetch_jet.feature.torrent_engine

import com.michelle.raouf.fetch_jet.core.filesystem.PathResolver
import com.michelle.raouf.fetch_jet.core.filesystem.relocateAppPath
import com.michelle.raouf.fetch_jet.core.filesystem.volumeAt
import com.michelle.raouf.fetch_jet.core.power.SystemPower
import com.michelle.raouf.fetch_jet.core.startup.StartupLauncher
import com.michelle.raouf.fetch_jet.feature.http_downloader.HttpChunkDownloader
import com.michelle.raouf.fetch_jet.feature.http_downloader.createHttpEngine
import com.michelle.raouf.fetch_jet.utils.formatBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SourceSetBoundaryTest {
    @Test
    fun jvmResolvesSharedTorrentStreamerFormattersAndDesktopActuals() {
        val streamerRef = ::streamUrlToFile
        assertNotNull(streamerRef)
        assertTrue(formatBytes(1024L).contains("1.0 KB"))
        assertTrue(SystemPower.isSupported)
        assertFalse(StartupLauncher.isSupported)
        assertNotNull(volumeAt("."))
        assertTrue(createHttpEngine(PathResolver()) { 0L } is HttpChunkDownloader)
        assertEquals("/sample/file.bin", relocateAppPath("/sample/file.bin"))
    }
}
