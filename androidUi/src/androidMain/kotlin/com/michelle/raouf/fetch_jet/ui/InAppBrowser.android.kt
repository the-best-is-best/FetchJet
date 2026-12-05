package com.michelle.raouf.fetch_jet.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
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
import com.michelle.raouf.fetch_jet.core.network.ExternalDownloadBridge
import com.michelle.raouf.fetch_jet.core.network.ExternalDownloadRequest
import com.michelle.raouf.fetch_jet.core.network.NetworkSettings
import com.michelle.raouf.fetch_jet.core.network.SiteLogin
import com.tbib.kmp_localization.LocalizationManager

private fun finderScript(token: String) = """
(function () {
  if (window !== window.top) return;
  var last = "";
  function look() {
    var found = "";
    var list = document.querySelectorAll("video, audio");
    for (var i = 0; i < list.length; i++) {
      var s = list[i].currentSrc || list[i].src || "";
      if (/^https?:/i.test(s) && !/\.m3u8|\.mpd/i.test(s)) { found = s; break; }
    }
    if (found !== last) {
      last = found;
      try { FJMedia.found("$token", found); } catch (e) {}
    }
  }
  setInterval(look, 700);
  look();
  if (!window.__fjLoginWatch) {
    window.__fjLoginWatch = true;
    document.addEventListener("input", function (e) {
      var t = e.target;
      if (t && t.type === "password" && t.value) { try { FJLogin.typed(); } catch (x) {} }
    }, true);
  }
})();
"""

private class MediaBridge(private val token: String, private val onFound: (String) -> Unit) {
    private val main = Handler(Looper.getMainLooper())

    @JavascriptInterface
    fun found(token: String, url: String) {
        if (token != this.token) return
        val clean = url.trim()
        if (clean.isNotEmpty() && !clean.startsWith("http://", true) && !clean.startsWith("https://", true)) return
        if (clean.length > 8192 || clean.any { it < ' ' }) return
        main.post { onFound(clean) }
    }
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

private class LoginBridge(private val onTyped: () -> Unit) {
    private val main = Handler(Looper.getMainLooper())

    @JavascriptInterface
    fun typed() {
        main.post { onTyped() }
    }
}

private var savedHistory: Bundle? = null

private fun restoreScroll(view: WebView, y: Int, attempt: Int) {
    val ready = view.contentHeight * view.resources.displayMetrics.density >= y + view.height
    if (ready || attempt >= 30) view.scrollTo(0, y)
    else view.postDelayed({ restoreScroll(view, y, attempt + 1) }, 100)
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal actual fun InAppBrowser(startUrl: String, onClose: () -> Unit) {
    val s = LocalizationManager.Strings
    val holder = remember { arrayOfNulls<WebView>(1) }
    var address by remember { mutableStateOf(TextFieldValue(startUrl)) }
    var progress by remember { mutableFloatStateOf(0f) }
    var canBack by remember { mutableStateOf(false) }
    var canForward by remember { mutableStateOf(false) }
    var media by remember { mutableStateOf("") }
    val loginTyped = remember { booleanArrayOf(false) }
    val mediaToken = remember { java.util.UUID.randomUUID().toString() }
    val finder = remember(mediaToken) { finderScript(mediaToken) }
    val popups = remember { mutableListOf<WebView>() }

    fun rememberSession(view: WebView) {
        val page = view.url.orEmpty()
        val host = android.net.Uri.parse(page).host.orEmpty()
        if (host.isEmpty()) return
        val manager = CookieManager.getInstance()
        manager.flush()
        val cookie = manager.getCookie(page).orEmpty()
        if (cookie.isBlank()) return
        NetworkSettings.saveCookie(SiteLogin.cleanSite(host), cookie)
        loginTyped[0] = false
    }

    fun send(view: WebView?, url: String, fileName: String = "") {
        val page = view?.url.orEmpty()
        if (com.michelle.raouf.fetch_jet.core.network.BrowserRecapture.offerFromBrowser(url, page) { accepted ->
                if (accepted) onClose()
            }) return
        val cookie = CookieManager.getInstance().getCookie(url).orEmpty()
        ExternalDownloadBridge.dispatch(
            ExternalDownloadRequest(
                url = url,
                cookie = cookie,
                referer = page,
                userAgent = view?.settings?.userAgentString.orEmpty(),
                fileName = fileName
            )
        )
        onClose()
    }

    BackHandler {
        val view = holder[0]
        if (view != null && view.canGoBack()) view.goBack() else onClose()
    }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = true)
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    FetchJetTextField(
                        value = address,
                        onValueChange = { address = it },
                        placeholder = s.browserAddressHint,
                        ltr = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = {
                            val target = browserAddressToUrl(address.text)
                            if (target.isNotEmpty()) holder[0]?.loadUrl(target)
                        }),
                        modifier = Modifier.weight(1f).onFocusChanged {
                            if (it.hasFocus) address = address.copy(selection = TextRange(0, address.text.length))
                        }
                    )
                    TextButton(onClick = onClose) { Text(s.close) }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    BrowserGlyphButton(BrowserGlyph.BACK, canBack, Modifier.weight(1f)) { holder[0]?.goBack() }
                    BrowserGlyphButton(BrowserGlyph.FORWARD, canForward, Modifier.weight(1f)) { holder[0]?.goForward() }
                    BrowserGlyphButton(BrowserGlyph.RELOAD, true, Modifier.weight(1f)) { holder[0]?.reload() }
                }
                if (progress in 0.01f..0.99f) {
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                }
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                AndroidView(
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
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.javaScriptCanOpenWindowsAutomatically = true
                            settings.setSupportMultipleWindows(true)
                            CookieManager.getInstance().setAcceptCookie(true)
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                            addJavascriptInterface(MediaBridge(mediaToken) { media = it }, "FJMedia")
                            addJavascriptInterface(LoginBridge { loginTyped[0] = true }, "FJLogin")
                            setDownloadListener { url, _, contentDisposition, mimeType, _ ->
                                send(this, url, URLUtil.guessFileName(url, contentDisposition, mimeType))
                            }
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                    val scheme = request.url.scheme?.lowercase()
                                    return scheme != "http" && scheme != "https"
                                }

                                override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                                    media = ""
                                    address = TextFieldValue(url)
                                    canBack = view.canGoBack()
                                    canForward = view.canGoForward()
                                }

                                override fun onPageFinished(view: WebView, url: String) {
                                    address = TextFieldValue(url)
                                    canBack = view.canGoBack()
                                    canForward = view.canGoForward()
                                    view.evaluateJavascript(finder, null)
                                    if (loginTyped[0]) {
                                        view.evaluateJavascript("document.querySelector('input[type=password]') === null") { gone ->
                                            if (gone == "true") rememberSession(view)
                                        }
                                    }
                                    val savedScroll = BrowserRequests.takeSavedScrollPosition(url)
                                    if (savedScroll > 0) restoreScroll(view, savedScroll, 0)
                                }
                            }
                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView, newProgress: Int) {
                                    progress = newProgress / 100f
                                }

                                override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                                    val popup = WebView(view.context)
                                    popups.add(popup)
                                    fun dispose(v: WebView) {
                                        if (popups.remove(v)) v.post { v.destroy() }
                                    }
                                    popup.webViewClient = object : WebViewClient() {
                                        override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest): Boolean {
                                            val scheme = request.url.scheme?.lowercase()
                                            if (scheme == "http" || scheme == "https") view.loadUrl(request.url.toString())
                                            dispose(v)
                                            return true
                                        }
                                    }
                                    popup.webChromeClient = object : WebChromeClient() {
                                        override fun onCloseWindow(window: WebView) {
                                            dispose(window)
                                        }
                                    }
                                    (resultMsg.obj as WebView.WebViewTransport).webView = popup
                                    resultMsg.sendToTarget()
                                    return true
                                }
                            }
                            holder[0] = this
                            val history = savedHistory
                            if (startUrl.isNotBlank() || history == null || restoreState(history) == null) {
                                loadUrl(browserAddressToUrl(startUrl).ifEmpty { BrowserRequests.lastPage() ?: "https://www.google.com" })
                            }
                        }
                    },
                    onRelease = {
                        val page = it.url.orEmpty()
                        if (page.startsWith("http")) {
                            BrowserRequests.saveScrollPosition(page, it.scrollY)
                            savedHistory = Bundle().also { state -> it.saveState(state) }
                        }
                        popups.toList().forEach { p -> p.destroy() }
                        popups.clear()
                        it.destroy()
                        holder[0] = null
                    }
                )
                BrowserDownloadButton(
                    ready = media.isNotEmpty(),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp)
                ) {
                    if (media.isNotEmpty()) send(holder[0], media)
                    else holder[0]?.url?.let { send(holder[0], it) }
                }
                }
            }
        }
    }
}
