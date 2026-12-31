package com.michelle.raouf.fetch_jet.core.network

import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.core.filesystem.PathResolver
import com.michelle.raouf.fetch_jet.core.security.Secrets
import io.ktor.http.Url
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okio.Path.Companion.toPath

@Serializable
private data class Page(val url: String = "", val y: Int = 0)

@Serializable
private data class Tab(val id: Int, val pages: List<Page> = listOf(Page()), val cursor: Int = 0) {
    val page get() = pages[cursor]
}

@Serializable
private data class Session(
    val active: Int = 1,
    val tabs: List<Tab> = listOf(Tab(1)),
    val desktopOrigins: Set<String> = emptySet(),
    val settings: BrowserSettings = BrowserSettings(),
    val popupOrigins: Set<String> = emptySet()
) {
    @kotlinx.serialization.Transient
    var persisted = false
}

private fun validPage(value: String): Boolean =
    value.isNotBlank() && validatedBridgeAudioUrl(value) == value &&
        value.none { it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }

private val unsafePath = Regex("""(?:^|/)(?:auth|login|logout|signin|signout|reset|oauth|callback|token|download|attachment|export)(?:/|$)|\.(?!html?$|php$)[a-z0-9]{1,12}$""", RegexOption.IGNORE_CASE)

internal fun restorable(value: String): Boolean {
    if (value.isEmpty()) return true
    if (value.length > 2048 || !validPage(value) || value.any { it in "?#%;=" }) return false
    return !unsafePath.containsMatchIn(Url(value).encodedPath)
}

class BrowserHistoryEntry internal constructor(
    val url: String,
    internal val index: Int,
    internal val lease: Int,
    internal val snapshot: Any
)

class BrowserTabs {
    private var historySnapshot = Any()

    private var popupToken: Any? = null

    val settings get() = session.settings

    fun updateSettings(value: BrowserSettings): Boolean {
        if (!value.valid()) return false
        val next = session.copy(settings = value, popupOrigins = if (value.blockPopups) session.popupOrigins else emptySet())
        if (!persist(next)) return false
        session = next
        popupToken = null
        return true
    }

    private val openers = mutableMapOf<Int, Int>()
    private val home get() = if (locked) "" else settings.newTabUrl

    fun createFromToolbar() {
        if (!canCreate) return
        val opener = active
        createTab(home)
        openers[active] = opener
    }

    fun clearTabs(): Boolean {
        val blank = session.copy(active = next, tabs = listOf(Tab(next)))
        if (!persist(blank)) return false
        next++
        lease++
        historySnapshot = Any()
        popupToken = null
        openers.clear()
        session = blank
        BrowserRequests.forgetPage()
        return true
    }

    fun siteAccess(liveUrl: String): BrowserSiteAccess? {
        if (liveUrl != address || !liveUrl.startsWith("https://", true) || !validPage(liveUrl)) return null
        val origin = desktopOrigin(liveUrl) ?: return null
        val snapshot = historySnapshot
        val ticket = lease
        return BrowserSiteAccess(origin) { live ->
            ticket == lease && snapshot === historySnapshot && live == liveUrl && live == address
        }
    }

    fun popupSite(liveUrl: String): String? = if (liveUrl == address) desktopOrigin(liveUrl) else null

    fun popupException(site: String) = site in session.popupOrigins

    fun togglePopupException(site: String, liveUrl: String): Boolean {
        if (!settings.blockPopups || site != popupSite(liveUrl)) return false
        val sites = session.popupOrigins
        val updated = if (site in sites) sites - site else sites + site
        if (updated.size > 100) return false
        val value = session.copy(popupOrigins = updated)
        if (!persist(value)) return false
        session = value
        popupToken = null
        return true
    }

    fun permitsPopup(source: String): Boolean {
        val site = popupSite(source) ?: return false
        return !settings.blockPopups || popupException(site)
    }

    fun beginPopup(source: String, activated: Boolean): BrowserPopup? {
        if (!activated || !permitsPopup(source)) return null
        val snapshot = historySnapshot
        val ticket = lease
        val token = Any()
        popupToken = token
        return BrowserPopup(source) {
            ticket == lease && snapshot === historySnapshot && popupToken === token && source == address
        }
    }

    fun prefersDesktop(url: String): Boolean = desktopOrigin(url)?.let { it in session.desktopOrigins } == true

    fun desktopChoice(liveUrl: String): DesktopSiteChoice? {
        if (liveUrl != address) return null
        val origin = desktopOrigin(liveUrl) ?: return null
        val snapshot = historySnapshot
        val ticket = lease
        val sites = session.desktopOrigins
        val enabled = origin in sites
        if (!enabled && sites.size >= 100) return null
        return DesktopSiteChoice(enabled) { current ->
            if (snapshot !== historySnapshot || ticket != lease || current != liveUrl ||
                address != current || sites !== session.desktopOrigins) false
            else {
                session = session.copy(desktopOrigins = if (enabled) sites - origin else sites + origin)
                save()
                true
            }
        }
    }

    fun pageLink(liveUrl: String): BrowserPageLink? {
        if (liveUrl != address || !eligiblePageLink(liveUrl)) return null
        val snapshot = historySnapshot
        val ticket = lease
        return BrowserPageLink(liveUrl) { ticket == lease && historySnapshot === snapshot && address == liveUrl }
    }

    fun bookmarks(): BrowserBookmarks {
        val snapshot = historySnapshot
        val ticket = lease
        return BrowserBookmarks(address) { snapshot === historySnapshot && ticket == lease }
    }

    fun historyTitle(locale: String) = when (locale.take(2).lowercase()) {
        "ar" -> "سجل علامة التبويب"
        "de" -> "Tab-Verlauf"
        "es" -> "Historial de la pestaña"
        "fa" -> "تاریخچهٔ برگه"
        "fr" -> "Historique de l’onglet"
        "hi" -> "टैब का इतिहास"
        "id" -> "Riwayat tab"
        "it" -> "Cronologia della scheda"
        "ja" -> "タブの履歴"
        "ko" -> "탭 방문 기록"
        "pt" -> "Histórico da aba"
        "ru" -> "История вкладки"
        "tr" -> "Sekme geçmişi"
        "zh" -> "标签页历史记录"
        else -> "Tab history"
    }

    fun historyEntries(): List<BrowserHistoryEntry> {
        val current = tab
        return (current.cursor - 1 downTo 0).mapNotNull { index ->
            val url = current.pages[index].url
            if (url.isEmpty() || !restorable(url)) null
            else BrowserHistoryEntry(url, index, lease, historySnapshot)
        }
    }

    fun revisit(entry: BrowserHistoryEntry): Boolean {
        if (entry.snapshot !== historySnapshot || entry.lease != lease) return false
        val current = tab
        if (entry.index !in 0 until current.cursor || current.pages[entry.index].url != entry.url) return false
        lease++
        update(current.copy(cursor = entry.index))
        save()
        return true
    }

    private val file = (PathResolver().getSettingsDirectory() + "/browser-tabs-v1").toPath()
    private var locked = false
    private var session = read()
    private var lease = 0
    val generation get() = lease
    val resumeUrl get() = address.takeIf { restorable(it) }.orEmpty()

    fun detach() {
        lease++
        save()
    }

    private var next = session.tabs.maxOf { it.id } + 1
    private val tab get() = session.tabs.first { it.id == session.active }
    val active get() = session.active
    val ids get() = session.tabs.map { it.id }
    val address get() = tab.page.url
    val scroll get() = tab.page.y
    val canBack get() = tab.cursor > 0
    val canForward get() = tab.cursor < tab.pages.lastIndex
    val canCreate get() = session.tabs.size < 12

    fun label(id: Int): String = session.tabs.firstOrNull { it.id == id }?.page?.url
        ?.takeIf { it.isNotEmpty() }?.let { Url(it).host }.orEmpty()

    fun enter(request: String): String {
        if ((request.isEmpty() || request == "about:blank") && address.isEmpty() && !locked)
            return settings.newTabUrl
        if (request.isBlank() || request == "about:blank" || request == address || !validPage(request)) return resumeUrl
        if (address.isNotEmpty() && canCreate) create()
        return request
    }

    fun create() = createTab("")

    private fun createTab(url: String) {
        if (!canCreate) return
        lease++
        val fresh = Tab(next++, pages = listOf(Page(url)))
        session = session.copy(active = fresh.id, tabs = session.tabs + fresh)
        save()
    }

    fun select(id: Int) {
        if (session.tabs.none { it.id == id }) return
        lease++
        session = session.copy(active = id)
        save()
    }

    fun close(id: Int) {
        val index = session.tabs.indexOfFirst { it.id == id }
        if (index < 0) return
        if (id == active) lease++
        val rest = session.tabs.filterNot { it.id == id }.ifEmpty { listOf(Tab(next++, pages = listOf(Page(home)))) }
        val opener = openers.remove(id)
        val selected = when {
            id != active -> active
            opener != null && rest.any { it.id == opener } -> opener
            else -> rest[minOf(index, rest.lastIndex)].id
        }
        session = session.copy(active = selected, tabs = rest)
        save()
    }

    private fun update(value: Tab) {
        session = session.copy(tabs = session.tabs.map { if (it.id == active) value else it })
    }

    fun commit(id: Int, url: String) {
        if (id != active || !validPage(url) || address == url) return
        val pages = (tab.pages.take(tab.cursor + 1).filterNot { it.url.isEmpty() } + Page(url)).takeLast(20)
        historySnapshot = Any()
        update(Tab(active, pages, pages.lastIndex))
        save()
    }

    fun record(id: Int, url: String, y: Int) {
        if (id != active || url != address || url.isEmpty()) return
        val current = tab
        val position = y.coerceIn(0, 100_000_000)
        if (position == current.page.y) return
        val pages = current.pages.toMutableList()
        pages[current.cursor] = Page(url, position)
        update(current.copy(pages = pages))
    }

    fun move(delta: Int) {
        if (delta !in listOf(-1, 1) || tab.cursor + delta !in tab.pages.indices) return
        lease++
        update(tab.copy(cursor = tab.cursor + delta))
        save()
    }

    fun save() {
        if (!session.persisted) persist(session)
    }

    private fun persist(value: Session): Boolean {
        if (locked) return false
        val temp = "$file.tmp".toPath()
        return runCatching {
            val safe = if (!value.settings.restoreTabs) value.copy(active = 1, tabs = listOf(Tab(1)))
            else value.copy(tabs = value.tabs.map { item ->
                if (!restorable(item.page.url)) Tab(item.id) else {
                    val before = item.pages.take(item.cursor).filter { restorable(it.url) }
                    val after = item.pages.drop(item.cursor).filter { restorable(it.url) }
                    Tab(item.id, before + after, before.size)
                }
            })
            val sealed = Secrets.protect(Json.encodeToString(Session.serializer(), safe))
            require(Secrets.isProtected(sealed) && sealed.length <= 3_000_000)
            AppFileSystem.write(temp) { writeUtf8(sealed) }
            AppFileSystem.atomicMove(temp, file)
            value.persisted = true
            true
        }.getOrElse {
            runCatching { AppFileSystem.delete(temp) }
            false
        }
    }

    private fun read(): Session = runCatching {
        if ((AppFileSystem.metadataOrNull(file)?.size ?: 0) !in 1L..3_000_000L) return Session()
        val text = AppFileSystem.read(file) { readUtf8() }
        require(Secrets.isProtected(text))
        val clear = Secrets.reveal(text) ?: run {
            locked = true
            return Session()
        }
        val saved = Json.decodeFromString(Session.serializer(), clear)
        require(saved.settings.valid())
        require(saved.popupOrigins.size <= 100 && saved.popupOrigins.all { desktopOrigin(it) == it })
        require(saved.settings.blockPopups || saved.popupOrigins.isEmpty())
        require(saved.desktopOrigins.size <= 100 && saved.desktopOrigins.all { desktopOrigin(it) == it })
        val ids = saved.tabs.map { it.id }
        require(ids.size in 1..12 && ids.distinct() == ids && saved.active in ids)
        require(saved.tabs.all { item ->
            item.id in 1..1_000_000_000 && item.pages.size in 1..20 && item.cursor in item.pages.indices &&
                item.pages.all { it.y in 0..100_000_000 && restorable(it.url) }
        })
        if (saved.settings.restoreTabs) saved else saved.copy(active = 1, tabs = listOf(Tab(1)))
    }.getOrElse { Session() }
}
