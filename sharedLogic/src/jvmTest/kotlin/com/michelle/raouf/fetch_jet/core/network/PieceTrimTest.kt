package com.michelle.raouf.fetch_jet.core.network

import com.michelle.raouf.fetch_jet.feature.http_downloader.LocalWriteFailure
import com.michelle.raouf.fetch_jet.feature.http_downloader.trimFile
import okio.Path.Companion.toPath
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PieceTrimTest {
    @Test
    fun preservesPrefixAndPropagatesUnusablePathAndInvalidLength() {
        val root = createTempDirectory("fj-trim-").toFile()
        try {
            val bytes = ByteArray(256 * 1024) { (it % 251).toByte() }
            val part = root.resolve("media.part0")
            part.writeBytes(bytes)
            trimFile(part.path.toPath(), 8192)
            assertContentEquals(bytes.copyOf(8192), part.readBytes())
            assertFailsWith<LocalWriteFailure> { trimFile(part.path.toPath(), 8193) }
            assertContentEquals(bytes.copyOf(8192), part.readBytes())
            val missing = root.resolve("missing.part1")
            assertFailsWith<LocalWriteFailure> { trimFile(missing.path.toPath(), 0) }
            assertFalse(missing.exists())
            assertFailsWith<LocalWriteFailure> { trimFile(root.path.toPath(), 0) }
            assertTrue(root.isDirectory)
            assertContentEquals(bytes.copyOf(8192), part.readBytes())
        } finally {
            root.deleteRecursively()
        }
    }
}
