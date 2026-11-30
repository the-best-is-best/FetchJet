package com.michelle.raouf.fetch_jet.feature.media_player

import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class PlayerPositionTest {
    private lateinit var dir: java.io.File
    private val progressFile get() = "${dir.path}/player_progress.json"
    private val positionsFile get() = java.io.File(dir, "player_progress_positions.json")

    @BeforeTest
    fun setUp() {
        dir = Files.createTempDirectory("fj-positions").toFile()
        PlayerProgress.resetForTest(progressFile)
    }

    @AfterTest
    fun tearDown() {
        PlayerProgress.resetForTest(null)
        dir.deleteRecursively()
    }

    private fun save(id: String, position: Long, force: Boolean = false, hidden: Boolean = false) =
        PlayerProgress.savePosition(id, hidden, position, 600_000L, force)

    @Test
    fun eachFileKeepsItsOwnPositionAfterARestart() {
        save("a", 100_000L)
        save("b", 200_000L)
        PlayerProgress.resetForTest(progressFile)
        assertEquals(100_000L, PlayerProgress.resumePosition("a", false))
        assertEquals(200_000L, PlayerProgress.resumePosition("b", false))
    }

    @Test
    fun smallStepsAreWrittenOnlyWhenForced() {
        save("a", 100_000L)
        save("a", 101_000L)
        assertEquals(100_000L, PlayerProgress.resumePosition("a", false))
        save("a", 101_000L, force = true)
        assertEquals(101_000L, PlayerProgress.resumePosition("a", false))
        save("a", 105_000L)
        assertEquals(105_000L, PlayerProgress.resumePosition("a", false))
    }

    @Test
    fun theStartAndTheEndForgetThePosition() {
        save("a", 100_000L)
        save("a", 2_000L, force = true)
        assertEquals(0L, PlayerProgress.resumePosition("a", false))
        save("a", 100_000L)
        save("a", 590_000L, force = true)
        assertEquals(0L, PlayerProgress.resumePosition("a", false))
    }

    @Test
    fun anUnknownLengthChangesNothing() {
        save("a", 100_000L)
        PlayerProgress.savePosition("a", false, 0L, 0L, true)
        assertEquals(100_000L, PlayerProgress.resumePosition("a", false))
    }

    @Test
    fun aHiddenFileIsStoredWithoutItsId() {
        save("secret-id", 100_000L, hidden = true)
        assertEquals(100_000L, PlayerProgress.resumePosition("secret-id", true))
        assertFalse("secret-id" in positionsFile.readText())
    }

    @Test
    fun aBrokenFileStartsFromTheBeginning() {
        positionsFile.writeText("{\"a\":")
        assertEquals(0L, PlayerProgress.resumePosition("a", false))
        save("a", 100_000L)
        assertEquals(100_000L, PlayerProgress.resumePosition("a", false))
    }
}
