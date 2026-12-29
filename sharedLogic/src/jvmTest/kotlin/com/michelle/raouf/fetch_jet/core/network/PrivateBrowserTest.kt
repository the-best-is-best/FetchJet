package com.michelle.raouf.fetch_jet.core.network

import com.michelle.raouf.fetch_jet.core.i18n.start.start
import com.michelle.raouf.fetch_jet.feature.http_downloader.HttpChunkDownloader
import com.michelle.raouf.fetch_jet.feature.queue_manager.QueueManagerRepository
import com.michelle.raouf.fetch_jet.presentation.dashboard.DashboardUiEvent
import com.michelle.raouf.fetch_jet.presentation.dashboard.DashboardViewModel
import com.tbib.kmp_localization.LocalizationManager
import java.io.File
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.path.createTempDirectory
import kotlin.test.*

class PrivateBrowserTest {
    private val original = System.getProperty("user.home")
    private val home = createTempDirectory("fj-private").toFile()
    private val handler = ExternalDownloadBridge.onExternalRequest
    private val batch = ExternalDownloadBridge.onExternalBatch
    private val sent = mutableListOf<ExternalDownloadRequest>()
    private val base = "https://files.example.invalid"
    private val page = "$base/secret?q=private"
    private val file = "$base/public/report.pdf"
    private val session = PrivateBrowserSession(BrowserSettings())

    @BeforeTest fun setup() {
        System.setProperty("user.home", home.absolutePath)
        ExternalDownloadBridge.onExternalRequest = { sent.add(it) }
    }

    @AfterTest fun finish() {
        session.close()
        ExternalDownloadBridge.onExternalRequest = handler
        ExternalDownloadBridge.onExternalBatch = batch
        BrowserRequests.close()
        BrowserRequests.forgetPage()
        System.setProperty("user.home", original)
        home.deleteRecursively()
    }

    private fun offer(): PrivateAttachment {
        session.navigate(page, file, true)
        return assertNotNull(session.attachment(page, file))
    }

    @Test fun privateNavigationNeverTouchesNormalState() {
        val normal = BrowserTabs()
        val public = "https://normal.invalid/home"
        normal.commit(normal.active, public)
        normal.record(normal.active, public, 256)
        assertTrue(normal.updateSettings(BrowserSettings(engine = "Bing", blockPopups = true)))
        assertTrue(normal.togglePopupException(normal.popupSite(public)!!, public))
        assertTrue(normal.desktopChoice(public)!!.toggle(public))
        assertTrue(normal.bookmarks().save(null, "Normal", public))
        BrowserRequests.open(public)
        BrowserRequests.saveScrollPosition(public, 256)
        fun snapshot() = File(home, ".fetch_jet").walk().filter { it.isFile }
            .associate { it.name to it.readBytes().toList() }
        val before = snapshot()
        assertTrue("browser-tabs-v1" in before && "browser-bookmarks-v1" in before)
        val browser = PrivateBrowserSession(normal.settings)
        assertEquals("https://www.bing.com/search?q=secret", browser.resolve("secret"))
        assertEquals(page, browser.resolve(page))
        browser.navigate(page, file, true)
        val pending = assertNotNull(browser.attachment(page, file))
        browser.close()
        browser.close()
        assertFalse(browser.confirm(pending, page))
        assertFalse(browser.permits(page))
        assertNull(browser.resolve("secret"))
        assertEquals(before, snapshot())
        assertEquals(public, BrowserRequests.url.value)
        assertEquals(public, BrowserRequests.lastPage())
        assertEquals(256, BrowserRequests.takeSavedScrollPosition(public))
        val restored = BrowserTabs()
        assertEquals(listOf(1), restored.ids)
        assertEquals(public, restored.resumeUrl)
        assertTrue(restored.historyEntries().isEmpty())
        assertTrue(restored.prefersDesktop(public) && restored.permitsPopup(public))
        assertEquals(public, restored.bookmarks().entries.single().url)
        assertTrue(sent.isEmpty())
    }

    @Test fun httpsAndOriginRules() {
        assertTrue(session.permits(page))
        for (value in listOf("http://files.example.invalid", "file:///tmp/test", "javascript:void(0)",
            "fetchjet://browse", "https://user:secret@example.invalid", "$base/\u202eetc", "$base:80000",
            "https://example.invalid\\evil", "https://%61.invalid", "https://localhost:0")) {
            assertFalse(session.permits(value), value)
            assertNull(session.resolve(value), value)
        }
        for (url in listOf("$file?token=secret", "$file#fragment", "$base?x=/report.pdf", "$base#/report.pdf",
            "$base/a/../b.pdf", "$base/%2F.pdf", "$base/a;auth.pdf", "$base/stream.m3u8", "$base/page",
            "$base:8443/report.pdf", "https://other.invalid/report.pdf", "$base.evil.invalid/report.pdf",
            "https://user@files.example.invalid/report.pdf", "http://files.example.invalid/report.pdf")) {
            session.navigate(page, url, true)
            assertNull(session.attachment(page, url), url)
        }
        assertTrue(sent.isEmpty())
    }

    @Test fun attachmentRequiresMatchingTapAndSetting() {
        val disabled = PrivateBrowserSession(BrowserSettings(reviewAttachments = false))
        disabled.navigate(page, file, true)
        assertNull(disabled.attachment(page, file))
        session.navigate(page, file, false)
        assertNull(session.attachment(page, file))
        session.navigate(page, file, true)
        assertNull(session.attachment(page, "$base/redirect.pdf"))
        assertNull(session.attachment(page, file))
        session.navigate(page, file, true)
        assertNull(session.attachment("$base/other", file))
        assertTrue(sent.isEmpty())
    }

    @Test fun staleReviewsAndCancelNeverSubmit() {
        val first = offer()
        session.cancel()
        assertFalse(session.confirm(first, page))
        val second = offer()
        session.navigate(page, "$base/next", false)
        assertFalse(session.confirm(second, page))
        val third = offer()
        assertFalse(session.confirm(third, "$page#changed"))
        assertFalse(session.confirm(third, page))
        val fourth = offer()
        assertFalse(PrivateBrowserSession(BrowserSettings()).confirm(fourth, page))
        session.close()
        assertFalse(session.confirm(fourth, page))
        assertTrue(sent.isEmpty())
    }

    @Test fun retryOnlyAfterFreshReviewWithNoDeferredDispatch() {
        val selected = offer()
        ExternalDownloadBridge.onExternalRequest = null
        assertFalse(session.confirm(selected, page))
        ExternalDownloadBridge.onExternalRequest = { sent.add(it) }
        assertFalse(session.confirm(selected, page))
        val retry = offer()
        assertTrue(sent.isEmpty())
        assertTrue(session.confirm(retry, page))
        assertFalse(session.confirm(retry, page))
        assertFalse(session.permits(page))
        assertEquals(ExternalDownloadRequest(file, review = true, browserPage = ""), sent.single())
        assertTrue(sent.single().toRequestHeaders().isEmpty())
    }

    @Test fun credentialsAndRecaptureAreRecheckedAtConfirmation() {
        val site = "example.invalid"
        val first = offer()
        try {
            NetworkSettings.saveCookie(site, "fixture")
            assertFalse(session.confirm(first, page))
            session.navigate(page, file, true)
            assertNull(session.attachment(page, file))
        } finally { NetworkSettings.removeCookie(site) }
        val second = offer()
        try {
            NetworkSettings.saveLogin(SiteLogin(site, "fixture", "fixture"))
            assertFalse(session.confirm(second, page))
        } finally { NetworkSettings.removeLogin(site) }
        val third = offer()
        val armed = BrowserRecapture.arm("private-test", page, file, true) { _, _ -> error("Replaced") }
        try {
            assertFalse(session.confirm(third, page))
            assertSame(armed, BrowserRecapture.active())
        } finally { BrowserRecapture.claim(armed) }
        assertTrue(sent.isEmpty())
    }

    @Test fun dashboardReviewIgnoresPriorSiteHeadersAndCannotRestorePrivatePage() {
        LocalizationManager.start()
        val repo = QueueManagerRepository()
        val vm = DashboardViewModel(repo)
        try {
            val sensitive = "$file?ticket=FJ_PRIVATE_EXPORT_93"
            session.navigate(page, sensitive, true)
            assertNull(session.attachment(page, sensitive))
            assertNull(vm.pendingExternalUrl)
            assertFalse(vm.uiState.value.isAddDialogVisible)
            assertTrue(vm.uiState.value.inputUrl.isEmpty())
            assertTrue(repo.allTasksFlow.value.isEmpty())
            assertNull(BrowserRequests.lastPage())
            SiteCookieJar.remember(file, mapOf("Cookie" to "fixture", "Referer" to "$base/normal"))
            assertTrue(SiteCookieJar.headersFor(file).isNotEmpty())
            val item = offer()
            assertTrue(session.confirm(item, page))
            assertTrue(vm.uiState.value.isAddDialogVisible)
            assertEquals(file, vm.uiState.value.inputUrl)
            assertTrue(vm.headersForLink(file).isEmpty())
            assertEquals("", vm.browserReviewPage)
            assertTrue(vm.pendingExternalHeaders.isEmpty())
            assertTrue(repo.allTasksFlow.value.isEmpty())
            vm.onEvent(DashboardUiEvent.OnToggleAddDialog(false))
            assertNull(vm.browserReviewPage)
            assertNull(BrowserRequests.url.value)
            assertNull(BrowserRequests.lastPage())
            assertTrue(SiteCookieJar.headersFor(file).isNotEmpty())
        } finally {
            SiteCookieJar.clear()
            runCatching { vm.deviceSync.stop() }
            vm.scope.cancel()
            repo.scope.cancel()
            (repo.httpEngine as? HttpChunkDownloader)?.scope?.cancel()
        }
    }

    @Test fun tappedDownloadTrace() {
        val folder = System.getenv("FJ_PRIVATE_DIR")
        for (engine in listOf("chromium", "webkit")) {
            val trace = folder?.let { Json.parseToJsonElement(File(it, "$engine.json").readText()).jsonObject }
            val source = trace?.getValue("source")?.jsonPrimitive?.content ?: page
            val target = trace?.getValue("target")?.jsonPrimitive?.content ?: file
            val method = trace?.getValue("method")?.jsonPrimitive?.content ?: "GET"
            val browser = PrivateBrowserSession(BrowserSettings())
            browser.navigate(source, target, method == "GET")
            val attachment = assertNotNull(browser.attachment(source, target))
            assertTrue(browser.confirm(attachment, source))
            assertEquals(ExternalDownloadRequest(file, review = true, browserPage = ""), sent.last())
        }
        assertEquals(2, sent.size)
    }

    @Test fun translations() {
        val labels = "ar de en es fa fr hi id it ja ko pt ru tr zh".split(" ").map { PrivateBrowserLabels(it) }
        for (field in listOf(PrivateBrowserLabels::title, PrivateBrowserLabels::summary,
            PrivateBrowserLabels::unavailable, PrivateBrowserLabels::warning, PrivateBrowserLabels::blocked)) {
            assertEquals(15, labels.map(field).filter { it.isNotBlank() }.distinct().size)
        }
        assertEquals(PrivateBrowserLabels("ar").title, PrivateBrowserLabels("ar-EG").title)
    }
}
