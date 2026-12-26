package com.michelle.raouf.fetch_jet.core.filesystem

import kotlin.test.Test
import kotlin.test.assertEquals

class PathResolverFileNameTest {
    private val resolver = PathResolver()

    @Test
    fun emptyOrWhitespaceNamesUseFallback() {
        for (input in listOf("", " ", "   ", "\u00a0")) {
            assertEquals("download_file", resolver.sanitizeFileName(input), "input=$input")
        }
    }

    @Test
    fun dotOnlyNamesUseFallback() {
        for (input in listOf(".", "..", "...", ".....", "  ..  ")) {
            assertEquals("download_file", resolver.sanitizeFileName(input), "input=$input")
        }
    }

    @Test
    fun encodedDotOnlyNamesAreCheckedAfterDecoding() {
        for (input in listOf("\\u002e", "\\u002e\\u002e", "_u002e_u002e", "  _u002e  ")) {
            assertEquals("download_file", resolver.sanitizeFileName(input), "input=$input")
        }
    }

    @Test
    fun normalNamesAndSanitizedSeparatorsRemainUsable() {
        assertEquals("report.pdf", resolver.sanitizeFileName("report.pdf"))
        assertEquals("folder_report.pdf", resolver.sanitizeFileName("folder/report.pdf"))
        assertEquals("photo.jpg", resolver.sanitizeFileName("  photo.jpg  "))
    }
}
