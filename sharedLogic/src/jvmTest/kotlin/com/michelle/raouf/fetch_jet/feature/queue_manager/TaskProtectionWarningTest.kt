package com.michelle.raouf.fetch_jet.feature.queue_manager

import com.michelle.raouf.fetch_jet.core.security.Secrets
import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import okio.Path.Companion.toPath

class TaskProtectionWarningTest {
    @Test
    fun failedTaskProtectionSignalsAndPersistsUntilRecovered() {
        val root = Files.createTempDirectory("fj-protection-warning").toFile()
        val marker = root.resolve("warning")
        try {
            val warning = TaskProtectionWarning(marker.path.toPath())
            val task = PersistedTask(id = "synthetic", url = "https://example.invalid/connect")
                .toTask("/default", DownloadStatus.PAUSED)
            assertFalse(warning.active.value)
            TaskCache.encode(listOf(task), onProtectionFailure = { warning.record(true) }) {
                throw Secrets.ProtectionUnavailable()
            }
            assertTrue(warning.active.value)
            assertEquals("1", marker.readText())
            val restarted = TaskProtectionWarning(marker.path.toPath())
            assertTrue(restarted.active.value)
            TaskCache.encode(listOf(task), onProtectionFailure = { error("unexpected failure") }) {
                "fjenc1:fixture"
            }
            restarted.record(false)
            assertFalse(TaskProtectionWarning(marker.path.toPath()).active.value)
            assertFalse(marker.exists())
        } finally {
            root.deleteRecursively()
        }
    }
}
