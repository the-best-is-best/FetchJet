package com.michelle.raouf.fetch_jet.ui

import android.webkit.WebResourceResponse
import android.webkit.WebResourceError
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import com.michelle.raouf.fetch_jet.core.network.BrowserCapability
import com.michelle.raouf.fetch_jet.core.network.BrowserSiteAccess
import com.michelle.raouf.fetch_jet.core.network.BrowserSiteLabels
import com.michelle.raouf.fetch_jet.core.network.BrowserFilter
import com.michelle.raouf.fetch_jet.core.network.BrowserFilterState
import com.michelle.raouf.fetch_jet.core.network.BrowserHostList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.launch
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import com.michelle.raouf.fetch_jet.core.network.BookmarkLabels
import com.michelle.raouf.fetch_jet.core.network.BrowserBookmark
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.michelle.raouf.fetch_jet.core.network.BrowserMedia
import com.michelle.raouf.fetch_jet.core.network.BrowserMediaPicker
import android.annotation.SuppressLint
import android.graphics.Bitmap
import androidx.compose.ui.semantics.selected
import com.michelle.raouf.fetch_jet.core.network.DesktopSite
import com.michelle.raouf.fetch_jet.core.network.DesktopSiteChoice
import android.content.Intent
import android.net.Uri
import com.michelle.raouf.fetch_jet.core.more.MoreLinks
import com.michelle.raouf.fetch_jet.core.network.BrowserPageLink
import com.michelle.raouf.fetch_jet.core.network.PageLinkLabels
import android.webkit.RenderProcessGoneDetail
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import com.michelle.raouf.fetch_jet.core.network.PageFind
import com.michelle.raouf.fetch_jet.core.network.PageFindLabels
import androidx.compose.runtime.key
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.michelle.raouf.fetch_jet.core.network.BrowserTabs
import com.michelle.raouf.fetch_jet.core.network.FullscreenVideo
import android.os.Message
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.michelle.raouf.fetch_jet.core.i18n.data_provider.Strings
import com.michelle.raouf.fetch_jet.core.network.BrowserRequests
import com.tbib.kmp_localization.LocalizationManager

private fun browserTabLabels(locale: String) = when (locale.take(2).lowercase()) {
    "ar" -> "علامة تبويب جديدة" to "إغلاق علامة التبويب"
    "de" -> "Neuer Tab" to "Tab schließen"
    "es" -> "Nueva pestaña" to "Cerrar pestaña"
    "fa" -> "برگه جدید" to "بستن برگه"
    "fr" -> "Nouvel onglet" to "Fermer l’onglet"
    "hi" -> "नया टैब" to "टैब बंद करें"
    "id" -> "Tab baru" to "Tutup tab"
    "it" -> "Nuova scheda" to "Chiudi scheda"
    "ja" -> "新しいタブ" to "タブを閉じる"
    "ko" -> "새 탭" to "탭 닫기"
    "pt" -> "Nova aba" to "Fechar aba"
    "ru" -> "Новая вкладка" to "Закрыть вкладку"
    "tr" -> "Yeni sekme" to "Sekmeyi kapat"
    "zh" -> "新建标签页" to "关闭标签页"
    else -> "New tab" to "Close tab"
}

private enum class BrowserGlyph { BACK, FORWARD, RELOAD, DOWNLOAD }

private fun DrawScope.drawGlyph(kind: BrowserGlyph, color: Color, stroke: Float) {
    val w = size.width
    val h = size.height
    val style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
    when (kind) {
        BrowserGlyph.BACK, BrowserGlyph.FORWARD -> {
            val flip = kind == BrowserGlyph.FORWARD
            fun x(f: Float) = if (flip) w * (1f - f) else w * f
            val p = Path().apply {
                moveTo(x(0.62f), h * 0.2f)
                lineTo(x(0.34f), h * 0.5f)
                lineTo(x(0.62f), h * 0.8f)
            }
            drawPath(p, color, style = style)
        }
        BrowserGlyph.RELOAD -> {
            val inset = w * 0.2f
            val rect = Size(w - inset * 2, h - inset * 2)
            val start = -40.0
            val sweep = 280.0
            drawArc(color, startAngle = start.toFloat(), sweepAngle = sweep.toFloat(), useCenter = false, topLeft = Offset(inset, inset), size = rect, style = style)
            val cx = w / 2
            val cy = h / 2
            val r = rect.width / 2
            val end = Math.toRadians(start + sweep)
            val ex = cx + r * Math.cos(end).toFloat()
            val ey = cy + r * Math.sin(end).toFloat()
            val tx = (-Math.sin(end)).toFloat()
            val ty = Math.cos(end).toFloat()
            val nx = Math.cos(end).toFloat()
            val ny = Math.sin(end).toFloat()
            val len = w * 0.2f
            val half = w * 0.14f
            val head = Path().apply {
                moveTo(ex + tx * len, ey + ty * len)
                lineTo(ex + nx * half, ey + ny * half)
                lineTo(ex - nx * half, ey - ny * half)
                close()
            }
            drawPath(head, color)
        }
        BrowserGlyph.DOWNLOAD -> {
            drawLine(color, Offset(w * 0.5f, h * 0.18f), Offset(w * 0.5f, h * 0.62f), strokeWidth = stroke, cap = StrokeCap.Round)
            val head = Path().apply {
                moveTo(w * 0.3f, h * 0.44f)
                lineTo(w * 0.5f, h * 0.64f)
                lineTo(w * 0.7f, h * 0.44f)
            }
            drawPath(head, color, style = style)
            drawLine(color, Offset(w * 0.24f, h * 0.82f), Offset(w * 0.76f, h * 0.82f), strokeWidth = stroke, cap = StrokeCap.Round)
        }
    }
}

@Composable
private fun BrowserGlyphButton(kind: BrowserGlyph, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val tint = MaterialTheme.colorScheme.primary.copy(alpha = if (enabled) 1f else 0.3f)
    Box(
        modifier = modifier.height(48.dp).clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(28.dp)) { drawGlyph(kind, tint, 2.6.dp.toPx()) }
    }
}

@Composable
private fun BrowserDownloadButton(ready: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val container = MaterialTheme.colorScheme.primary.copy(alpha = if (ready) 1f else 0.6f)
    Box(
        modifier = modifier.size(56.dp).clip(CircleShape).background(container).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(26.dp)) { drawGlyph(BrowserGlyph.DOWNLOAD, Color.White, 2.8.dp.toPx()) }
    }
}

private fun restoreScroll(view: WebView, y: Int, attempt: Int, valid: () -> Boolean) {
    if (!valid()) return
    val ready = view.contentHeight * view.resources.displayMetrics.density >= y + view.height
    if (ready || attempt >= 30) view.scrollTo(0, y)
    else view.postDelayed({ restoreScroll(view, y, attempt + 1, valid) }, 100)
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal actual fun InAppBrowser(startUrl: String, onClose: () -> Unit) {
    val tabs = remember { BrowserTabs() }
    val snapshots = remember(startUrl) { BrowserTabSnapshots<TabSnapshot>() }
    DisposableEffect(snapshots) { onDispose { snapshots.clear() } }
    var initial by remember(startUrl) { mutableStateOf(tabs.enter(startUrl)) }
    var epoch by remember { mutableStateOf(tabs.generation) }
    key(epoch, startUrl) {
        BrowserTabView(tabs, snapshots, initial, onClose) {
            initial = tabs.resumeUrl
            epoch = tabs.generation
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun BrowserTabView(
    tabs: BrowserTabs, snapshots: BrowserTabSnapshots<TabSnapshot>, initial: String,
    onClose: () -> Unit, refresh: () -> Unit
) {
    val lease = remember { tabs.generation }
    val video = remember { FullscreenVideo(tabs) }
    val tabId = remember { tabs.active }
    val s = LocalizationManager.Strings
    val holder = remember { arrayOfNulls<WebView>(1) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var address by remember { mutableStateOf(TextFieldValue(initial.ifEmpty { tabs.address })) }
    var access by remember { mutableStateOf<BrowserSiteAccess?>(null) }
    val released = remember { booleanArrayOf(false) }
    val filterState = remember { AtomicReference(BrowserFilterState(null)) }
    var bypass by remember { mutableStateOf(false) }
    var settingsSite by remember { mutableStateOf<String?>(null) }
    var visibleDocument by remember { mutableStateOf<String?>(null) }

    fun invalidateSnapshot() {
        if (lease != tabs.generation) return
        visibleDocument = null
        snapshots.remove(tabId)
    }

    fun releaseRenderer(view: WebView, gone: Boolean = false, defer: Boolean = false) {
        if (released[0]) return
        released[0] = true
        holder[0] = null
        filterState.set(BrowserFilterState(null))
        bypass = false
        settingsSite = null
        fun destroy() {
            (view.parent as? android.view.ViewGroup)?.removeView(view)
            if (!gone) {
                view.setFindListener(null)
                view.setDownloadListener(null)
                view.setOnScrollChangeListener(null)
                view.stopLoading()
                view.clearHistory()
            }
            view.destroy()
        }
        if (defer) android.os.Handler(android.os.Looper.getMainLooper()).post { destroy() }
        else destroy()
    }

    var ended by remember { mutableStateOf(false) }
    var settingsOpen by remember { mutableStateOf(false) }
    var preferences by remember { mutableStateOf(tabs.settings) }
    val baseZoom = remember { intArrayOf(100) }
    val filtering = remember { AtomicBoolean(tabs.settings.filterRequests) }
    val blocked by com.michelle.raouf.fetch_jet.core.network.BrowserBlockingStats.totalBlocked.collectAsState()
    val extraFilterList = remember { com.michelle.raouf.fetch_jet.core.network.BrowserFilterListStore.hostList }
    val linkLabels = remember(s.localeCode) { PageLinkLabels(s.localeCode) }
    var reviewedPage by remember { mutableStateOf<BrowserPageLink?>(null) }
    var linkIssue by remember { mutableStateOf<String?>(null) }
    var desktopChoice by remember { mutableStateOf<DesktopSiteChoice?>(null) }
    val originalSettings = remember { arrayOfNulls<Triple<String, Boolean, Boolean>>(1) }

    fun prepareSite(view: WebView, url: String) {
        if (holder[0] !== view || lease != tabs.generation) return
        val base = originalSettings[0] ?: return
        val enabled = tabs.prefersDesktop(url)
        val agent = DesktopSite.userAgent(base.first, enabled)
        val settings = view.settings
        settings.useWideViewPort = enabled || base.second
        settings.loadWithOverviewMode = enabled || base.third
        if (settings.userAgentString != agent) settings.userAgentString = agent
    }

    val pendingPopup = remember { arrayOfNulls<() -> Unit>(1) }

    fun syncFilterUi() {
        val current = filterState.get()
        bypass = current.bypass
        if (settingsSite != null && (current.pending != null || settingsSite != current.site)) settingsSite = null
    }

    fun loadPage(view: WebView, target: String) {
        if (holder[0] !== view || lease != tabs.generation) return
        invalidateSnapshot()
        pendingPopup[0]?.invoke()
        desktopChoice = null
        prepareSite(view, target)
        filterState.updateAndGet { it.navigate(target) }
        syncFilterUi()
        view.loadUrl(target)
    }

    var pageProgress by remember { mutableFloatStateOf(0f) }
    var entries by remember { mutableStateOf(tabs.historyEntries()) }
    val labels = remember(s.localeCode) { BookmarkLabels(s.localeCode) }
    var bookmarksOpen by remember { mutableStateOf(false) }
    var historyOpen by remember { mutableStateOf(false) }
    var overviewOpen by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var visibleIds by remember { mutableStateOf(tabs.ids) }
    val tabLabels = remember(s.localeCode) { browserTabLabels(s.localeCode) }
    val tabOverviewTitle = remember(s.localeCode) { browserTabsTitle(s.localeCode) }
    val historyTitle = tabs.historyTitle(s.localeCode)
    var canBack by remember { mutableStateOf(tabs.canBack) }
    var canForward by remember { mutableStateOf(tabs.canForward) }
    var picker by remember { mutableStateOf<BrowserMediaPicker?>(null) }
    var failed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val generation = remember { intArrayOf(0) }

    var pageFind by remember { mutableStateOf(PageFind(tabs)) }
    val findLabels = remember(s.localeCode) { PageFindLabels(s.localeCode) }
    var finding by remember { mutableStateOf(false) }
    var needle by remember { mutableStateOf("") }
    var counter by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }

    fun dispatchFind(direction: Int = 0) {
        val view = holder[0] ?: return
        if (!finding || lease != tabs.generation) return
        val owner = pageFind
        val request = owner.poll(direction) ?: return
        counter = pageFind.counter
        view.setFindListener { ordinal, count, done ->
            if (done && owner === pageFind && holder[0] === view && tabs.generation == lease) {
                view.setFindListener(null)
                pageFind.finish(request, ordinal, count)
                counter = pageFind.counter
                if (counter.isEmpty()) view.clearMatches()
                else view.post { if (holder[0] === view) dispatchFind() }
            }
        }
        if (direction == 0) view.findAllAsync(request.text) else view.findNext(direction > 0)
    }

    fun updateFind(text: String) {
        if (text.length > 256) return
        needle = text
        pageFind.change(text)
        counter = pageFind.counter
        if (counter.isEmpty()) holder[0]?.clearMatches() else dispatchFind()
    }

    fun closeFind() {
        if (!finding) return
        finding = false
        updateFind("")
    }

    fun dismissPicker() {
        picker?.cancelReplacement()
        generation[0]++
        picker = null
        scanning = false
        busy = false
        failed = false
    }

    fun inspect(index: Int? = null) {
        val view = holder[0] ?: return
        if (lease != tabs.generation || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val page = view.url ?: return
        if (busy) return
        closeFind()
        val ticket = ++generation[0]
        scanning = true
        busy = true
        view.evaluateJavascript(BrowserMedia.script) { raw ->
            if (ticket != generation[0] || holder[0] !== view || lease != tabs.generation) return@evaluateJavascript
            scanning = false
            busy = false
            if (view.url != page) {
                dismissPicker()
            } else if (index == null) {
                failed = false
                picker = BrowserMediaPicker(page, raw.orEmpty(), s.localeCode)
            } else if (picker?.replacing == true) {
                val current = picker ?: return@evaluateJavascript
                busy = true
                scope.launch {
                    val ok = current.replace(index, page, raw.orEmpty())
                    if (ticket != generation[0] || holder[0] !== view) return@launch
                    busy = false
                    if (ok) {
                        dismissPicker()
                        onClose()
                    } else failed = true
                }
            } else if (picker?.submit(index, page, raw.orEmpty()) == true) {
                dismissPicker()
                onClose()
            } else failed = true
        }
    }

    var restoring by remember { mutableStateOf(initial.isNotEmpty() && initial == tabs.resumeUrl) }
    var lost by remember { mutableStateOf(false) }

    fun captureTab() {
        if (lease != tabs.generation || tabs.active != tabId) return
        val view = holder[0] ?: return snapshots.remove(tabId)
        val live = view.url.orEmpty()
        fun ready() = holder[0] === view && lease == tabs.generation && tabs.active == tabId &&
            !lost && !restoring && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
            view.isAttachedToWindow && view.isShown && view.width > 0 && view.height > 0 &&
            view.progress == 100 && filterState.get().pending == null && visibleDocument == live &&
            live == view.url && live == tabs.address && view.certificate != null && access?.available(live) == true
        snapshots.capture(tabId, ready(), view.protectsContent(), privateTab = view.isPrivateBrowsingEnabled) {
            val image = view.tabSnapshot()
            if (!ready()) return@capture null
            if (view.protectsContent() || view.isPrivateBrowsingEnabled) {
                snapshots.clear()
                return@capture null
            }
            image
        }
    }

    fun checkpoint() {
        if (lease != tabs.generation || lost || restoring) return
        holder[0]?.let { tabs.record(tabId, it.url.orEmpty(), it.scrollY) }
        tabs.save()
    }

    fun switch(action: () -> Unit) {
        pendingPopup[0]?.invoke()
        video.release()
        checkpoint()
        dismissPicker()
        action()
        refresh()
    }

    fun sendPage(page: BrowserPageLink, external: Boolean) {
        if (reviewedPage !== page) return
        reviewedPage = null
        val view = holder[0]
        val target = page.consume(view?.url.orEmpty())
        if (view == null || target == null || busy || lost || picker != null || pageProgress < 1f) {
            linkIssue = linkLabels.unavailable
            return
        }
        val started = runCatching {
            if (external) {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(target)).addCategory(Intent.CATEGORY_BROWSABLE)
                view.context.startActivity(intent)
                true
            } else MoreLinks.systemShare?.invoke(target) == true
        }.getOrDefault(false)
        if (!started) linkIssue = s.errorHintTryAgain
    }

    fun endAccess(renew: Boolean) {
        val previous = access ?: return
        previous.revoke()
        access = null
        val view = holder[0] ?: return
        view.settings.setGeolocationEnabled(false)
        if (previous.used) {
            invalidateSnapshot()
            settingsOpen = false
            pendingPopup[0]?.invoke()
            video.release()
            closeFind()
            dismissPicker()
            reviewedPage = null
            desktopChoice = null
            bookmarksOpen = false
            historyOpen = false
            ended = true
            lost = true
            view.onPause()
            releaseRenderer(view, defer = true)
        } else if (renew && lease == tabs.generation && view.progress == 100 && view.certificate != null) {
            access = tabs.siteAccess(view.url.orEmpty())
        }
    }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                snapshots.clear()
                pendingPopup[0]?.invoke()
                if (scanning) {
                    generation[0]++
                    scanning = false
                    busy = false
                }
                reviewedPage = null
                video.exitCurrent()
                checkpoint()
                closeFind()
                endAccess(renew = true)
                holder[0]?.onPause()
            }
            if (event == Lifecycle.Event.ON_RESUME) holder[0]?.onResume()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    BackHandler {
        if (video.exitCurrent()) return@BackHandler
        if (overviewOpen) overviewOpen = false else if (menuOpen) menuOpen = false else if (finding) closeFind() else if (canBack) switch { tabs.move(-1) } else onClose()
    }

    Dialog(
        onDismissRequest = { if (!video.exitCurrent()) { if (overviewOpen) overviewOpen = false else if (menuOpen) menuOpen = false else if (finding) closeFind() else onClose() } },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = true)
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    if (finding) {
                        val manager = LocalFocusManager.current
                        LaunchedEffect(Unit) { focus.requestFocus() }
                        OutlinedTextField(
                            value = needle, onValueChange = { updateFind(it) }, singleLine = true,
                            label = { Text(findLabels.title, maxLines = 1) },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
                            keyboardActions = KeyboardActions(onSearch = { dispatchFind(1) }),
                            modifier = Modifier.weight(1f).focusRequester(focus).onPreviewKeyEvent {
                                when {
                                    it.type != KeyEventType.KeyDown -> false
                                    it.key == Key.Escape -> {
                                        manager.clearFocus()
                                        closeFind()
                                        true
                                    }
                                    it.key == Key.Enter -> {
                                        dispatchFind(if (it.isShiftPressed) -1 else 1)
                                        true
                                    }
                                    else -> false
                                }
                            }
                        )
                        Text("\u2066$counter\u2069", maxLines = 1)
                        IconButton(onClick = { updateFind(""); focus.requestFocus() },
                            modifier = Modifier.semantics { contentDescription = findLabels.clear }) { Text("×") }
                    } else {
                        FetchJetTextField(
                            value = address,
                            onValueChange = { address = it },
                            placeholder = s.browserAddressHint,
                            shape = RoundedCornerShape(16.dp),
                            leading = { BrowserConnectionMark(verified = access != null && !lost) },
                            ltr = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(onGo = {
                                val target = preferences.resolve(address.text)
                                if (target != null) {
                                    restoring = false
                                    holder[0]?.let { loadPage(it, target) }
                                }
                            }),
                            modifier = Modifier.weight(1f).onFocusChanged {
                                if (it.hasFocus) address = address.copy(selection = TextRange(0, address.text.length))
                            }
                        )
                    }
                    if (!finding) {
                        BrowserTabCount(
                            visibleIds.size, tabOverviewTitle,
                            onClick = {
                                closeFind()
                                captureTab()
                                visibleIds = tabs.ids
                                overviewOpen = true
                            }
                        )
                        Box {
                            IconButton(
                                onClick = { menuOpen = true },
                                modifier = Modifier.size(48.dp).semantics { contentDescription = s.moreTitle }
                            ) {
                                val tint = androidx.compose.material3.LocalContentColor.current
                                Canvas(Modifier.size(24.dp)) {
                                    for (step in -1..1) drawCircle(tint, 2.dp.toPx(), Offset(center.x, center.y + step * 6.dp.toPx()))
                                }
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                DropdownMenuItem(
                                    text = { Text(tabLabels.first) },
                                    enabled = tabs.canCreate,
                                    onClick = { menuOpen = false; captureTab(); switch { tabs.createFromToolbar() } }
                                )
                                DropdownMenuItem(
                                    text = { Text(historyTitle) },
                                    enabled = entries.isNotEmpty() && !busy && !lost && picker == null,
                                    onClick = { menuOpen = false; closeFind(); historyOpen = true }
                                )
                                DropdownMenuItem(
                                    text = { Text(labels.title) },
                                    enabled = !busy && !lost && picker == null,
                                    onClick = { menuOpen = false; closeFind(); bookmarksOpen = true }
                                )
                                DropdownMenuItem(
                                    text = { Text(com.michelle.raouf.fetch_jet.core.network.BrowserSettingsLabels(s.localeCode).title) },
                                    enabled = !busy && !lost && picker == null,
                                    onClick = {
                                        menuOpen = false
                                        pendingPopup[0]?.invoke()
                                        checkpoint()
                                        val current = filterState.get()
                                        settingsSite = if (current.pending == null) current.site else null
                                        bypass = current.bypass
                                        settingsOpen = true
                                    }
                                )
                                DropdownMenuItem(text = { Text(s.close) }, onClick = { menuOpen = false; onClose() })
                            }
                        }
                    }
                    if (!finding) BrowserSettingsEntry(
                        strings = s,
                        tabs = tabs,
                        enabled = !busy && !lost && picker == null,
                        open = settingsOpen,
                        onOpen = {},
                        showTrigger = false,
                        onClose = { settingsOpen = false; settingsSite = null },
                        liveUrl = { holder[0]?.url.orEmpty() },
                        blocked = blocked.toInt(),
                        bypass = bypass,
                        canBypass = settingsSite != null,
                        setBypass = { on ->
                            val next = filterState.updateAndGet { state ->
                                if (settingsSite != null && state.pending == null && state.site == settingsSite) state.setBypass(on) else state
                            }
                            bypass = next.bypass
                        },
                        onSaved = { value ->
                            if (value != preferences) snapshots.clear()
                            preferences = value
                            filtering.set(value.filterRequests)
                            holder[0]?.let {
                                it.settings.textZoom = baseZoom[0] * value.zoom / 100
                                CookieManager.getInstance().setAcceptThirdPartyCookies(it, value.thirdPartyCookies)
                            }
                        },
                        permissions = {
                            val page = access
                            fun current(): Boolean {
                                val view = holder[0] ?: return false
                                return page != null && access === page && settingsOpen && !busy && !lost &&
                                    !restoring && view.isAttachedToWindow && view.progress == 100 &&
                                    lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                                    page.available(view.url.orEmpty())
                            }
                            BrowserSitePermissions(
                                BrowserSiteLabels(s.localeCode), s.cancel, page, ::current,
                                allow = { capability ->
                                    val view = holder[0]
                                    val success = current() && view != null && page?.allow(
                                        capability, view.url.orEmpty(), view.context.authorized(capability)
                                    ) == true
                                    if (success && capability == BrowserCapability.LOCATION)
                                        view.settings.setGeolocationEnabled(true)
                                    success
                                },
                                revoke = { if (access === page) endAccess(renew = true) }
                            )
                        },
                        onCleared = { snapshots.clear(); refresh() }
                    )
                    if (finding) TextButton(onClick = ::closeFind) { Text(s.close) }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (finding) {
                        val movable = counter.isNotEmpty() && pageFind.canMove
                        TextButton(onClick = { dispatchFind(-1) }, enabled = movable) { Text(findLabels.previous) }
                        TextButton(onClick = { dispatchFind(1) }, enabled = movable) { Text(findLabels.next) }
                    } else {
                        BrowserGlyphButton(BrowserGlyph.BACK, canBack, Modifier.weight(1f)) { switch { tabs.move(-1) } }
                        BrowserGlyphButton(BrowserGlyph.FORWARD, canForward, Modifier.weight(1f)) { switch { tabs.move(1) } }
                        BrowserGlyphButton(BrowserGlyph.RELOAD, !lost, Modifier.weight(1f)) {
                            invalidateSnapshot()
                            restoring = false
                            val view = holder[0]
                            if (view?.url.isNullOrBlank()) tabs.address.takeIf { it.isNotEmpty() }?.let { link -> view?.let { loadPage(it, link) } }
                            else { checkpoint(); view?.let { prepareSite(it, it.url.orEmpty()); it.reload() } }
                        }
                        val site = desktopChoice
                        IconButton(
                            onClick = {
                                val view = holder[0]
                                val target = view?.url
                                if (view != null && target != null && site === desktopChoice && site != null &&
                                    pageProgress >= 1f && !lost && !busy && picker == null) {
                                    checkpoint()
                                    if (site.toggle(target)) {
                                        restoring = true
                                        loadPage(view, target)
                                    }
                                }
                            },
                            enabled = site != null && !lost && !busy && picker == null && pageProgress >= 1f,
                            modifier = Modifier.weight(1f).semantics {
                                contentDescription = DesktopSite.label(s.localeCode)
                                selected = site?.enabled == true
                            }
                        ) {
                            val color = if (site?.enabled == true) MaterialTheme.colorScheme.primary
                                else androidx.compose.material3.LocalContentColor.current
                            Canvas(Modifier.size(24.dp)) {
                                val pen = 2.dp.toPx()
                                drawRect(color, Offset(pen, 4.dp.toPx()), Size(20.dp.toPx(), 13.dp.toPx()),
                                    style = Stroke(pen))
                                drawLine(color, Offset(center.x, 17.dp.toPx()), Offset(center.x, 21.dp.toPx()), pen)
                                drawLine(color, Offset(7.dp.toPx(), 21.dp.toPx()), Offset(17.dp.toPx(), 21.dp.toPx()), pen)
                                if (site?.enabled == true) drawRect(color, Offset(5.dp.toPx(), 7.dp.toPx()), Size(14.dp.toPx(), 7.dp.toPx()))
                            }
                        }
                        IconButton(
                            onClick = { finding = true },
                            enabled = !lost && !busy && pageProgress >= 1f && tabs.address.isNotEmpty(),
                            modifier = Modifier.weight(1f).semantics { contentDescription = findLabels.title }
                        ) {
                            val color = androidx.compose.material3.LocalContentColor.current
                            Canvas(Modifier.size(24.dp)) {
                                drawCircle(color, 7.dp.toPx(), Offset(10.dp.toPx(), 10.dp.toPx()), style = Stroke(2.dp.toPx()))
                                drawLine(color, Offset(15.dp.toPx(), 15.dp.toPx()), Offset(21.dp.toPx(), 21.dp.toPx()), 2.dp.toPx())
                            }
                        }
                        IconButton(
                            onClick = {
                                reviewedPage = tabs.pageLink(holder[0]?.url.orEmpty())
                                if (reviewedPage == null) linkIssue = linkLabels.unavailable
                            },
                            enabled = !lost && !busy && picker == null && pageProgress >= 1f && tabs.address.isNotEmpty(),
                            modifier = Modifier.weight(1f).semantics { contentDescription = linkLabels.share + ", " + linkLabels.external }
                        ) {
                            val tint = androidx.compose.material3.LocalContentColor.current
                            Canvas(Modifier.size(24.dp)) {
                                val left = Offset(5.dp.toPx(), 12.dp.toPx())
                                val top = Offset(18.dp.toPx(), 5.dp.toPx())
                                val bottom = Offset(top.x, 19.dp.toPx())
                                drawLine(tint, left, top, 2.dp.toPx())
                                drawLine(tint, left, bottom, 2.dp.toPx())
                                for (point in listOf(left, top, bottom)) drawCircle(tint, 3.dp.toPx(), point)
                            }
                        }
                    }
                }
                if (pageProgress in 0.01f..0.99f) {
                    LinearProgressIndicator(progress = { pageProgress }, modifier = Modifier.fillMaxWidth())
                }
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (lost) {
                    Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                        if (ended) Text(BrowserSiteLabels(s.localeCode).ended)
                        Button(onClick = { switch { tabs.detach() } }) { Text(s.retry) }
                    }
                } else AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { context ->
                        WebView(context).apply {
                            if (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
                                WebView.setWebContentsDebuggingEnabled(true)
                            }
                            layoutParams = android.view.ViewGroup.LayoutParams(
                                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                                android.view.ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            settings.setGeolocationEnabled(false)
                            settings.mediaPlaybackRequiresUserGesture = true
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.javaScriptCanOpenWindowsAutomatically = false
                            settings.setSupportMultipleWindows(true)
                            CookieManager.getInstance().setAcceptCookie(true)
                            baseZoom[0] = settings.textZoom
                            settings.textZoom = baseZoom[0] * preferences.zoom / 100
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, preferences.thirdPartyCookies)
                            setDownloadListener { url, _, contentDisposition, mimeType, _ ->
                                if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@setDownloadListener
                                if (settingsOpen || !preferences.reviewAttachments || restoring || busy || picker != null || tabs.generation != lease || holder[0] !== this) return@setDownloadListener
                                val page = this.url ?: return@setDownloadListener
                                closeFind()
                                reviewedPage = null
                                picker = BrowserMediaPicker.attachment(
                                    page, url, URLUtil.guessFileName(url, contentDisposition, mimeType), s.localeCode
                                )
                            }
                            webViewClient = object : WebViewClient() {
                                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                                    if (holder[0] !== view || lease != tabs.generation) return null
                                    if (request.isForMainFrame) {
                                        val scheme = request.url.scheme
                                        val target = if (scheme == "http" || scheme == "https") request.url.toString() else ""
                                        filterState.updateAndGet { it.navigate(target) }
                                        view.post {
                                            if (holder[0] === view && lease == tabs.generation) syncFilterUi()
                                        }
                                    }
                                    if (!filtering.get() || (request.url.scheme != "http" && request.url.scheme != "https") ||
                                        !BrowserFilter.blocks(request.url.host.orEmpty(), request.isForMainFrame, filterState.get(), extraFilterList.value)) return null
                                    com.michelle.raouf.fetch_jet.core.network.BrowserBlockingStats.recordBlocked(isPrivate = false)
                                    return WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(),
                                        java.io.ByteArrayInputStream(byteArrayOf()))
                                }

                                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                                    if (holder[0] === view) {
                                        invalidateSnapshot()
                                        access?.revoke()
                                        access = null
                                        settingsOpen = false
                                        reviewedPage = null
                                        pendingPopup[0]?.invoke()
                                        releaseRenderer(view, gone = true, defer = true)
                                        video.release()
                                        closeFind()
                                        dismissPicker()
                                        lost = true
                                    }
                                    return true
                                }

                                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                    val scheme = request.url.scheme?.lowercase()
                                    if (scheme != "http" && scheme != "https") return true
                                    if (holder[0] !== view || lease != tabs.generation) return true
                                    if (request.isForMainFrame && request.method == "GET" && !request.isRedirect)
                                        prepareSite(view, request.url.toString())
                                    return false
                                }

                                override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                                    if (lease != tabs.generation || holder[0] !== view) return
                                    invalidateSnapshot()
                                    filterState.updateAndGet { it.navigate(url) }
                                    syncFilterUi()
                                    endAccess(renew = false)
                                    if (lost) return
                                    pendingPopup[0]?.invoke()
                                    settingsOpen = false
                                    desktopChoice = null
                                    reviewedPage = null
                                    video.exitCurrent()
                                    closeFind()
                                    view.setFindListener(null)
                                    pageFind = PageFind(tabs)
                                    bookmarksOpen = false
                                    historyOpen = false
                                    dismissPicker()
                                    address = TextFieldValue(url)
                                    canBack = tabs.canBack
                                    canForward = tabs.canForward
                                }

                                override fun onPageCommitVisible(view: WebView, url: String) {
                                    if (lease != tabs.generation || holder[0] !== view || view.url != url) return
                                    visibleDocument = url
                                    filterState.updateAndGet { it.commit(url) }
                                    syncFilterUi()
                                }

                                override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                                    if (holder[0] === view && visibleDocument != url) invalidateSnapshot()
                                }

                                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                                    if (lease != tabs.generation || holder[0] !== view || !request.isForMainFrame) return
                                    invalidateSnapshot()
                                    filterState.updateAndGet { it.abort() }
                                    syncFilterUi()
                                }

                                override fun onPageFinished(view: WebView, url: String) {
                                    if (lease != tabs.generation || holder[0] !== view || view.url != url) return
                                    restoring = false
                                    tabs.commit(tabId, url)
                                    if (access == null && view.certificate != null) access = tabs.siteAccess(url)
                                    desktopChoice = tabs.desktopChoice(url)
                                    view.post {
                                        if (holder[0] === view && lease == tabs.generation && view.url == url && view.progress == 100)
                                            prepareSite(view, url)
                                    }
                                    entries = tabs.historyEntries()
                                    bookmarksOpen = false
                                    historyOpen = false
                                    address = TextFieldValue(url)
                                    canBack = tabs.canBack
                                    canForward = tabs.canForward
                                    val saved = tabs.scroll
                                    if (saved > 0 && tabs.address == url) restoreScroll(view, saved, 0) {
                                        lease == tabs.generation && holder[0] === view && view.url == url
                                    }
                                }
                            }
                            val renderer = this
                            webChromeClient = object : WebChromeClient() {
                                private fun permit(origin: String, resources: List<BrowserCapability>): Boolean {
                                    if (holder[0] !== renderer || lease != tabs.generation || !renderer.isAttachedToWindow ||
                                        !renderer.hasWindowFocus() || !renderer.isShown || renderer.progress != 100 ||
                                        renderer.certificate == null || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
                                        busy || lost || restoring || settingsOpen || historyOpen || bookmarksOpen ||
                                        finding || reviewedPage != null || picker != null || pendingPopup[0] != null) return false
                                    return access?.handle(origin, renderer.url.orEmpty(), resources,
                                        resources.all { renderer.context.authorized(it) }) == true
                                }

                                override fun onPermissionRequest(request: PermissionRequest) = request.answer(::permit)

                                override fun onGeolocationPermissionsShowPrompt(
                                    origin: String, callback: GeolocationPermissions.Callback
                                ) {
                                    callback.invoke(origin, permit(origin, listOf(BrowserCapability.LOCATION)), false)
                                }

                                override fun onShowCustomView(view: android.view.View, callback: WebChromeClient.CustomViewCallback) {
                                    val allowed = holder[0] === renderer && tabs.generation == lease &&
                                        renderer.isAttachedToWindow && renderer.hasWindowFocus() &&
                                        lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                                        !lost && !busy && picker == null && !settingsOpen && !bookmarksOpen && !historyOpen && view.parent == null
                                    var overlay: android.app.Dialog? = null
                                    var container: android.widget.FrameLayout? = null
                                    if (!video.enter(callback, allowed) {
                                            overlay?.setOnDismissListener(null)
                                            runCatching { container?.removeView(view) }
                                            runCatching { overlay?.dismiss() }
                                            runCatching { callback.onCustomViewHidden() }
                                        }) return
                                    try {
                                        closeFind()
                                        val frame = android.widget.FrameLayout(renderer.context)
                                        container = frame
                                        frame.setBackgroundColor(android.graphics.Color.BLACK)
                                        frame.addView(view, android.widget.FrameLayout.LayoutParams(-1, -1))
                                        val dialog = android.app.Dialog(renderer.context, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
                                        overlay = dialog
                                        dialog.setContentView(frame)
                                        dialog.setCanceledOnTouchOutside(false)
                                        dialog.setOnDismissListener { video.exit(callback) }
                                        dialog.setOnKeyListener { _, code, event ->
                                            if (code == android.view.KeyEvent.KEYCODE_ESCAPE || code == android.view.KeyEvent.KEYCODE_BACK) {
                                                if (event.action == android.view.KeyEvent.ACTION_UP && !event.isCanceled) video.exit(callback)
                                                true
                                            } else false
                                        }
                                        dialog.show()
                                        dialog.window?.let { window ->
                                            window.setLayout(-1, -1)
                                            if (android.os.Build.VERSION.SDK_INT >= 30) {
                                                window.setDecorFitsSystemWindows(false)
                                                window.insetsController?.let { bars ->
                                                    bars.systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                                                    bars.hide(android.view.WindowInsets.Type.systemBars())
                                                }
                                            }
                                        }
                                        view.requestFocus()
                                    } catch (_: RuntimeException) {
                                        video.exit(callback)
                                    }
                                }

                                override fun onHideCustomView() {
                                    if (holder[0] === renderer) video.exitCurrent()
                                }

                                override fun onProgressChanged(view: WebView, newProgress: Int) {
                                    if (holder[0] === view) pageProgress = newProgress / 100f
                                }

                                override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                                    val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
                                    fun ready() = view === holder[0] && lease == tabs.generation &&
                                        view.isAttachedToWindow && view.hasWindowFocus() &&
                                        lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                                        !busy && !lost && !restoring && picker == null && reviewedPage == null &&
                                        !settingsOpen && !historyOpen && !bookmarksOpen && !finding
                                    if (!ready() || pendingPopup[0] != null) return false
                                    val ticket = tabs.beginPopup(view.url.orEmpty(), isUserGesture) ?: return false
                                    val popup = WebView(view.context)
                                    val handler = android.os.Handler(android.os.Looper.getMainLooper())
                                    var finished = false
                                    fun dispose() {
                                        if (finished) return
                                        finished = true
                                        ticket.cancel()
                                        pendingPopup[0] = null
                                        handler.removeCallbacksAndMessages(null)
                                        handler.post { popup.destroy() }
                                    }
                                    pendingPopup[0] = ::dispose
                                    try {
                                        popup.settings.apply {
                                            setGeolocationEnabled(false)
                                            javaScriptEnabled = false
                                            blockNetworkLoads = true
                                            allowFileAccess = false
                                            allowContentAccess = false
                                        }
                                        popup.webViewClient = object : WebViewClient() {
                                            override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest): Boolean {
                                                if (finished || v !== popup) return true
                                                val target = if (ready()) ticket.consume(view.url.orEmpty(),
                                                    request.url.toString(), request.method, request.isForMainFrame) else null
                                                dispose()
                                                if (target != null) loadPage(view, target)
                                                return true
                                            }

                                            override fun onRenderProcessGone(v: WebView, detail: RenderProcessGoneDetail): Boolean {
                                                dispose()
                                                return true
                                            }
                                        }
                                        popup.webChromeClient = object : WebChromeClient() {
                                            override fun onCloseWindow(window: WebView) = dispose()
                                        }
                                        handler.postDelayed({ dispose() }, 5000L)
                                        transport.webView = popup
                                        resultMsg.sendToTarget()
                                    } catch (_: RuntimeException) {
                                        dispose()
                                        return false
                                    }
                                    return true
                                }
                            }
                            originalSettings[0] = Triple(settings.userAgentString, settings.useWideViewPort, settings.loadWithOverviewMode)
                            holder[0] = this
                            setOnScrollChangeListener { _, _, y, _, _ ->
                                if (!restoring && lease == tabs.generation && holder[0] === this && pageProgress >= 1f)
                                    tabs.record(tabId, url.orEmpty(), y)
                            }
                            if (initial.isNotEmpty()) loadPage(this, initial)
                        }
                    },
                    onRelease = release@{
                        if (released[0]) return@release
                        access?.revoke()
                        access = null
                        video.release()
                        pageFind.change("")
                        dismissPicker()
                        if (!restoring && lease == tabs.generation && holder[0] === it) {
                            val page = it.url.orEmpty()
                            if (page.startsWith("http")) {
                                tabs.record(tabId, page, it.scrollY)
                                BrowserRequests.saveScrollPosition(page, it.scrollY)
                            }
                            tabs.save()
                        }
                        pendingPopup[0]?.invoke()
                        releaseRenderer(it)
                    }
                )
                BrowserDownloadButton(
                    ready = !busy && !lost,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp)
                ) {
                    inspect()
                }
                }
            }
        }
    }
    reviewedPage?.let { page ->
        AlertDialog(
            onDismissRequest = { reviewedPage = null },
            title = { Text(s.addLinkLabel) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("\u2066${page.url}\u2069")
                    TextButton(onClick = { sendPage(page, false) }) { Text(linkLabels.share) }
                    TextButton(onClick = { sendPage(page, true) }) { Text(linkLabels.external) }
                }
            },
            confirmButton = { TextButton(onClick = { reviewedPage = null }) { Text(s.cancel) } }
        )
    }
    linkIssue?.let { issue ->
        AlertDialog(
            onDismissRequest = { linkIssue = null },
            text = { Text(issue) },
            confirmButton = { TextButton(onClick = { linkIssue = null }) { Text(s.close) } }
        )
    }
    if (overviewOpen) {
        Dialog(
            onDismissRequest = { overviewOpen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = true)
        ) {
            BrowserTabsOverview(
                cards = snapshots.cards(visibleIds) { tabs.label(it).ifBlank { tabLabels.first } },
                active = tabId,
                title = tabOverviewTitle,
                newLabel = tabLabels.first,
                closeLabel = tabLabels.second,
                doneLabel = s.done,
                canCreate = tabs.canCreate,
                onDone = { overviewOpen = false },
                onNew = { overviewOpen = false; switch { tabs.createFromToolbar() } },
                onSelect = { item ->
                    overviewOpen = false
                    if (item != tabId) switch { tabs.select(item) }
                },
                onClose = { item ->
                    snapshots.remove(item)
                    if (item == tabId) {
                        overviewOpen = false
                        switch { tabs.close(item) }
                    } else {
                        tabs.close(item)
                        visibleIds = tabs.ids
                    }
                }
            )
        }
    }
    if (bookmarksOpen && picker == null && !lost && !busy) {
        BookmarkDialog(tabs, labels, { bookmarksOpen = false }) { target ->
            bookmarksOpen = false
            if (tabs.generation == lease) {
                checkpoint()
                restoring = false
                holder[0]?.let { loadPage(it, target) }
            }
        }
    }
    if (historyOpen && picker == null && !lost) {
        AlertDialog(
            onDismissRequest = { historyOpen = false },
            title = { Text(historyTitle) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    entries.forEach { entry ->
                        TextButton(modifier = Modifier.fillMaxWidth(), onClick = {
                            historyOpen = false
                            checkpoint()
                            if (tabs.revisit(entry)) refresh()
                        }) {
                            Text("\u2066${entry.url}\u2069", Modifier.fillMaxWidth())
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { historyOpen = false }) { Text(s.cancel) } }
        )
    }
    picker?.let { list ->
        AlertDialog(
            onDismissRequest = { dismissPicker() },
            title = { Text(if (list.replacing) s.refreshLink else s.browserDownloadMedia) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (failed && list.replacing) Text(s.refreshLinkMismatch)
                    else if (failed || list.incomplete) Text(list.warning)
                    if (failed || list.rows.isEmpty()) {
                        TextButton(enabled = !busy, onClick = { inspect() }) { Text(s.retry) }
                    }
                    list.rows.forEach { row ->
                        TextButton(enabled = !busy && !failed, onClick = { inspect(row.index) }) {
                            Text(row.format + " · " + row.location + " " + row.details + "\n" + row.source)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { dismissPicker() }) { Text(s.cancel) }
            },
            dismissButton = {
                if (!list.replacing && !list.attachment) TextButton(enabled = !busy && !failed, onClick = {
                    if (list.submitPage(holder[0]?.url.orEmpty())) {
                        dismissPicker()
                        onClose()
                    } else failed = true
                }) { Text(s.browserSendPage) }
            }
        )
    }
}

@Composable
private fun BookmarkDialog(
    tabs: BrowserTabs,
    labels: BookmarkLabels,
    dismiss: () -> Unit,
    navigate: (String) -> Unit
) {
    val s = LocalizationManager.Strings
    var panel by remember { mutableStateOf(tabs.bookmarks()) }
    var editing by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<BrowserBookmark?>(null) }
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }

    fun edit(item: BrowserBookmark?) {
        selected = item
        name = item?.name.orEmpty()
        url = item?.url ?: panel.currentUrl
        error = false
        editing = true
    }

    fun finish(ok: Boolean) {
        error = !ok
        if (ok) {
            panel = tabs.bookmarks()
            editing = false
            selected = null
        }
    }

    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(if (!editing) labels.title else if (selected == null) labels.add else labels.edit) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (error || !panel.available) Text(labels.error, color = MaterialTheme.colorScheme.error)
                if (editing) {
                    OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(s.homeColumnName) })
                    OutlinedTextField(url, { url = it }, singleLine = true, label = { Text(s.addLinkLabel) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = androidx.compose.ui.text.style.TextDirection.Ltr))
                    selected?.let { item ->
                        TextButton(onClick = { finish(panel.remove(item)) }) { Text(s.remove) }
                    }
                } else if (panel.available) {
                    TextButton(onClick = { edit(null) }) { Text(labels.add) }
                    panel.entries.forEach { item ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(modifier = Modifier.weight(1f), onClick = {
                                val target = panel.open(item)
                                if (target == null) error = true else navigate(target)
                            }) {
                                Column {
                                    Text(item.name)
                                    Text("\u2066${item.url}\u2069", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            TextButton(onClick = { edit(item) }) { Text(labels.edit) }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (editing) TextButton(enabled = name.isNotBlank() && url.isNotBlank(),
                onClick = { finish(panel.save(selected, name, url)) }) { Text(s.save) }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(s.cancel) } }
    )
}
