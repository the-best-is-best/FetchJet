package com.michelle.raouf.fetch_jet.domain.model

import com.michelle.raouf.fetch_jet.feature.http_downloader.LinkProbeCode
import com.michelle.raouf.fetch_jet.feature.http_downloader.LinkProbeResult
import com.michelle.raouf.fetch_jet.presentation.dashboard.TestLinkUi
import com.michelle.raouf.fetch_jet.presentation.dashboard.signInSiteOf
import com.michelle.raouf.fetch_jet.presentation.dashboard.testLinkText
import com.michelle.raouf.fetch_jet.core.i18n.start.start
import com.tbib.kmp_localization.LocalizationManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MediaSignInTest {
    @Test
    fun ytDlpLoginWordingIsRecognised() {
        val login = listOf(
            "ERROR: [Instagram] x: Requested content is not available, rate-limit reached or login required.",
            "ERROR: [Instagram] x: Instagram sent an empty media response. Check if this post is accessible in your browser without being logged-in.",
            "ERROR: [youtube] x: Sign in to confirm you're not a bot",
            "ERROR: Private video. Sign in if you've been granted access to this video",
            "ERROR: [Vimeo] x: This video is private. Use --cookies-from-browser",
            "ERROR: HTTP Error 401: Unauthorized",
        )
        login.forEach { assertTrue(DownloadErrorClassifier.mediaNeedsSignIn(it), it) }
    }

    @Test
    fun otherFailuresAreNotLoginProblems() {
        listOf(
            null,
            "",
            "ERROR: [generic] Unable to download webpage: <urlopen error timed out>",
            "ERROR: Unsupported URL: https://example.com/x",
            "ERROR: [Instagram] x: No video formats found!",
            "ERROR: Video unavailable. This video has been removed",
        ).forEach { assertFalse(DownloadErrorClassifier.mediaNeedsSignIn(it), it.orEmpty()) }
    }

    @Test
    fun bugReportTextAndInternalTagAreRemoved() {
        val raw = "ERROR: [Instagram] DgK6-YSt4GT: No video formats found!; please report this issue on " +
            "https://github.com/yt-dlp/yt-dlp/issues?q= , filling out the appropriate issue template. " +
            "Confirm you are on the latest version using  yt-dlp -U"
        assertEquals("No video formats found", DownloadErrorClassifier.plainMediaReason(raw))
        assertEquals("Video unavailable", DownloadErrorClassifier.plainMediaReason("ERROR: Video unavailable"))
        assertEquals("", DownloadErrorClassifier.plainMediaReason("ERROR: "))
        // A site tag with no id, and a message that has a colon of its own.
        assertEquals(
            "Unable to download webpage: <urlopen error timed out>",
            DownloadErrorClassifier.plainMediaReason("ERROR: [generic] Unable to download webpage: <urlopen error timed out>"),
        )
        assertEquals("This video is not available", DownloadErrorClassifier.plainMediaReason("ERROR: [fake] This video is not available"))
        assertEquals("HTTP Error 403: Forbidden", DownloadErrorClassifier.plainMediaReason("ERROR: HTTP Error 403: Forbidden"))
    }

    @Test
    fun aMediaTestAnswersFromTheVideoInspection() {
        LocalizationManager.start()
        val good = TestLinkUi(url = "u", testing = false, mediaText = "OK · A title", mediaGood = true)
        val bad = TestLinkUi(url = "u", testing = false, mediaText = "Sign-in is required", mediaGood = false, signInSite = "https://www.instagram.com")
        assertTrue(good.ok)
        assertFalse(bad.ok)
        assertEquals("OK · A title", testLinkText(good, EngineType.MEDIA_STREAM, "") { "" })
        assertEquals("Sign-in is required", testLinkText(bad, EngineType.MEDIA_STREAM, "") { "" })
        // The probe of a file keeps its own answer.
        val login = TestLinkUi(url = "u", testing = false, result = LinkProbeResult.Failed(LinkProbeCode.LOGIN_NEEDED, 401))
        assertFalse(login.ok)
        assertTrue(testLinkText(login, EngineType.HTTP_DIRECT, "") { "" }.isNotBlank())
        // Still testing: no text yet.
        assertEquals("", testLinkText(TestLinkUi(url = "u"), EngineType.MEDIA_STREAM, "") { "" })
    }

    @Test
    fun theSiteToSignInToHasNoDefaultPort() {
        assertEquals("https://www.youtube.com", signInSiteOf("https://www.youtube.com/watch?v=abc"))
        assertEquals("http://127.0.0.1:18200", signInSiteOf("http://127.0.0.1:18200/file/1KB.bin?auth=x:y"))
        assertEquals("https://example.com:8443", signInSiteOf(" https://example.com:8443/a "))
        assertEquals("", signInSiteOf("not a link"))
    }
}
