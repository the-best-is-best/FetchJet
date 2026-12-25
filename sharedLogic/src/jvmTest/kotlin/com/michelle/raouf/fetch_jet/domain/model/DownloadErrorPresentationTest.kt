package com.michelle.raouf.fetch_jet.domain.model

import com.michelle.raouf.fetch_jet.core.i18n.data_provider.ArabicProvider
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.EnglishProvider
import com.michelle.raouf.fetch_jet.feature.torrent_engine.TORRENT_ESCAPES_FOLDER_ERROR
import com.michelle.raouf.fetch_jet.core.i18n.start.localizeStep
import com.tbib.kmp_localization.LocalizationManager
import com.michelle.raouf.fetch_jet.feature.row_menu.RowMenu
import com.michelle.raouf.fetch_jet.feature.row_menu.RowMenuEntry
import kotlin.test.*

class DownloadErrorPresentationTest {
    private val strings = EnglishProvider
    private val secret = """E:\private\staging\film.webm https://user:pass@example.invalid/v?token=PRIVATE Authorization: Bearer abcdef"""
    private val task = DownloadTask(id = "test", fileName = "test.zip", destinationPath = "", engineType = EngineType.HTTP_DIRECT,
        url = "https://example.invalid/v?token=PRIVATE", status = DownloadStatus.ERROR)
    private val clip = task.copy(engineType = EngineType.MEDIA_STREAM, fileName = "film.webm", clipStart = "122", clipEnd = "185",
        downloadedBytes = 4077669L, retainedSection = RetainedSectionState.UNVERIFIED)

    @BeforeTest
    fun english() {
        LocalizationManager.registerProviders(strings, ArabicProvider)
        LocalizationManager.changeLanguage("en")
    }

    private fun checkError(raw: String, input: DownloadTask = task): DownloadErrorInfo {
        val info = assertNotNull(DownloadErrorClassifier.classify(input.copy(errorMessage = raw)))
        val text = listOf(info.listSummary, info.summary, info.actionLabel, info.helpTitle, info.helpSteps, info.technicalDetails).joinToString()
        for (sensitive in listOf("private", "film.webm", "example.invalid", "user:pass", "abcdef", "session=xyz", "/Users/", "E:\\"))
            assertFalse(text.contains(sensitive, ignoreCase = true), "sensitive output: $sensitive")
        assertTrue(info.helpSteps.isNotEmpty())
        return info
    }

    @Test
    fun fallbackProgressAndEngineErrorsDoNotEchoTheException() {
        for (prefix in listOf("Single connection · ", "Media engine not ready: ", "BitTorrent engine failed to start: ")) {
            val message = localizeStep(prefix + secret + " · session=xyz")
            assertFalse("private" in message || "example.invalid" in message || "xyz" in message)
        }
        assertEquals(strings.stepSingleConnection + " · " + strings.stepServerNoRanges,
            localizeStep("Single connection · Piece 1: server answered 200 to a Range request (no ranges)"))
    }

    @Test
    fun savedBytesThatFailedValidationDoNotOfferRetry() {
        for (raw in listOf("Saved download is missing or changed", "Unreadable resource identity. Saved bytes have been preserved.",
            "Interrupted destination copy changed. Files preserved.", "Unexpected local file size", "Local file size changed", "Incomplete local file",
            "Invalid download map. Start over to replace unverified parts.", "Invalid Content-Range for bytes=100-")) {
            val info = checkError(raw)
            assertEquals(DownloadErrorAction.NONE, info.action, raw)
            assertNotEquals(strings.errorUnknownSummary, info.summary)
        }
    }

    @Test
    fun inspectionDoesNotEchoTheExtractorOrLocalPath() {
        val fallback = strings.sysUnableToFetchFormats
        assertEquals(fallback, DownloadErrorClassifier.inspectionMessage("ERROR: [site] $secret", fallback))
        assertEquals(strings.errorTempSummary, DownloadErrorClassifier.inspectionMessage("HTTP 503 $secret", fallback))
        assertFalse(DownloadErrorClassifier.inspectionMessage("no such file: $secret", fallback).contains("private"))
    }

    @Test
    fun unknownReasonNeverExposesRawDetails() {
        val info = checkError("IOException: $secret")
        assertEquals(strings.errorUnknownSummary, info.summary)
        assertEquals(DownloadErrorAction.RETRY, info.action)
    }

    @Test
    fun networkDetailsKeepStatusOnly() {
        val info = checkError("HTTP 503 $secret")
        assertEquals("HTTP 503", info.technicalDetails)
        assertEquals(DownloadErrorAction.RETRY, info.action)
        assertEquals(DownloadErrorCategory.TEMPORARY_FAILURE, checkError("Host not found: example.invalid").category)
    }

    @Test
    fun secretQueryIsNotAnExpiredLinkSignal() {
        val info = checkError("connection timed out https://example.invalid/v?signature=PRIVATE")
        assertEquals(DownloadErrorCategory.TEMPORARY_FAILURE, info.category)
    }

    @Test
    fun expiredLinksOnlyOfferSupportedRefresh() {
        assertEquals(DownloadErrorAction.REFRESH_LINK, checkError("HTTP 410 $secret").action)
        assertEquals(DownloadErrorAction.NONE, checkError("HTTP 410 $secret", clip.copy(retainedSection = null)).action)
    }

    @Test
    fun retainedSectionNeverOffersRetry() {
        for (raw in listOf("no such file: $secret", "File not found: /Users/private/film.webm", strings.clipSavedFileUnavailable,
            strings.clipContainerMismatch, strings.clipTimingBound + " V 63000 ms", strings.clipOriginalUnavailable)) {
            val info = checkError(raw, clip)
            assertEquals(DownloadErrorAction.NONE, info.action)
            assertNull(info.actionLabel)
            assertNotEquals(strings.errorGoneSummary, info.summary)
            assertNotEquals(strings.errorUnknownSummary, info.summary)
        }
        assertEquals(DownloadErrorAction.NONE, checkError("no such file: $secret", clip.copy(retainedSection = null)).action)
    }

    @Test
    fun retainedSectionPrecedesNetworkRetry() {
        assertEquals(DownloadErrorAction.NONE, checkError("connection reset", clip).action)
    }

    @Test
    fun capacityReportsSizesWithoutTheVolumePath() {
        for (purpose in listOf("Destination copy", "HLS join", "WebM", "Download cache")) {
            val info = checkError("$purpose ($secret) needs 12582912 more bytes, 4194304 available")
            assertTrue(info.summary.contains("12 MB") && info.summary.contains("4 MB"))
            assertTrue(info.summary.contains(if (purpose.startsWith("Destination")) strings.destinationFull else strings.cacheFull))
            assertTrue(strings.spaceAdvice in info.helpSteps || strings.spaceAdvice in info.summary)
        }
        assertNotEquals(strings.errorUnknownSummary, checkError("ENOSPC: No space left on device $secret").summary)
    }

    @Test
    fun changedSourceAndVerificationDoNotOfferBlindRetry() {
        val hls = checkError("HLS: " + strings.hlsSourceUnverified, clip.copy(retainedSection = null))
        assertEquals(DownloadErrorAction.NONE, hls.action)
        assertTrue(strings.hlsSourceUnverified in hls.summary)
        val changed = checkError("Saved download identity changed $secret")
        assertEquals(DownloadErrorAction.NONE, changed.action)
        val failed = checkError("SHA-256 mismatch: $secret", task.copy(checksumVerified = false))
        assertTrue(failed.summary.contains(strings.checksumMismatch))
        assertEquals(DownloadErrorAction.NONE, failed.action)
        assertEquals(DownloadErrorAction.NONE, checkError("Destination copy verification failed: $secret").action)
    }

    @Test
    fun localAndTorrentFailuresAreNotBrowserErrors() {
        val torrent = task.copy(engineType = EngineType.BITTORRENT, url = "magnet:?xt=urn:btih:PRIVATE")
        for (message in listOf(TORRENT_ESCAPES_FOLDER_ERROR, "Torrent file not found: $secret", "Invalid Bencode prefix at byte 4")) {
            val info = checkError(message, torrent)
            assertEquals(DownloadErrorAction.NONE, info.action)
            assertNotEquals(strings.errorUnknownSummary, info.summary)
            assertNotEquals(strings.errorGoneSummary, info.summary)
        }
        assertNotEquals(DownloadErrorAction.OPEN_IN_BROWSER, checkError("Access denied: $secret").action)
        assertEquals(DownloadErrorAction.NONE, checkError("HTTP 401: cookie session=xyz", torrent).action)
    }

    @Test
    fun localizedFallbackDoesNotDependOnEnglishErrors() {
        LocalizationManager.changeLanguage("ar")
        try {
            assertEquals(ArabicProvider.errorUnknownSummary, checkError("Exception $secret").summary)
            assertTrue(checkError("Destination ($secret) needs 12 more bytes, 4 available").summary.contains(ArabicProvider.destinationFull))
            assertTrue(checkError(strings.clipContainerMismatch, clip).summary.contains(ArabicProvider.clipContainerMismatch))
        } finally {
            english()
        }
    }

    @Test
    fun rowMenuDoesNotOfferWrongResumeOrReplace() {
        val integrity = task.copy(checksumVerified = false, errorMessage = "Checksum mismatch")
        val expired = task.copy(errorMessage = "HTTP 410")
        val remaining = clip.copy(status = DownloadStatus.PAUSED)
        for (failed in listOf(clip, remaining, expired, integrity)) {
            assertFalse(RowMenuEntry.RESUME in RowMenu.entries(failed))
        }
        assertFalse(RowMenuEntry.REFRESH_LINK in RowMenu.entries(integrity))
        assertTrue(RowMenuEntry.REFRESH_LINK in RowMenu.entries(expired))
        assertTrue(RowMenuEntry.RESUME in RowMenu.entries(task.copy(status = DownloadStatus.PAUSED)))
    }

    @Test
    fun retryWarnsWhenRestartIsRequired() {
        val info = checkError("HTTP 503", task.copy(serverSupportsResume = false, downloadedBytes = 4096))
        assertTrue(strings.errorStartOver in info.summary)
        assertEquals(DownloadErrorAction.NONE, checkError("HTTP 410", task.copy(hidden = true)).action)
    }

    @Test
    fun readyAndActiveTasksStayUnchanged() {
        assertNull(DownloadErrorClassifier.classify(task.copy(status = DownloadStatus.PAUSED)))
        assertNull(DownloadErrorClassifier.classify(task.copy(status = DownloadStatus.DOWNLOADING)))
        assertEquals(DownloadErrorAction.OPEN_CREDENTIALS, checkError("HTTP 401").action)
        assertEquals(DownloadErrorAction.OPEN_IN_BROWSER, checkError("HTTP 403").action)
    }
}
