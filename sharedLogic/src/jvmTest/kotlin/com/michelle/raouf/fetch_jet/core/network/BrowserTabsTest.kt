package com.michelle.raouf.fetch_jet.core.network

import com.michelle.raouf.fetch_jet.core.security.Secrets
import kotlinx.serialization.json.*
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.*

class BrowserTabsTest {
    private val home = createTempDirectory("fj-tabs").toFile()
    private val oldHome = System.getProperty("user.home")
    private val session get() = File(home, ".fetch_jet/browser-tabs-v1")
    private val url = "https://example.invalid/one"

    @BeforeTest fun setup() { System.setProperty("user.home",home.absolutePath) }
    @AfterTest fun after() {
        System.setProperty("user.home",oldHome)
        home.deleteRecursively()
    }

    @Test fun sameUrlSeparatePositionsAndStaleEvents() {
        val tabs = BrowserTabs()
        val first = tabs.active
        tabs.commit(first,url)
        tabs.record(first,url,78)
        val lease = tabs.generation
        tabs.create()
        assertNotEquals(lease,tabs.generation)
        val second = tabs.active
        tabs.commit(second,url)
        tabs.record(second,url,321)
        tabs.record(first,url,700)
        tabs.commit(first,url + "/wrong")
        assertEquals(321,tabs.scroll)
        tabs.select(first)
        assertEquals(78,tabs.scroll)
        tabs.close(first)
        assertEquals(321,tabs.scroll)
        tabs.close(second)
        assertEquals("https://www.google.com/", BrowserTabs().address)
        assertEquals(0, BrowserTabs().scroll)
        assertNull(BrowserRequests.url.value)
    }

    @Test fun tenTabsSkipUnchangedCheckpointsAndKeepNavigation() {
        BrowserRequests.open("")
        try {
            val tabs = BrowserTabs()
            assertEquals("https://www.google.com/", tabs.enter(BrowserRequests.url.value!!))
            repeat(10) { index ->
                if (index > 0) tabs.create()
                tabs.commit(tabs.active, "$url/$index")
                tabs.record(tabs.active, tabs.address, 10 + index)
                tabs.commit(tabs.active, "$url/$index/next")
                tabs.record(tabs.active, tabs.address, 100 + index)
                tabs.save()
            }
            val stamp = 1_600_000_000_000L
            val lease = tabs.generation
            var writes = 0
            repeat(11) { index ->
                assertTrue(session.setLastModified(stamp))
                if (index == 10) tabs.detach() else {
                    tabs.record(tabs.active, tabs.address, 109)
                    tabs.save()
                }
                if (session.lastModified() != stamp) writes++
            }
            assertNotEquals(lease, tabs.generation)
            assertEquals(0, writes, "unchanged checkpoints that rewrote the session")
            BrowserRequests.close()
            val restored = BrowserTabs()
            assertEquals(tabs.ids, restored.ids)
            restored.ids.forEachIndexed { index, id ->
                restored.select(id)
                assertEquals("$url/$index/next", restored.resumeUrl)
                assertEquals(100 + index, restored.scroll)
                restored.move(-1)
                assertEquals("$url/$index", restored.resumeUrl)
                assertEquals(10 + index, restored.scroll)
                assertTrue(restored.canForward)
            }
            assertNull(BrowserRequests.url.value)
        } finally {
            BrowserRequests.close()
        }
    }

    @Test fun failedScrollCheckpointRetriesWithoutAnotherScroll() {
        val tabs = BrowserTabs()
        tabs.commit(tabs.active, url)
        val obstacle = File(session.path + ".tmp")
        assertTrue(obstacle.mkdir())
        tabs.record(tabs.active, url, 804)
        tabs.save()
        assertEquals(0, BrowserTabs().scroll)
        if (obstacle.exists()) assertTrue(obstacle.delete())
        tabs.save()
        assertEquals(804, BrowserTabs().scroll)
    }

    @Test fun explicitEntryAndBackForwardBranch() {
        val tabs = BrowserTabs()
        assertEquals(url,tabs.enter(url))
        assertTrue(tabs.address.isEmpty())
        tabs.commit(tabs.active,url)
        tabs.record(tabs.active,url,101)
        tabs.commit(tabs.active,url+"b")
        tabs.move(-1)
        assertEquals(101,tabs.scroll)
        assertTrue(tabs.canForward)
        tabs.move(1)
        assertEquals(url+"b",tabs.address)
        tabs.move(-1)
        tabs.commit(tabs.active,url+"c")
        assertFalse(tabs.canForward)
        tabs.record(tabs.active,url+"c",985)
        tabs.detach()
        assertEquals(985,BrowserTabs().scroll)
        assertFalse(url in session.readText())
        assertTrue(Secrets.isProtected(session.readText()))
        repeat(14) { tabs.create() }
        assertEquals(12,tabs.ids.size)
        session.writeText("malformed")
        assertEquals("",BrowserTabs().address)
    }

    @Test fun noImplicitReplayOrCredentials() {
        for (link in listOf("file:///tmp/a","javascript:x","https://user:secret@example.invalid/",
            url+"?token=never",url+"#secret",url+"/download",url+".webm",url+"/login")) {
            val tabs = BrowserTabs()
            tabs.commit(tabs.active,link)
            tabs.save()
            assertEquals("",tabs.resumeUrl)
            assertEquals("",BrowserTabs().address)
            assertFalse(Secrets.reveal(session.readText())!!.contains("secret"))
            assertNull(BrowserRequests.url.value)
        }
    }

    @Test fun previousPagesOnlyAndExplicitChoice() {
        val tabs = BrowserTabs()
        for (path in listOf("", "?token=hidden", "/download", ".mp4", "#secret", "/two", "/three")) {
            tabs.commit(tabs.active, url + path)
        }
        val entries = tabs.historyEntries()
        assertEquals(listOf(url + "/two", url), entries.map { it.url })
        assertEquals(url + "/three", tabs.address)
        tabs.record(tabs.active, tabs.address, 12)
        assertTrue(tabs.revisit(entries.last()))
        assertEquals(url, tabs.address)
        assertTrue(tabs.historyEntries().isEmpty())
        assertTrue(tabs.canForward)
        assertFalse(tabs.revisit(entries.first()))
        assertNull(BrowserRequests.url.value)
        tabs.commit(tabs.active, url + "/new")
        assertFalse(tabs.canForward)
    }

    @Test fun staleSelectionNeverMovesAnotherTabOrSession() {
        val tabs = BrowserTabs()
        tabs.commit(tabs.active, url)
        tabs.commit(tabs.active, url + "/two")
        val old = tabs.historyEntries().single()
        tabs.commit(tabs.active, url + "/three")
        assertFalse(tabs.revisit(old))
        val entry = tabs.historyEntries().first()
        assertFalse(BrowserTabs().revisit(entry))
        val first = tabs.active
        tabs.create()
        assertFalse(tabs.revisit(entry))
        tabs.select(first)
        assertFalse(tabs.revisit(entry))
        assertEquals(url + "/three", tabs.address)
    }

    @Test fun boundedRepeatedVisitsAndLocalization() {
        val tabs = BrowserTabs()
        repeat(25) { i ->
            tabs.commit(tabs.active, url + (i % 2))
            tabs.record(tabs.active, tabs.address, i)
        }
        val entries = tabs.historyEntries()
        assertEquals(19, entries.size)
        assertTrue(tabs.revisit(entries[2]))
        assertEquals(21, BrowserTabs().scroll)
        tabs.move(1)
        assertEquals(22, tabs.scroll)
        val locales = "en ar de es fa fr hi id it ja ko pt ru tr zh".split(" ")
        assertEquals(15, locales.map { tabs.historyTitle(it) }.distinct().size)
        assertEquals("سجل علامة التبويب", tabs.historyTitle("ar-EG"))
    }

    @Test fun chromiumRoundTrip() {
        val root = System.getenv("FJ_TAB_DIR")?.let { File(it) } ?: return
        val events = Json.parseToJsonElement(root.resolve("events.json").readText()).jsonArray
        val tabs = BrowserTabs()
        for ((index,item) in events.withIndex()) {
            if (index == 2) tabs.create()
            val link = item.jsonObject.getValue("url").jsonPrimitive.content
            tabs.commit(tabs.active,link)
            tabs.record(tabs.active,link,item.jsonObject.getValue("y").jsonPrimitive.int)
        }
        tabs.select(tabs.ids.first())
        tabs.detach()
        root.resolve("state").mkdirs()
        session.copyTo(root.resolve("state/browser-tabs-v1"),overwrite=true)
        val restored = BrowserTabs()
        val result = buildJsonArray {
            for (id in restored.ids) {
                restored.select(id)
                addJsonObject { put("url",restored.resumeUrl); put("y",restored.scroll) }
            }
        }
        assertEquals(events.drop(1),result.toList())
        root.resolve("plan.json").writeText(result.toString())
        restored.select(restored.ids.first())
        val choice = restored.historyEntries().single()
        assertTrue(restored.revisit(choice))
        val selected = buildJsonObject {
            put("url", restored.resumeUrl)
            put("y", restored.scroll)
        }
        assertEquals(events.first(), selected)
        root.resolve("history.json").writeText(buildJsonArray { add(selected) }.toString())
        println("Selected previous page " + selected)
        println("Restored encrypted pages " + result)
    }
    @Test fun bookmarkLifecycle() {
        val t = BrowserTabs()
        t.commit(t.active, url)
        val before = session.readBytes()
        val add = t.bookmarks()
        assertTrue(add.save(null, "الأولى", add.currentUrl))
        assertFalse(add.save(null, "Two", url + "/another"))
        val edit = BrowserTabs().bookmarks()
        assertEquals("الأولى", edit.entries.single().name)
        assertFalse(edit.save(null, "Duplicate", "HTTPS://EXAMPLE.INVALID:443/one"))
        assertTrue(edit.save(edit.entries.single(), "New", url + "/new"))
        val open = t.bookmarks()
        assertNull(open.open(edit.entries.single()))
        assertEquals(url + "/new", open.open(open.entries.single()))
        assertNull(open.open(open.entries.single()))
        val delete = t.bookmarks()
        assertTrue(delete.remove(delete.entries.single()))
        assertTrue(BrowserTabs().bookmarks().entries.isEmpty())
        assertContentEquals(before, session.readBytes())
        assertNull(BrowserRequests.url.value)
    }

    @Test fun bookmarkSecurityAndFailedRead() {
        val t = BrowserTabs()
        val panel = t.bookmarks()
        for (value in listOf("", "https://user:pass@example.invalid", "file:///one", "javascript:x",
            "data:text/html,test", "blob:https://example.invalid/id", url + "?token=secret", url + "#key",
            url + "/login", url + "/download", url + "/../x", url + "%20", url + ".mp4", url + "\u202e")) {
            assertFalse(panel.save(null, "name", value), value)
        }
        assertFalse(panel.save(null, "a\u202eb", url))
        assertFalse(panel.save(null, "x".repeat(121), url))
        assertTrue(panel.save(null, "private name", url))
        val file = File(home, ".fetch_jet/browser-bookmarks-v1")
        assertTrue(Secrets.isProtected(file.readText()))
        assertFalse(file.readText().contains("private name"))
        val old = t.bookmarks()
        file.writeText("corrupt")
        assertNull(old.open(old.entries.single()))
        assertFalse(t.bookmarks().save(null, "replace", url))
        assertEquals("corrupt", file.readText())
    }

    @Test fun bookmarkStaleTabAndConcurrentEdits() {
        val t = BrowserTabs()
        val initial = t.bookmarks()
        assertTrue(initial.save(null, "One", url))
        val old = t.bookmarks()
        val item = old.entries.single()
        val concurrent = BrowserTabs().bookmarks()
        assertTrue(concurrent.save(null, "Two", url + "/two"))
        assertFalse(old.remove(item))
        assertNull(old.open(item))
        val fresh = t.bookmarks()
        val first = t.active
        t.create()
        t.select(first)
        assertFalse(fresh.save(null, "stale", url + "/other"))
        assertNull(fresh.open(fresh.entries.first()))
        val another = t.bookmarks()
        t.commit(first, url)
        assertFalse(another.remove(another.entries.first()))
        val list = t.bookmarks()
        assertFalse(list.save(list.entries.first(), "duplicate", url))
        assertEquals(2, list.entries.size)
    }

    @Test fun bookmarkLanguages() {
        val labels = "en ar de es fa fr hi id it ja ko pt ru tr zh".split(" ").map { BookmarkLabels(it) }
        assertEquals(15, labels.map { it.title }.distinct().size)
        assertTrue(labels.all { it.add.isNotBlank() && it.edit.isNotBlank() && it.error.isNotBlank() })
    }

    @Test fun supersededFindAndClosedTab() {
        val tabs = BrowserTabs()
        val find = PageFind(tabs)
        find.change("older")
        val first = find.poll(0)!!
        find.change("middle")
        find.change("أحدث")
        assertNull(find.poll(0))
        assertFalse(find.finish(first, 0, 9))
        val last = find.poll(0)!!
        assertEquals("أحدث", last.text)
        assertFalse(find.finish(first, 0, 9))
        assertTrue(find.finish(last, 0, 3))
        assertEquals("1/3", find.counter)
        val step = find.poll(-1)!!
        assertNull(find.poll(1))
        tabs.create()
        assertFalse(find.finish(step, 2, 3))
        assertEquals("", find.counter)
        assertFalse(find.canMove)
        assertEquals("", PageFind(tabs).counter)
    }

    @Test fun clearFindNeverPersists() {
        val tabs = BrowserTabs()
        tabs.commit(tabs.active, url)
        val saved = session.readBytes()
        val find = PageFind(tabs)
        find.change("sensitive")
        val active = find.poll(0)!!
        find.change("")
        assertFalse(find.finish(active, 0, 4))
        assertEquals("", find.counter)
        for (text in listOf("   ", "x".repeat(257))) {
            find.change(text)
            assertNull(find.poll(0))
        }
        assertContentEquals(saved, session.readBytes())
        assertNull(BrowserRequests.url.value)
        val all = "ar de en es fa fr hi id it ja ko pt ru tr zh".split(" ").map { PageFindLabels(it) }
        assertEquals(15, all.map { it.title }.distinct().size)
        assertTrue(all.all { it.next != it.previous && it.clear.isNotBlank() })
    }

    @Test fun chromiumFindTrace() {
        val root = System.getenv("FJ_TAB_DIR")?.let { File(it) } ?: return
        val file = root.resolve("find.json")
        if (!file.exists()) return
        val rows = Json.parseToJsonElement(file.readText()).jsonArray
        val find = PageFind(BrowserTabs())
        assertEquals(4, rows.size)
        for (row in rows) {
            val data = row.jsonObject
            val q = data.getValue("q").jsonPrimitive.content
            val n = data.getValue("n").jsonPrimitive.int
            val indices = data.getValue("indices").jsonArray
            find.change(q)
            val start = find.poll(0)!!
            assertEquals(q, start.text)
            assertTrue(find.finish(start, 0, n))
            assertEquals(n > 1, find.canMove)
            if (n == 0) assertEquals("0/0", find.counter)
            for ((i, ordinal) in indices.withIndex()) {
                val pos = ordinal.jsonPrimitive.int
                if (i != 0 && n > 1) {
                    val dir = if (i == 1) 1 else -1
                    val move = find.poll(dir)!!
                    assertEquals(dir, move.direction)
                    assertTrue(find.finish(move, pos, n))
                }
                assertEquals("${pos + 1}/$n", find.counter)
            }
            find.change("")
            assertEquals("", find.counter)
        }
        println("Chromium Find trace consumed")
    }

    @Test fun fullscreenBackAndHideAreIdempotent() {
        val video = FullscreenVideo(BrowserTabs())
        val a = Any()
        val b = Any()
        var exits = 0
        assertTrue(video.enter(a, true) {
            exits++
            assertFalse(video.exitCurrent())
        })
        assertFalse(video.enter(a, true) { fail("duplicate") })
        assertFalse(video.enter(b, true) { exits++ })
        assertFalse(video.exit(b))
        assertTrue(video.exitCurrent())
        assertFalse(video.exit(a))
        assertEquals(2, exits)
        assertTrue(video.enter(b, true) { exits++ })
        assertFalse(video.exit(a))
        video.release()
        video.release()
        assertFalse(video.enter(a, true) { exits++ })
        assertEquals(4, exits)
    }

    @Test fun fullscreenStaleTabAndLifecycle() {
        val tabs = BrowserTabs()
        tabs.commit(tabs.active, url)
        val old = FullscreenVideo(tabs)
        var exits = 0
        assertFalse(old.enter(Any(), false) { exits++ })
        val first = Any()
        assertTrue(old.enter(first, true) { exits++ })
        tabs.create()
        val fresh = FullscreenVideo(tabs)
        assertTrue(fresh.enter(Any(), true) { exits++ })
        old.release()
        assertFalse(old.exit(first))
        assertFalse(fresh.exit(first))
        assertFalse(FullscreenVideo(tabs).run {
            tabs.select(tabs.ids.first())
            enter(Any(), true) { exits++ }
        })
        assertTrue(fresh.exitCurrent())
        assertEquals(4, exits)
        assertNull(BrowserRequests.url.value)
    }

    @Test fun explicitPageLinkOnly() {
        val t = BrowserTabs()
        assertNull(t.pageLink(""))
        t.commit(t.active, url)
        val state = session.readBytes()
        assertNull(t.pageLink(url + "/draft"))
        val link = assertNotNull(t.pageLink(url))
        assertEquals(url, link.url)
        assertEquals(url, link.consume(url))
        assertNull(link.consume(url))
        val changed = t.pageLink(url)!!
        assertNull(changed.consume(url + "/redirect"))
        assertNull(changed.consume(url))
        assertContentEquals(state, session.readBytes())
        assertNull(BrowserRequests.url.value)
    }

    @Test fun rejectAmbiguousOrSensitivePageLinks() {
        val t = BrowserTabs()
        for (value in listOf("file:///etc", "data:text/plain,foo", "blob:https://example.invalid/id",
            "intent://example.invalid/", "javascript:alert(1)", "https://a:b@example.invalid/",
            url+"?token=x", url+"#key", url+"/token/private", url+"/login", url+"/download", url+".mp4",
            url+"/../other", url+"%2Ftwo", url+"\u202e", url+";session", url+"/x=y", url+"\nX")) {
            t.commit(t.active, value)
            assertNull(t.pageLink(value))
        }
    }

    @Test fun pageLinkDoesNotFollowTabOrHistory() {
        val t = BrowserTabs()
        t.commit(t.active, url)
        val a = t.pageLink(url)!!
        val id = t.active
        t.create()
        t.commit(t.active, url)
        t.select(id)
        assertNull(a.consume(url))
        val b = t.pageLink(url)!!
        t.commit(id, url + "/two")
        t.commit(id, url)
        assertNull(b.consume(url))
        val c = t.pageLink(url)!!
        t.detach()
        assertNull(c.consume(url))
    }

    @Test fun pageLinkLabels() {
        val labels = "en ar de es fa fr hi id it ja ko pt ru tr zh".split(" ").map { PageLinkLabels(it) }
        assertEquals(15, labels.map { it.share }.distinct().size)
        assertTrue(labels.all { it.external.isNotBlank() && it.unavailable.isNotBlank() })
    }

    @Test fun localPageLinkHandoff() {
        val root = System.getenv("FJ_TAB_DIR")?.let { File(it) } ?: return
        val input = root.resolve("page.json")
        if (!input.exists()) return
        val page = Json.parseToJsonElement(input.readText()).jsonObject.getValue("current").jsonPrimitive.content
        val t = BrowserTabs()
        t.commit(t.active, page)
        val result = buildJsonObject {
            for (action in listOf("share", "external")) {
                val reviewed = t.pageLink(page)!!
                put(action, assertNotNull(reviewed.consume(page)))
                assertNull(reviewed.consume(page))
            }
        }
        root.resolve("out.json").writeText(result.toString())
        println("Consumed local redirected page link twice with separate selections")
    }

    @Test fun desktopExactOriginAndReset() {
        val t = BrowserTabs()
        t.commit(t.active, url)
        t.record(t.active, url, 123)
        val first = t.desktopChoice(url)!!
        assertFalse(first.enabled)
        assertTrue(first.toggle(url))
        assertFalse(first.toggle(url))
        assertTrue(t.prefersDesktop("HTTPS://EXAMPLE.INVALID:443/path?q=x#item"))
        for (other in listOf("http://example.invalid/", "https://sub.example.invalid/",
            "https://example.invalid:8443/", "https://example.invalid.other/")) {
            assertFalse(t.prefersDesktop(other))
        }
        assertEquals(123, t.scroll)
        assertFalse(t.canBack)
        val restarted = BrowserTabs()
        val reset = restarted.desktopChoice(url)!!
        assertTrue(reset.enabled)
        assertTrue(reset.toggle(url))
        assertFalse(BrowserTabs().prefersDesktop(url))
        assertNull(BrowserRequests.url.value)
    }

    @Test fun desktopTabLeaseAndRedirect() {
        val t = BrowserTabs()
        t.commit(t.active, url)
        val wrong = t.desktopChoice(url)!!
        assertFalse(wrong.toggle(url + "changed"))
        assertFalse(wrong.toggle(url))
        val stale = t.desktopChoice(url)!!
        val id = t.active
        t.create()
        t.commit(t.active, url)
        assertFalse(stale.toggle(url))
        val second = t.active
        val duplicate = t.desktopChoice(url)!!
        assertTrue(t.desktopChoice(url)!!.toggle(url))
        assertFalse(duplicate.toggle(url))
        t.select(id)
        assertTrue(t.prefersDesktop(url))
        val redirect = t.desktopChoice(url)!!
        val other = "https://other.invalid/"
        t.commit(id, other)
        assertFalse(redirect.toggle(other))
        assertFalse(t.prefersDesktop(other))
        assertTrue(t.desktopChoice(other)!!.toggle(other))
        t.close(second)
        t.move(-1)
        assertTrue(t.desktopChoice(url)!!.toggle(url))
        assertTrue(t.prefersDesktop(other))
        assertFalse(t.prefersDesktop(url))
    }

    @Test fun desktopRejectUnsafeOriginsAndKeepOnlyOrigin() {
        for (bad in listOf("", "about:blank", "file:///x", "data:text/plain,x", "https://a:b@example.invalid/",
            "https://%65xample.invalid/", "https://example.invalid:0", "https://example.invalid:65536",
            "https://.invalid/", "https://example..invalid", "https://example.invalid\\@other.invalid",
            "https://127.1/", "http://0177.0.0.1/", "http://0x7f000001/", "https://a\n.invalid")) {
            assertNull(desktopOrigin(bad), bad)
        }
        val t = BrowserTabs()
        val link = "$url?session=private"
        t.commit(t.active, link)
        assertTrue(t.desktopChoice(link)!!.toggle(link))
        val saved = Secrets.reveal(session.readText())!!
        assertFalse(saved.contains("private"))
        assertFalse(saved.contains("/one"))
        assertTrue(saved.contains("example.invalid:443"))
        assertTrue(BrowserTabs().prefersDesktop(url))
        assertEquals("", BrowserTabs().address)
    }

    @Test fun desktopAgentAndLanguage() {
        val phone = "Mozilla/5.0 (Linux; Android 14; Demo; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/156.0.0.0 Mobile Safari/537.36"
        val desktop = DesktopSite.userAgent(phone, true)
        assertEquals("Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/156.0.0.0 Safari/537.36", desktop)
        assertEquals(desktop, DesktopSite.userAgent(desktop, true))
        assertEquals(phone, DesktopSite.userAgent(phone, false))
        assertEquals("custom", DesktopSite.userAgent("custom", true))
        assertEquals(15, "en ar de es fa fr hi id it ja ko pt ru tr zh".split(" ").map { DesktopSite.label(it) }.distinct().size)
    }

    @Test fun desktopChromiumPlan() {
        val root = System.getenv("FJ_TAB_DIR")?.let { File(it) } ?: return
        val input = root.resolve("ports.json")
        if (!input.exists()) return
        val ports = Json.parseToJsonElement(input.readText()).jsonArray.map { it.jsonPrimitive.int }
        val a = "http://127.0.0.1:${ports.first()}/one"
        val b = "http://127.0.0.1:${ports.last()}/two"
        val ua = "Mozilla/5.0 (Linux; Android 14; Demo; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/156.0.0.0 Mobile Safari/537.36"
        val t = BrowserTabs()
        val plan = buildJsonArray {
            fun step(link: String) {
                val mode = t.prefersDesktop(link)
                add(buildJsonObject {
                    put("url", link)
                    put("desktop", mode)
                    put("ua", DesktopSite.userAgent(ua, mode))
                })
            }
            t.commit(t.active, a)
            step(a)
            assertTrue(t.desktopChoice(a)!!.toggle(a))
            step(a)
            step("$a/sub")
            t.create()
            t.commit(t.active, b)
            step(b)
            t.select(t.ids.first())
            step(a)
            assertTrue(t.desktopChoice(a)!!.toggle(a))
            step(a)
        }
        root.resolve("desktop.json").writeText(plan.toString())
        println("Desktop origin plan exported")
    }

    @Test fun popupRequiresActivationAndExactCommittedSource() {
        val tabs = BrowserTabs()
        assertNull(tabs.beginPopup("", true))
        tabs.commit(tabs.active, url)
        assertNull(tabs.beginPopup(url, false))
        assertNull(tabs.beginPopup(url + "/draft", true))
        val changed = tabs.beginPopup(url, true)!!
        assertNull(changed.consume(url + "#other", url, "GET", true))
        assertNull(changed.consume(url, url, "GET", true))
        val next = tabs.beginPopup(url, true)!!
        val target = "https://signin.example.invalid/continue?flow=test#fragment"
        val before = session.readBytes()
        assertEquals(target, next.consume(url, target, "GET", true))
        assertNull(next.consume(url, target, "GET", true))
        assertNull(BrowserRequests.url.value)
        assertContentEquals(before, session.readBytes())
    }

    @Test fun popupRejectsBodyReplayUnsafeTargetsAndSubframes() {
        val tabs = BrowserTabs()
        tabs.commit(tabs.active, url)
        for (target in listOf("about:blank", "javascript:alert(1)", "file:///local", "fetchjet://browse",
            "intent://run", "data:text/plain,hello", "blob:$url/id", "https://user:pass@example.invalid/",
            "https://bad..invalid/", "http://example.invalid/", "$url\u202e", "$url\nnext")) {
            assertNull(tabs.beginPopup(url, true)!!.consume(url, target, "GET", true), target)
        }
        for (method in listOf("POST", "PUT", "HEAD", "")) {
            assertNull(tabs.beginPopup(url, true)!!.consume(url, url, method, true))
        }
        assertNull(tabs.beginPopup(url, true)!!.consume(url, url, "GET", false))
    }

    @Test fun popupRejectsOldCallbacksEvenAfterSameAddressReturns() {
        val tabs = BrowserTabs()
        val id = tabs.active
        tabs.commit(id, url)
        fun request() = tabs.beginPopup(url, true)!!
        fun late(p: BrowserPopup) = assertNull(p.consume(url, url, "GET", true))
        val old = request()
        val replacement = request()
        late(old)
        replacement.cancel()
        late(replacement)
        val navigation = request()
        tabs.commit(id, url + "/next")
        tabs.commit(id, url)
        late(navigation)
        val swapped = request()
        tabs.create()
        tabs.commit(tabs.active, url)
        tabs.select(id)
        late(swapped)
        val closed = request()
        tabs.detach()
        late(closed)
    }

    @Test fun chromiumPopupDecision() {
        val root = System.getenv("FJ_TAB_DIR")?.let { File(it) } ?: return
        val trace = root.resolve("popup-trace.json")
        if (!trace.exists()) return
        val rows = Json.parseToJsonElement(trace.readText()).jsonArray
        val tabs = BrowserTabs()
        val page = rows.first().jsonObject.getValue("source").jsonPrimitive.content
        tabs.commit(tabs.active, page)
        val accepted = rows.mapNotNull { row ->
            val event = row.jsonObject
            val active = event.getValue("active").jsonPrimitive.boolean
            val request = tabs.beginPopup(event.getValue("source").jsonPrimitive.content, active)
            val target = event.getValue("target").jsonPrimitive.content
            val chosen = request?.consume(page, target, "GET", true)
            assertEquals(event.getValue("opened").jsonPrimitive.boolean, chosen != null)
            assertNull(request?.consume(page, target, "GET", true))
            chosen
        }
        assertEquals(3, rows.size)
        assertEquals(page.removeSuffix("/source") + "/go", accepted.single())
        root.resolve("popup-target.json").writeText(buildJsonObject { put("target", accepted.single()) }.toString())
        println("Popup trace consumed with one accepted destination")
    }

    @Test fun popupEntryRedirectAndBackPreserveBrowserState() {
        assertNull(BrowserRequests.url.value)
        BrowserRequests.open(url)
        try {
            val tabs = BrowserTabs()
            val start = tabs.enter(BrowserRequests.url.value!!)
            tabs.commit(tabs.active, start)
            tabs.record(tabs.active, start, 340)
            assertTrue(tabs.desktopChoice(start)!!.toggle(start))
            val request = tabs.beginPopup(start, true)!!
            val target = request.consume(start, "https://login.example.invalid/go", "GET", true)!!
            assertFalse(tabs.prefersDesktop(target))
            assertEquals(start, tabs.address)
            val final = "https://login.example.invalid/done"
            tabs.commit(tabs.active, final)
            assertEquals(final, tabs.address)
            assertEquals(start, BrowserRequests.url.value)
            assertEquals(1, tabs.ids.size)
            tabs.move(-1)
            assertEquals(start, tabs.address)
            assertEquals(340, tabs.scroll)
            assertTrue(tabs.prefersDesktop(start))
            assertNull(request.consume(start, target, "GET", true))
        } finally {
            BrowserRequests.close()
        }
    }
}
