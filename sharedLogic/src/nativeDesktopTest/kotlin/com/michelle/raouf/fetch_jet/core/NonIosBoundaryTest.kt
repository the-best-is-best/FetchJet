package com.michelle.raouf.fetch_jet.core

import com.michelle.raouf.fetch_jet.core.filesystem.PathResolver
import com.michelle.raouf.fetch_jet.core.filesystem.relocateAppPath
import com.michelle.raouf.fetch_jet.feature.http_downloader.HttpChunkDownloader
import com.michelle.raouf.fetch_jet.feature.http_downloader.createHttpEngine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NonIosBoundaryTest {
    @Test
    fun nativeDesktopResolvesSharedNonIosEngineAndContainerPath() {
        assertTrue(createHttpEngine(PathResolver()) { 0L } is HttpChunkDownloader)
        assertEquals("/sample/file.bin", relocateAppPath("/sample/file.bin"))
    }
}
