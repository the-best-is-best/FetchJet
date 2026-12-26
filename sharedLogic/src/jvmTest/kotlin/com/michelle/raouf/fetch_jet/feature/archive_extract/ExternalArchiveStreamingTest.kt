package com.michelle.raouf.fetch_jet.feature.archive_extract

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.Path.Companion.toOkioPath
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ExternalArchiveStreamingTest {
    private val work = Files.createTempDirectory("fj-external-stream").toFile()
    private val archive = File(work, "fixture.7z").apply { writeBytes(byteArrayOf(1)) }

    @AfterTest fun cleanup() { work.deleteRecursively() }

    private fun file(name: String, size: Long, crc: Long? = null) =
        ExternalEntry(name, size, isDirectory = false, isLink = false, crc = crc)

    private fun extract(access: ExternalArchiveAccess, limits: ExtractLimits = ExtractLimits()) =
        runBlocking {
            ArchiveExtractor.extractWithStorage(archive.toOkioPath(), limits = limits,
                place = ExtractPlace.ALWAYS_FOLDER, storageLookup = { null }, externalAccess = access)
        }

    private fun fixture(entries: List<ExternalEntry>, data: Map<String, ByteArray>, after: () -> Unit = {}) =
        ExternalArchiveAccess(available = { true }, list = { _, _ -> entries }, stream = { _, entry, _, consume ->
            consume(Buffer().write(data.getValue(entry.path)))
            after()
        })

    private fun noPublication() {
        assertEquals(listOf("fixture.7z"), work.list()!!.sorted())
        assertContentEquals(byteArrayOf(1), archive.readBytes())
    }

    @Test fun declaredFilesAndEmptyDirectoriesAreExtractedFromStreams() {
        val data = mapOf("dir/a.bin" to byteArrayOf(1, 2, 3), "empty.txt" to byteArrayOf())
        val entries = listOf(ExternalEntry("empty-dir", 0, true, false),
            file("dir/a.bin", 3, 0x55bc801dL), file("empty.txt", 0, 0L))
        val result = extract(fixture(entries, data))
        val out = File(result.destination)
        assertContentEquals(data.getValue("dir/a.bin"), File(out, "dir/a.bin").readBytes())
        assertEquals(0L, File(out, "empty.txt").length())
        assertTrue(File(out, "empty-dir").isDirectory)
        assertEquals(2, result.files)
        assertEquals(3L, result.bytes)
    }

    @Test fun excessStreamBytesAreRejectedEvenWhenListingClaimsSmallSize() {
        val data = mapOf("good.txt" to byteArrayOf(9), "big.bin" to ByteArray(131072))
        val entries = listOf(file("good.txt", 1), file("big.bin", 3))
        assertFailsWith<ArchiveException> { extract(fixture(entries, data), ExtractLimits(maxBytes = 4)) }
        noPublication()
    }

    @Test fun shortStreamAndBadCrcDoNotPublishPartialOutput() {
        for ((entry, data) in listOf(file("short", 8) to byteArrayOf(1),
                file("crc", 3, 0L) to byteArrayOf(1, 2, 3))) {
            assertFailsWith<ArchiveException> { extract(fixture(listOf(entry), mapOf(entry.path to data))) }
            noPublication()
        }
    }

    @Test fun expansionRatioIsAppliedWhileReadingExternalStream() {
        val entry = file("big", 500)
        assertFailsWith<ArchiveException> {
            extract(fixture(listOf(entry), mapOf(entry.path to ByteArray(500))),
                ExtractLimits(maxBytes = 1000, ratioGuardFrom = 10, maxRatio = 2))
        }
        noPublication()
    }

    @Test fun failureAfterStdoutAndCancellationBothRollBackStaging() {
        val entry = file("good.txt", 1)
        val content = mapOf(entry.path to byteArrayOf(1))
        assertFailsWith<ArchiveException> {
            extract(fixture(listOf(entry), content) { throw ArchiveException("synthetic archiver exit 2") })
        }
        noPublication()
        assertFailsWith<CancellationException> {
            extract(fixture(listOf(entry), content) { throw CancellationException("synthetic cancel") })
        }
        noPublication()
    }

    @Test fun anUnsafeListingNeverOpensAnExternalStream() {
        var opens = 0
        val access = ExternalArchiveAccess(available = { true },
            list = { _, _ -> listOf(file("a.txt", 1), file("A.txt", 1)) },
            stream = { _, _, _, _ -> opens++ })
        assertFailsWith<ArchiveException> { extract(access) }
        assertEquals(0, opens)
        noPublication()
    }
}
