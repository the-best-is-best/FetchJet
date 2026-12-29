package com.michelle.raouf.fetch_jet.core.network

import com.michelle.raouf.fetch_jet.core.network.BrowserCapability.*
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.*
import kotlinx.serialization.json.*

class BrowserSiteAccessTest {
    private val home = createTempDirectory("fj-permissions").toFile()
    private val oldHome = System.getProperty("user.home")
    private val origin = "https://camera.example.invalid"
    private val url = "$origin/check"

    @BeforeTest fun setup() { System.setProperty("user.home", home.absolutePath) }
    @AfterTest fun after() {
        BrowserRequests.close()
        BrowserRequests.forgetPage()
        System.setProperty("user.home", oldHome)
        home.deleteRecursively()
    }

    private fun open(source: String = url): BrowserTabs {
        BrowserRequests.open(source)
        val tabs = BrowserTabs()
        val link = tabs.enter(BrowserRequests.url.value!!)
        tabs.commit(tabs.active, link)
        return tabs
    }

    @Test fun appAndAddDownloadRequireNewConsent() {
        val tabs = open()
        val page = assertNotNull(tabs.siteAccess(url))
        val storage = File(home, ".fetch_jet/browser-tabs-v1")
        val before = storage.readBytes()
        assertEquals("$origin:443", page.origin)
        assertFalse(page.used)
        for (resource in BrowserCapability.entries) {
            assertFalse(page.handle(origin, url, listOf(resource), true))
            assertFalse(page.allow(resource, url, false))
            assertFalse(page.allows(resource))
            assertTrue(page.allow(resource, url, true))
            assertFalse(page.handle(origin, url, listOf(resource), false))
            assertTrue(page.handle(origin, url, listOf(resource), true))
        }
        assertContentEquals(before, storage.readBytes())
        tabs.save()
        BrowserRequests.close()
        val restored = open()
        assertFalse(assertNotNull(restored.siteAccess(url)).enabled)
        assertTrue(tabs.clearTabs())
        assertFalse(page.handle(origin, url, listOf(CAMERA), true))
        assertNull(tabs.siteAccess(url))
    }

    @Test fun rejectAmbiguousPagesAndOrigins() {
        for (unsafe in listOf("http://camera.example.invalid", "file:///check", "about:blank",
            "https://u:p@camera.example.invalid", "https://camera.example.invalid:0", "https://a:65536",
            "https://%63amera.example.invalid", "https://camera.example.invalid.", "https://a\\b",
            "https://001.0.0.1", "https://bad..invalid", "https://x/\u202e", "https://x/\u2066")) {
            val tabs = BrowserTabs()
            tabs.commit(tabs.active, unsafe)
            assertNull(tabs.siteAccess(unsafe), unsafe)
        }
        val tabs = open()
        assertNull(tabs.siteAccess("$url#changed"))
        val page = assertNotNull(tabs.siteAccess(url))
        assertFalse(page.allow(CAMERA, "$url/other", true))
        assertTrue(page.allow(CAMERA, url, true))
        for (requester in listOf("null", "http://camera.example.invalid:443", "https://sub.camera.example.invalid",
            "$origin.evil.invalid", "$origin:444", "$origin:0", "$origin/foo", "$origin?x", "$origin#x",
            "$origin//", "$origin@evil.invalid", "https://u@camera.example.invalid")) {
            assertFalse(page.handle(requester, url, listOf(CAMERA), true), requester)
        }
        assertFalse(page.used)
        assertTrue(page.handle("https://CAMERA.example.invalid:443/", url, listOf(CAMERA), true))
    }

    @Test fun portScopeAndCombinedRequests() {
        val site = "$origin:8443"
        val live = "$site/check"
        val page = assertNotNull(open(live).siteAccess(live))
        assertTrue(page.allow(CAMERA, live, true))
        assertFalse(page.handle(origin, live, listOf(CAMERA), true))
        assertFalse(page.handle(site, live, listOf(CAMERA, MICROPHONE), true))
        assertFalse(page.handle(site, live, emptyList(), true))
        assertFalse(page.handle(site, live, listOf(CAMERA, CAMERA), true))
        assertTrue(page.allow(MICROPHONE, live, true))
        assertTrue(page.allow(LOCATION, live, true))
        assertFalse(page.handle(site, live, listOf(LOCATION, CAMERA), true))
        assertFalse(page.used)
        assertTrue(page.handle(site, live, listOf(MICROPHONE, CAMERA), true))
        assertTrue(page.used)
    }

    @Test fun navigationTabSwitchAndRendererLossInvalidateLateResults() {
        val tabs = open()
        val original = tabs.active
        val first = assertNotNull(tabs.siteAccess(url))
        assertTrue(first.allow(CAMERA, url, true))
        tabs.commit(original, "$origin/next")
        tabs.commit(original, url)
        assertFalse(first.handle(origin, url, listOf(CAMERA), true))
        val second = assertNotNull(tabs.siteAccess(url))
        tabs.create()
        tabs.commit(tabs.active, url)
        tabs.select(original)
        assertFalse(second.allow(LOCATION, url, true))
        val third = assertNotNull(tabs.siteAccess(url))
        assertTrue(third.allow(LOCATION, url, true))
        tabs.detach()
        assertFalse(third.handle(origin, url, listOf(LOCATION), true))
        assertFalse(assertNotNull(tabs.siteAccess(url)).enabled)
    }

    @Test fun resetIsFinalEvenForSamePageAndFreshRetry() {
        val tabs = open()
        val old = assertNotNull(tabs.siteAccess(url))
        assertTrue(old.allow(MICROPHONE, url, true))
        assertTrue(old.handle(origin, url, listOf(MICROPHONE), true))
        old.revoke()
        old.revoke()
        assertFalse(old.enabled)
        assertFalse(old.allow(MICROPHONE, url, true))
        assertFalse(old.handle(origin, url, listOf(MICROPHONE), true))
        val retry = assertNotNull(tabs.siteAccess(url))
        assertFalse(retry.handle(origin, url, listOf(MICROPHONE), true))
        assertTrue(retry.allow(MICROPHONE, url, true))
        assertTrue(retry.handle(origin, url, listOf(MICROPHONE), true))
    }

    @Test fun browserTrace() {
        val folder = System.getenv("FJ_SITE_DIR")
        val trace = folder?.let { Json.parseToJsonElement(File(it, "permissions.json").readText()).jsonArray }
        if (trace != null) assertEquals(8, trace.size)
        val source = trace?.first()?.jsonObject?.getValue("source")?.jsonPrimitive?.content ?: url
        val tabs = open(source)
        val normal = assertNotNull(tabs.siteAccess(source))
        val isolated = assertNotNull(BrowserTabs().siteAccess(source))
        val expected = listOf("000", "100", "111", "000", "000", "000", "111", "000")
        for (i in expected.indices) {
            val item = trace?.get(i)?.jsonObject
            val request = item?.getValue("origin")?.jsonPrimitive?.content ?: when (i) {
                3 -> "$origin:8443"
                4 -> "https://sub.camera.example.invalid"
                else -> origin
            }
            when (i) {
                1 -> assertTrue(normal.allow(CAMERA, source, true))
                2 -> for (resource in listOf(MICROPHONE, LOCATION)) assertTrue(normal.allow(resource, source, true))
                7 -> normal.revoke()
            }
            val page = if (i == 5) isolated else normal
            listOf("video" to CAMERA, "audio" to MICROPHONE, "geo" to LOCATION).forEachIndexed { j, (key, resource) ->
                val granted = expected[i][j] == '1'
                if (item != null) assertEquals(granted, item.getValue(key).jsonPrimitive.boolean)
                assertEquals(granted, page.handle(request, source, listOf(resource), true))
            }
        }
    }

    @Test fun translatedActionsAndRtlLocales() {
        val labels = "ar de en es fa fr hi id it ja ko pt ru tr zh".split(" ").map { BrowserSettingsLabels(it).permissions }
        for (item in labels) {
            val words = listOf(item.title, item.secure, item.request, item.allow, item.allowed, item.revoke,
                item.unavailable, item.denied, item.summary, item.ended) + BrowserCapability.entries.map(item::label)
            assertEquals(13, words.filter { it.isNotBlank() }.distinct().size)
        }
        assertEquals(15, labels.map { it.summary }.distinct().size)
        assertEquals(labels.first().title, BrowserSiteLabels("ar-EG").title)
        assertEquals(labels[4].allow, BrowserSiteLabels("fa-IR").allow)
    }
}
