package com.michelle.raouf.fetch_jet.domain.model

import com.michelle.raouf.fetch_jet.feature.http_downloader.needsLinkRefresh
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DownloadErrorClassifierTest {
    @Test
    fun onlyExpiredTasksPromptForLinkRefresh() {
        val task = DownloadTask(
            id = "download",
            url = "https://example.com/file.zip",
            fileName = "file.zip",
            destinationPath = "",
            engineType = EngineType.HTTP_DIRECT,
            status = DownloadStatus.ERROR,
            httpLinkUnavailable = true,
        )

        val authTask = task.copy(errorMessage = "HTTP 401 Unauthorized: session expired")
        assertEquals(DownloadErrorAction.OPEN_CREDENTIALS, DownloadErrorClassifier.classify(authTask)?.action)
        assertFalse(authTask.needsLinkRefresh())
        assertFalse(task.copy(errorMessage = "HTTP 403 Forbidden").needsLinkRefresh())
        assertTrue(task.copy(errorMessage = "HTTP Error 410: Gone").needsLinkRefresh())
    }

    @Test
    fun byteCountDoesNotLookLikeHttpStatus() {
        val info = DownloadErrorClassifier.classify("Expected 403 bytes")
        assertEquals(DownloadErrorCategory.UNKNOWN, info.category)
    }

    @Test
    fun generic403_doesNotPromptForCredentials_andSuggestsBrowser() {
        val info = DownloadErrorClassifier.classify(
            errorMessage = "HTTP 403",
            url = "https://example.com/file.zip",
        )
        assertEquals(DownloadErrorCategory.ACCESS_DENIED, info.category)
        assertEquals(DownloadErrorAction.OPEN_IN_BROWSER, info.action)
        assertNotEquals(DownloadErrorAction.OPEN_CREDENTIALS, info.action)
        assertEquals("HTTP 403", info.technicalDetails)
    }

    @Test
    fun http401_offersCredentials_whenSupported() {
        val info = DownloadErrorClassifier.classify(
            errorMessage = "HTTP 401 Unauthorized",
            url = "https://example.com/private.zip",
            supportsCredentials = true,
        )
        assertEquals(DownloadErrorCategory.SIGN_IN_REQUIRED, info.category)
        assertEquals(DownloadErrorAction.OPEN_CREDENTIALS, info.action)
    }

    @Test
    fun expiredLink_offersRefresh_whenAvailable() {
        val info = DownloadErrorClassifier.classify(
            errorMessage = "ExpiredLinkException: HTTP 410",
            url = "https://cdn.example.com/video.mp4",
            canRefreshLink = true,
        )
        assertEquals(DownloadErrorCategory.EXPIRED_LINK, info.category)
        assertEquals(DownloadErrorAction.REFRESH_LINK, info.action)
    }

    @Test
    fun http404_marksNotAvailable() {
        val info = DownloadErrorClassifier.classify(
            errorMessage = "HTTP 404 Not Found",
            url = "https://example.com/missing.zip",
        )
        assertEquals(DownloadErrorCategory.NOT_AVAILABLE, info.category)
    }

    @Test
    fun temporaryFailure_offersRetry() {
        val info = DownloadErrorClassifier.classify(
            errorMessage = "HTTP 503 Service Unavailable",
            url = "https://example.com/file.zip",
        )
        assertEquals(DownloadErrorCategory.TEMPORARY_FAILURE, info.category)
        assertEquals(DownloadErrorAction.RETRY, info.action)
    }

    @Test
    fun fallbackUnknown_offersRetry() {
        val info = DownloadErrorClassifier.classify(
            errorMessage = "Unexpected checksum mismatch",
            url = "https://example.com/file.zip",
        )
        assertEquals(DownloadErrorCategory.UNKNOWN, info.category)
        assertEquals(DownloadErrorAction.RETRY, info.action)
    }
}
