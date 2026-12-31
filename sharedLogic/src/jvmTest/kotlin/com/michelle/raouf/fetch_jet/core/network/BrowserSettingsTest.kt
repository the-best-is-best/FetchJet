package com.michelle.raouf.fetch_jet.core.network

import com.michelle.raouf.fetch_jet.core.security.Secrets
import java.io.File
import java.net.URLDecoder
import kotlinx.serialization.json.Json
import kotlin.io.path.createTempDirectory
import kotlin.test.*

class BrowserSettingsTest {
    private val dir = createTempDirectory("fj-browser-settings").toFile()
    private val original = System.getProperty("user.home")
    private val file = File(dir, ".fetch_jet/browser-tabs-v1")
    private val page = "https://example.invalid/one"

    @BeforeTest fun setup() {
        System.setProperty("user.home", dir.absolutePath)
    }

    @AfterTest fun finish() {
        BrowserRequests.close()
        BrowserRequests.forgetPage()
        System.setProperty("user.home", original)
        dir.deleteRecursively()
    }

    @Test fun appAndAddDownloadEnterWithExistingSession() {
        BrowserRequests.open("")
        val tabs = BrowserTabs()
        assertEquals("https://www.google.com/", tabs.enter(BrowserRequests.url.value!!))
        assertEquals(BrowserSettings(), tabs.settings)
        tabs.commit(tabs.active, page)
        val value = BrowserSettings("DuckDuckGo", searchHome = true, zoom = 130, blockPopups = true,
            reviewAttachments = false, thirdPartyCookies = false, filterRequests = true)
        assertTrue(tabs.updateSettings(value))
        assertFalse(file.readText().contains("DuckDuckGo"))
        BrowserRequests.close()
        val next = BrowserTabs()
        assertEquals(value, next.settings)
        assertEquals(page, next.enter("about:blank"))
        BrowserRequests.open("https://other.invalid/input")
        assertEquals("https://other.invalid/input", next.enter(BrowserRequests.url.value!!))
        assertEquals("", next.address)
        next.createFromToolbar()
        assertEquals("https://duckduckgo.com/", next.resumeUrl)
        assertFalse(next.canBack)
    }

    @Test fun blankHomeSurvivesReloadAndLastClose() {
        assertTrue(BrowserTabs().updateSettings(BrowserSettings(searchHome = false)))
        val restored = BrowserTabs()
        restored.close(restored.active)
        assertEquals("", restored.resumeUrl)
        restored.createFromToolbar()
        assertEquals("", restored.resumeUrl)
    }

    @Test fun closingInactiveCardPreservesActivePageAndGeneration() {
        val tabs = BrowserTabs()
        val first = tabs.active
        tabs.commit(first, page)
        tabs.createFromToolbar()
        val current = tabs.active
        val generation = tabs.generation
        tabs.close(first)
        assertEquals(current, tabs.active)
        assertEquals(generation, tabs.generation)
        assertEquals(listOf(current), tabs.ids)
        assertEquals("https://www.google.com/", tabs.resumeUrl)
    }

    @Test fun closingNewTabReturnsToOpenerEvenWhenNotLast() {
        val tabs = BrowserTabs()
        val first = tabs.active
        tabs.createFromToolbar()
        tabs.select(first)
        tabs.createFromToolbar()
        tabs.close(tabs.active)
        assertEquals(first, tabs.active)
    }

    @Test fun toolbarAndLastCloseUseDefaultHomeWithoutLosingExistingTab() {
        val tabs = BrowserTabs()
        tabs.commit(tabs.active, page)
        val original = tabs.active
        tabs.createFromToolbar()
        assertEquals("https://www.google.com/", tabs.resumeUrl)
        assertFalse(tabs.canBack)
        tabs.close(tabs.active)
        assertEquals(original, tabs.active)
        assertEquals(page, tabs.resumeUrl)
        tabs.close(original)
        assertEquals("https://www.google.com/", tabs.resumeUrl)
        assertFalse(tabs.canBack)
    }

    @Test fun emptyBrowserEntryAndToolbarRespectExplicitBlankAndResumePolicy() {
        val tabs = BrowserTabs()
        assertEquals("https://www.google.com/", tabs.enter(""))
        assertEquals("https://www.google.com/", tabs.enter("about:blank"))
        assertTrue(tabs.updateSettings(BrowserSettings(engine = "DuckDuckGo", searchHome = false)))
        assertEquals("", tabs.enter(""))
        tabs.createFromToolbar()
        assertEquals("", tabs.resumeUrl)
        tabs.commit(tabs.active, page)
        assertEquals(page, tabs.enter(""))
        assertEquals("https://other.invalid/", tabs.enter("https://other.invalid/"))
    }

    @Test fun addressOrSearch() {
        for (engine in BrowserSettings().engines) {
            val settings = BrowserSettings(engine = engine)
            val text = "site:example.invalid بحث + % & #=?"
            val url = assertNotNull(settings.resolve(text))
            assertEquals(text, URLDecoder.decode(url.substringAfter("?q="), "UTF-8"))
            assertFalse(url.contains('&') || url.contains('#'))
            assertEquals("https://example.invalid", settings.resolve(" example.invalid "))
            assertEquals(page, settings.resolve(page))
            assertEquals("https://localhost:8443/path", settings.resolve("localhost:8443/path"))
            for (unsafe in listOf("", "user:secret@localhost", "javascript:alert(1)", "data:text/plain,hello", "file:///abc", "https://u:p@example.invalid", "https://a\\b", "a\nb"))
                assertNull(settings.resolve(unsafe))
        }
    }

    @Test fun oldSessionAndInvalidChoices() {
        val tabs = BrowserTabs()
        tabs.commit(tabs.active, page)
        assertFalse("settings" in Secrets.reveal(file.readText())!!)
        val restored = BrowserTabs()
        assertEquals(page, restored.address)
        assertEquals(BrowserSettings(), restored.settings)
        val before = file.readBytes()
        assertFalse(restored.updateSettings(BrowserSettings(engine = "https://bad.invalid")))
        assertFalse(restored.updateSettings(BrowserSettings(zoom = 999)))
        assertContentEquals(before, file.readBytes())
    }

    @Test fun disableRestorationAndReenable() {
        val tabs = BrowserTabs()
        tabs.commit(tabs.active, page)
        tabs.commit(tabs.active, page + "b")
        val value = BrowserSettings(restoreTabs = false)
        assertTrue(tabs.updateSettings(value))
        assertTrue(tabs.canBack)
        tabs.detach()
        assertFalse("example.invalid" in Secrets.reveal(file.readText())!!)
        val fresh = BrowserTabs()
        assertEquals(value, fresh.settings)
        assertEquals("", fresh.address)
        fresh.commit(fresh.active, page)
        assertEquals("", BrowserTabs().address)
        assertTrue(fresh.updateSettings(value.copy(restoreTabs = true)))
        assertEquals(page, BrowserTabs().address)
    }

    @Test fun clearInvalidatesCallbacksWithoutDeletingBookmarksOrSettings() {
        val tabs = BrowserTabs()
        tabs.commit(tabs.active, page)
        assertTrue(tabs.bookmarks().save(null, "Example", page))
        assertTrue(tabs.desktopChoice(page)!!.toggle(page))
        assertTrue(tabs.updateSettings(BrowserSettings(engine = "Bing", searchHome = false)))
        tabs.createFromToolbar()
        tabs.commit(tabs.active, page)
        tabs.commit(tabs.active, page + "b")
        val history = tabs.historyEntries().single()
        val live = tabs.address
        val stale = tabs.active
        val popup = tabs.beginPopup(live, true)!!
        BrowserRequests.saveScrollPosition(live, 45)
        assertTrue(tabs.clearTabs())
        tabs.commit(stale, live)
        assertNull(BrowserRequests.lastPage())
        assertNull(popup.consume(live, page, "GET", true))
        assertFalse(tabs.revisit(history))
        assertEquals("", tabs.address)
        val next = BrowserTabs()
        assertEquals(1, next.ids.size)
        assertEquals("", next.address)
        assertTrue(next.historyEntries().isEmpty())
        assertEquals("Bing", next.settings.engine)
        assertEquals(page, next.bookmarks().entries.single().url)
        assertTrue(next.prefersDesktop(page))
    }

    @Test fun failedWriteLeavesSessionAndControlsIntactThenRetry() {
        val tabs = BrowserTabs()
        tabs.commit(tabs.active, page)
        val before = file.readBytes()
        val temp = File(file.path + ".tmp")
        temp.mkdirs()
        File(temp, "busy").writeText("held")
        assertFalse(tabs.updateSettings(BrowserSettings(restoreTabs = false)))
        assertFalse(tabs.clearTabs())
        assertTrue(tabs.settings.restoreTabs)
        assertEquals(page, tabs.address)
        assertContentEquals(before, file.readBytes())
        temp.deleteRecursively()
        assertTrue(tabs.updateSettings(BrowserSettings(restoreTabs = false)))
        assertFalse(BrowserTabs().settings.restoreTabs)
    }

    @Test fun popupExceptionsRequireCurrentOriginAndActivation() {
        val tabs = BrowserTabs()
        tabs.commit(tabs.active, page)
        val pending = tabs.beginPopup(page, true)!!
        assertTrue(tabs.updateSettings(tabs.settings.copy(blockPopups = true)))
        assertNull(pending.consume(page, page, "GET", true))
        assertNull(tabs.beginPopup(page, true))
        val site = tabs.popupSite(page)!!
        assertFalse(tabs.togglePopupException(site, page + "b"))
        assertTrue(tabs.togglePopupException(site, page))
        val next = BrowserTabs()
        assertNull(next.beginPopup(page, false))
        assertNull(next.beginPopup(page, true)!!.consume(page, "http://example.invalid/", "GET", true))
        assertEquals(page, next.beginPopup(page, true)!!.consume(page, page, "GET", true))
        for (other in listOf("http://example.invalid/", "https://example.invalid:8443/", "https://sub.example.invalid/")) {
            next.commit(next.active, other)
            assertFalse(next.permitsPopup(other))
        }
        assertTrue(next.updateSettings(next.settings.copy(blockPopups = false)))
        assertFalse(next.popupException(site))
    }

    @Test fun blockOnlyListedSubresources() {
        for (domain in BrowserFilter.domains) {
            assertTrue(BrowserFilter.blocks("a.$domain.".uppercase(), false))
            assertTrue(BrowserFilter.blocks(domain, false))
            assertFalse(BrowserFilter.blocks(domain, true))
            assertFalse(BrowserFilter.blocks("x$domain", false))
            assertFalse(BrowserFilter.blocks("$domain.example.invalid", false))
        }
    }

    @Test fun sameHostDifferentPort() {
        val root = System.getenv("FJ_TAB_DIR")?.let { File(it) }
        val ports = root?.resolve("ports.json")?.takeIf { it.exists() }?.readText()
            ?.let { Json.decodeFromString<List<Int>>(it) } ?: listOf(8000, 8001)
        val a = "http://127.0.0.1:${ports.first()}"
        val b = "http://127.0.0.1:${ports.last()}"
        val start = "$a/source"
        BrowserRequests.open(start)
        val tabs = BrowserTabs()
        val link = tabs.enter(BrowserRequests.url.value!!)
        tabs.commit(tabs.active, link)
        assertTrue(tabs.updateSettings(tabs.settings.copy(blockPopups = true)))
        assertNull(tabs.beginPopup(link, true))
        assertTrue(tabs.togglePopupException(a, link))
        val restored = BrowserTabs()
        val opened = restored.beginPopup(link, true)!!.consume(link, "$a/go", "GET", true)
        assertEquals("$a/go", assertNotNull(opened))
        restored.commit(restored.active, "$b/source")
        assertNull(restored.beginPopup(restored.address, true))
        root?.resolve("settings-target.txt")?.writeText(opened)
    }

    @Test fun labels() {
        val locales = "en ar de es fa fr hi id it ja ko pt ru tr zh".split(" ")
        assertEquals(15, locales.map { BrowserSettingsLabels(it).title }.distinct().size)
        for (locale in locales) assertTrue(BrowserSettingsLabels(locale).failure.isNotBlank())
        assertEquals(15, locales.map { BrowserSettingsLabels(it).bypass }.distinct().size)
        for (locale in locales) assertTrue(BrowserSettingsLabels(locale).bypass.isNotBlank())
    }

    @Test fun temporarySiteBypassAllowsSubresourcesOnlyForCurrentSite() {
        val site = assertNotNull(BrowserFilter.siteOf("https://example.org/page"))
        val pending = BrowserFilterState().navigate("https://example.org/page")
        assertNull(pending.site)
        assertFalse(pending.bypass)
        assertTrue(BrowserFilter.blocks("doubleclick.net", false, pending, BrowserHostList.empty))
        val state = pending.commit("https://example.org/page").setBypass(true)
        assertEquals(site, state.site)
        assertTrue(state.bypass)
        for (domain in BrowserFilter.domains) {
            assertTrue(BrowserFilter.blocks(domain, false))
            assertFalse(BrowserFilter.blocks(domain, false, state, BrowserHostList.empty))
            assertFalse(BrowserFilter.blocks("sub.$domain", false, state, BrowserHostList.empty))
        }
        assertFalse(BrowserFilter.blocks("doubleclick.net", true, state, BrowserHostList.empty))
        val moved = state.navigate("https://example.net/other")
        assertNull(moved.site)
        assertFalse(moved.bypass)
        assertTrue(BrowserFilter.blocks("doubleclick.net", false, moved, BrowserHostList.empty))
        val unknown = state.navigate("about:blank")
        assertNull(unknown.site)
        assertFalse(unknown.bypass)
        assertTrue(BrowserFilter.blocks("doubleclick.net", false, unknown, BrowserHostList.empty))
        val other = BrowserFilterState().navigate("https://example.org/").commit("https://example.org/")
        assertEquals("example.org", other.site)
        assertFalse(other.bypass)
        assertTrue(BrowserFilter.blocks("doubleclick.net", false, other, BrowserHostList.empty))
        val same = state.navigate("https://example.org/next")
        assertNull(same.site)
        assertFalse(same.bypass)
        assertTrue(BrowserFilter.blocks("doubleclick.net", false, same, BrowserHostList.empty))
        assertFalse(same.setBypass(true).bypass)
        val recommitted = same.commit("https://example.org/next")
        assertEquals("example.org", recommitted.site)
        assertFalse(recommitted.bypass)
        val enabled = recommitted.setBypass(true)
        assertTrue(enabled.bypass)
        assertEquals(enabled, enabled.setBypass(true))
        assertFalse(enabled.setBypass(false).bypass)
        assertFalse(BrowserFilterState().setBypass(true).bypass)
    }

    @Test fun bypassClearedWhenMainFrameMovesToAnotherSite() {
        val a = BrowserFilterState().navigate("https://site-a.example/").commit("https://site-a.example/")
        val bypassed = a.setBypass(true)
        assertTrue(bypassed.bypass)
        assertFalse(BrowserFilter.blocks("doubleclick.net", false, bypassed, BrowserHostList.empty))
        val b = bypassed.navigate("https://site-b.example/")
        assertNull(b.site)
        assertFalse(b.bypass)
        assertTrue(BrowserFilter.blocks("doubleclick.net", false, b, BrowserHostList.empty))
        assertTrue(BrowserFilter.blocks("x.googlesyndication.com", false, b, BrowserHostList.empty))
        val unknown = bypassed.navigate("")
        assertNull(unknown.site)
        assertFalse(unknown.bypass)
        assertTrue(BrowserFilter.blocks("doubleclick.net", false, unknown, BrowserHostList.empty))
    }

    @Test fun provisionalNavigationNeverEnablesBypassForPendingSite() {
        val a = BrowserFilterState().navigate("https://site-a.example/").commit("https://site-a.example/").setBypass(true)
        assertTrue(a.bypass)
        val provisional = a.navigate("https://site-b.example/landing")
        assertEquals("https://site-b.example/landing", provisional.pending)
        assertNull(provisional.site)
        assertFalse(provisional.bypass)
        assertTrue(BrowserFilter.blocks("doubleclick.net", false, provisional, BrowserHostList.empty))
        assertFalse(provisional.setBypass(true).bypass)
        val confirmedB = provisional.commit("https://site-b.example/landing")
        assertEquals("site-b.example", confirmedB.site)
        assertFalse(confirmedB.bypass)
        assertTrue(BrowserFilter.blocks("doubleclick.net", false, confirmedB, BrowserHostList.empty))
        assertTrue(confirmedB.setBypass(true).bypass)
        assertFalse(BrowserFilter.blocks("doubleclick.net", false, confirmedB.setBypass(true), BrowserHostList.empty))
    }

    @Test fun staleOrAmbiguousCommitFailsClosed() {
        val a = BrowserFilterState().navigate("https://site-a.example/").commit("https://site-a.example/").setBypass(true)
        val pendingB = a.navigate("https://site-b.example/")
        val staleA = pendingB.commit("https://site-a.example/")
        assertNull(staleA.site)
        assertFalse(staleA.bypass)
        assertTrue(BrowserFilter.blocks("doubleclick.net", false, staleA, BrowserHostList.empty))
        val redirected = pendingB.commit("https://site-c.example/")
        assertNull(redirected.site)
        assertFalse(redirected.bypass)
        val aborted = pendingB.abort()
        assertNull(aborted.site)
        assertNull(aborted.pending)
        assertFalse(aborted.bypass)
        assertNull(aborted.commit("https://site-b.example/").site)
        val confirmedB = pendingB.commit("https://site-b.example/").setBypass(true)
        val staleCommitA = confirmedB.commit("https://site-a.example/")
        assertNull(staleCommitA.site)
        assertFalse(staleCommitA.bypass)
        val duplicate = confirmedB.commit("https://site-b.example/")
        assertEquals(confirmedB, duplicate)
        assertNull(BrowserFilterState().commit("https://site-b.example/").site)
        val unknownPending = confirmedB.navigate("data:text/html,hi")
        assertNull(unknownPending.pending)
        assertNull(unknownPending.site)
        assertFalse(unknownPending.bypass)
        val isolated = BrowserFilterState().navigate("https://site-b.example/").commit("https://site-b.example/")
        assertFalse(isolated.bypass)
        assertTrue(BrowserFilter.blocks("doubleclick.net", false, isolated, BrowserHostList.empty))
    }

    @Test fun hostListValidation() {
        assertNull(BrowserHostList.of(listOf("https://ads.example")))
        assertNull(BrowserHostList.of(listOf("user:pass@ads.example")))
        assertNull(BrowserHostList.of(listOf("ads.example/path")))
        assertNull(BrowserHostList.of(listOf("*.ads.example")))
        assertNull(BrowserHostList.of(listOf("ads example")))
        assertNull(BrowserHostList.of(listOf("localhost")))
        assertNull(BrowserHostList.of(listOf("127.0.0.1")))
        assertNull(BrowserHostList.of(listOf("-bad.example")))
        assertNull(BrowserHostList.of(listOf("")))
        assertNull(BrowserHostList.of(List(BrowserHostList.MAX + 1) { "a$it.example" }))
        val list = assertNotNull(BrowserHostList.of(listOf("Ads.Example.")))
        assertEquals(1, list.size)
        assertTrue(list.matches("ads.example"))
        assertTrue(list.matches("x.ads.example"))
        assertFalse(list.matches("badads.example"))
        assertFalse(list.matches("ads.example.net"))
        assertTrue(BrowserFilter.blocks("x.ads.example", false, BrowserFilterState(null), list))
        assertFalse(BrowserFilter.blocks("x.ads.example", true, BrowserFilterState(null), list))
        assertFalse(BrowserFilter.blocks("x.ads.example", false, BrowserFilterState("example.org", true), list))
    }

    @Test fun hostMatchingRejectsMalformedAndOverlongInput() {
        val empty = BrowserHostList.empty
        assertFalse(empty.matches("ads.example"))
        assertFalse(empty.matches(""))
        assertTrue(empty.matches("ads.example").not())
        val list = assertNotNull(BrowserHostList.of(listOf("ads.example")))
        assertTrue(list.matches("ads.example"))
        assertTrue(list.matches("ADS.EXAMPLE"))
        assertTrue(list.matches("ads.example."))
        assertTrue(list.matches("sub.ads.example"))
        assertTrue(list.matches("SUB.ADS.EXAMPLE."))
        assertFalse(list.matches("badads.example"))
        assertFalse(list.matches("ads.example.net"))
        assertFalse(list.matches(""))
        assertFalse(list.matches("."))
        assertFalse(list.matches(".."))
        assertFalse(list.matches("ads.example.."))
        assertFalse(list.matches(".ads.example"))
        assertFalse(list.matches("a..ads.example"))
        assertFalse(list.matches(" ads.example"))
        assertFalse(list.matches("ads.example "))
        assertFalse(list.matches("ads.example\n"))
        assertFalse(list.matches("ads.example\u0000"))
        assertFalse(list.matches("a".repeat(250) + ".ads.example"))
        assertFalse(list.matches("a".repeat(300)))
        assertFalse(list.matches("ads.example/" + "a".repeat(400)))
        assertFalse(BrowserFilter.blocks("a".repeat(300), false))
        assertFalse(BrowserFilter.blocks("doubleclick.net..", false))
        assertFalse(BrowserFilter.blocks(" doubleclick.net", false))
        assertTrue(BrowserFilter.blocks("doubleclick.net.", false))
        assertTrue(BrowserFilter.blocks("sub.doubleclick.net", false))
        assertFalse(BrowserFilter.blocks("doubleclick.net", true))
    }
}
