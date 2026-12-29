package com.michelle.raouf.fetch_jet.feature.http_downloader

import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.michelle.raouf.fetch_jet.feature.queue_manager.toPersisted
import com.michelle.raouf.fetch_jet.feature.queue_manager.toTask
import com.michelle.raouf.fetch_jet.presentation.dashboard.pinnedRevision
import com.michelle.raouf.fetch_jet.presentation.dashboard.publicModelId
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toOkioPath
import kotlin.test.*

class ModelIntegrityTest {
    @Test fun acceptsOnlyExactPinnedTrees() {
        val sha = "ab".repeat(20)
        val url = "https://huggingface.co/owner/repo/tree/$sha"
        assertEquals("owner/repo", publicModelId(url))
        assertEquals(sha, pinnedRevision(url))
        for (bad in listOf("$url/foo", "$url?token=x", url.replace(sha, "main"), url.replace(sha,"../x"))) {
            assertNull(publicModelId(bad))
        }
    }

    @Test fun gitBlobSizeAndLocationSurviveTaskCache() = runBlocking {
        val base = Files.createTempDirectory("fj-model").toRealPath()
        try {
            val root = Files.createDirectory(base.resolve("model"))
            val bytes = "abc".encodeToByteArray()
            val hash = MessageDigest.getInstance("SHA-1").digest("blob 3\u0000abc".encodeToByteArray())
                .joinToString("") { "%02x".format(it) }
            val task = DownloadTask("x", "", "a.json", "$root", EngineType.HTTP_DIRECT,
                modelRoot = "$root", modelRelative = "a.json", modelBytes = 3, modelBlob = hash,
                playlistId = "hf-test")
            val saved = task.toPersisted().toTask("$base")
            assertEquals("hf-test",saved.playlistId)
            assertEquals(3L,saved.modelBytes)
            assertEquals(hash,saved.modelBlob)
            saved.checkModelPath()
            val scratch = Files.write(base.resolve("part"),bytes).toFile().toOkioPath()
            saved.checkModelFile(scratch, 3)
            assertFailsWith<ChecksumMismatchException> { saved.checkModelFile(scratch, 4) }
            Files.write(base.resolve("part"),"bad".encodeToByteArray())
            assertFailsWith<ChecksumMismatchException> { saved.checkModelFile(scratch, 3) }
            assertFails { saved.copy(modelRelative = "../a.json").checkModelPath() }
            assertFails { saved.copy(destinationPath = "$base").checkModelPath() }
            if (System.getProperty("os.name").startsWith("Linux")) {
                Files.createSymbolicLink(root.resolve("link"), base.resolve("part"))
                assertFails { saved.copy(modelRelative = "link",fileName = "link").checkModelPath() }
            }
            Unit
        } finally { base.toFile().deleteRecursively() }
    }
}
