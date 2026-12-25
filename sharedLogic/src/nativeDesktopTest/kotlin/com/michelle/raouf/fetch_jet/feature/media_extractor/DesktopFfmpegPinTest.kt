package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.platform.desktop.DesktopOs
import com.michelle.raouf.fetch_jet.platform.desktop.join
import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.core.util.hashFileHex
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toPath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith

class DesktopFfmpegPinTest {
    @Test fun firstRunUsesTestedImmutableFfmpegRelease() {
        val assets = desktopToolAssets
        if (assets.legacyPlayer) {
            assertTrue(assets.ffmpegUrl.contains("/b6.1.1/"))
            return
        }
        val expected = when (DesktopOs.name) {
            "Windows" -> "2fc2b6114495baaf4f86d880f180122998ba0cb6befbc96fd85c88bf400bd76d"
            "Linux" -> "7c59de2095ab24bf6fd90eff355dc238874a50b12b899e103cf43af90472df35"
            "macOS" -> "4083c5dcea9fb7359e06fc8f64ea5fe84016b15eac80326a166134862c399472"
            else -> error("Unknown desktop " + DesktopOs.name)
        }
        assertEquals(expected, assets.ffmpegSha256)
        assertTrue(assets.ffmpegUrl.contains("9.1"))
        assertTrue(!assets.ffmpegUrl.contains("/latest/"))
        assertEquals(9, assets.ffmpegMinMajor)
        assertEquals(1, assets.ffmpegMinMinor)
        assertTrue(assets.ffmpegMember != null && assets.ffmpegBinarySha256?.length == 64)
    }

    @Test fun incompatibleFfmpegDoesNotSatisfyTheModernRequirement() {
        assertTrue(ffmpegVersionAtLeast("ffmpeg version n9.1-etv.3", 9, 1))
        assertTrue(ffmpegVersionAtLeast("ffmpeg version n9.1-58-gdc3fa0e87b", 9, 1))
        assertTrue(!ffmpegVersionAtLeast("ffmpeg version 8.0.1-3ubuntu2", 9, 1))
        assertTrue(!ffmpegVersionAtLeast("ffmpeg version 9.0", 9, 1))
        assertTrue(ffmpegVersionAtLeast("ffmpeg version 6.1.1", 6, 0))
        assertTrue(!ffmpegVersionAtLeast("wrong program 9.1", 9, 1))
    }

    @Test fun pinnedArchiveActivatesOnlyAfterVerifiedExtraction() = runBlocking {
        val archive = DesktopOs.getEnv("FETCHJET_TEST_FFMPEG_ARCHIVE") ?: return@runBlocking
        val home = checkNotNull(DesktopOs.getEnv("FETCHJET_TEST_FFMPEG_HOME"))
        assertTrue(!AppFileSystem.exists(home.toPath()))
        AppFileSystem.createDirectories(home.toPath())
        val target = DesktopOs.join(home, programName("ffmpeg"))
        val bad = DesktopOs.join(home, "bad.archive")
        AppFileSystem.write(target.toPath()) { writeUtf8("previous tool") }
        AppFileSystem.write(bad.toPath()) { writeUtf8("not the pinned archive") }
        assertFailsWith<IllegalStateException> { installPinnedFfmpegArchive(home, bad) }
        assertEquals("previous tool", AppFileSystem.read(target.toPath()) { readUtf8() })
        installPinnedFfmpegArchive(home, archive)
        assertEquals(desktopToolAssets.ffmpegBinarySha256, hashFileHex(target.toPath(), "sha256"))
        assertTrue(supportedFfmpegBinary(target))
        println("Actual pinned FFmpeg activated; corrupt archive preserved prior tool: " +
            hashFileHex(target.toPath(), "sha256"))
    }
}
