package com.michelle.raouf.fetch_jet.feature.http_downloader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChunkLayoutManifestTest {
    private fun parse(manifest: String, total: Long = 1000L, parts: Map<Int, Long> = emptyMap()) =
        ChunkLayout.fromManifest(manifest, total) { parts[it] ?: 0L }

    @Test
    fun failedManifestWriteStaysDirtyUntilSuccessfulRetry() = kotlinx.coroutines.runBlocking {
        val total = 8L * 1024 * 1024
        val chunks = assertNotNull(parse("0 0 ${total - 1}", total = total))
        val layout = ChunkLayout(chunks)
        assertNotNull(layout.next())
        assertNotNull(layout.next())
        val expected = layout.manifest()
        assertEquals(2, assertNotNull(parse(expected, total = total)).size)
        var writeCalls = 0
        kotlin.test.assertFailsWith<java.io.IOException> {
            layout.persistChanges {
                writeCalls++
                assertEquals(expected, it)
                throw java.io.IOException("controlled write failure")
            }
        }
        layout.persistChanges {
            writeCalls++
            assertEquals(expected, it)
        }
        layout.persistChanges { kotlin.test.fail("Clean manifest must not be rewritten") }
        assertEquals(2, writeCalls)
    }

    @Test
    fun acceptsAWholeManifestAndCapsPartBytes() {
        val chunks = parse("0 0 499\n1 500 999", parts = mapOf(0 to 500L, 1 to 700L))
        assertNotNull(chunks)
        assertEquals(2, chunks.size)
        assertTrue(chunks.all { it.isCompleted })
        assertEquals(500L, chunks[1].downloadedBytes)
    }

    @Test
    fun acceptsPiecesOutOfOrderAndUnknownTotal() {
        assertNotNull(parse("1 500 999\n0 0 499"))
        assertNotNull(parse("0 0 499\n1 500 999", total = 0L))
    }

    @Test
    fun rejectsAManifestCutShort() {
        assertNull(parse("0 0 499\n1 500 99"))
        assertNull(parse("0 0 499"))
        assertNull(parse("0 0 499\n1 500"))
        assertNull(parse(""))
    }

    @Test
    fun rejectsGapsOverlapsAndDuplicates() {
        assertNull(parse("0 0 499\n1 501 999"))
        assertNull(parse("0 0 500\n1 500 999"))
        assertNull(parse("0 0 499\n0 500 999"))
        assertNull(parse("0 1 500\n1 501 999"))
    }

    @Test
    fun rejectsBadRangesAndAnotherFileSize() {
        assertNull(parse("0 0 499\n1 500 1000"))
        assertNull(parse("0 0 499\n1 999 500"))
        assertNull(parse("-1 0 499\n1 500 999"))
        assertNull(parse("0 0 499\n1 500 999", total = 2000L))
    }
}
