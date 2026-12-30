package com.michelle.raouf.fetch_jet.feature.media_extractor

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.deniscerri.ytdl.core.RuntimeManager
import com.deniscerri.ytdl.core.models.YTDLRequest
import com.deniscerri.ytdl.util.FileUtil
import com.michelle.raouf.fetch_jet.core.filesystem.PathResolver
import com.michelle.raouf.fetch_jet.core.log.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONTokener
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

private val isUpdatingYtDlp = AtomicBoolean(false)

@SuppressLint("SetJavaScriptEnabled")
internal actual suspend fun resolveRedditShareInBrowser(url: String): String? = withContext(Dispatchers.Main) {
    val context = PathResolver.appContext ?: return@withContext null
    val browser = runCatching { WebView(context) }.getOrNull() ?: return@withContext null
    try {
        withTimeoutOrNull(12_000) {
            suspendCancellableCoroutine { result ->
                fun finish(target: String?) {
                    if (result.isActive) result.resume(target)
                }
                browser.settings.javaScriptEnabled = true
                browser.settings.domStorageEnabled = true
                browser.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        if (!request.isForMainFrame) return false
                        val next = request.url.toString()
                        canonicalRedditShareTarget(next)?.let { finish(it); return true }
                        if (isRedditSessionOrigin(next)) return false
                        finish(null)
                        return true
                    }

                    override fun onPageFinished(view: WebView, address: String) {
                        if (!result.isActive) return
                        canonicalRedditShareTarget(address)?.let { finish(it); return }
                        view.evaluateJavascript("document.querySelector('link[rel=canonical]')?.href || ''") { json ->
                            val canonical = runCatching { JSONTokener(json).nextValue() as? String }.getOrNull()
                            canonical?.let(::canonicalRedditShareTarget)?.let(::finish)
                        }
                    }

                    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                        if (request.isForMainFrame) finish(null)
                    }

                    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                        if (request.isForMainFrame) finish(null)
                    }
                }
                browser.loadUrl(url)
            }
        }
    } finally {
        browser.stopLoading()
        browser.destroy()
    }
}

internal fun androidYtDlpHeaderArgs(headers: Map<String, String>, url: String): List<String> {
    val redditBrowserCookie = if (isRedditSessionOrigin(url)) {
        runCatching { CookieManager.getInstance().getCookie("https://www.reddit.com/") }.getOrNull()
    } else null
    return ytDlpHeaderArgs(headers, url, redditBrowserCookie)
}

/**
 * Passes `--cookies`: the app's cookies.txt, plus the Reddit sign-in for a Reddit link (written to a
 * private temp file; yt-dlp may rewrite its cookie file, so the saved login is never the one it touches).
 */
internal fun addAndroidCookies(
    context: Context,
    request: YTDLRequest,
    headers: Map<String, String>,
    url: String
) {
    val reddit = if (isRedditSessionOrigin(url)) {
        val browser = runCatching { CookieManager.getInstance().getCookie("https://www.reddit.com/") }.getOrNull()
        redditSessionCookie(headers, url, browser)
    } else null
    if (reddit == null) {
        FileUtil.getCookieFile(context) { request.addOption("--cookies", it) }
        return
    }
    val file = java.io.File(context.cacheDir, "reddit-cookies.txt")
    val own = java.io.File(context.filesDir, "cookies.txt").takeIf { it.isFile }?.readText().orEmpty()
    file.writeText(
        own.trimEnd() + (if (own.isBlank()) "" else "\n") +
            redditNetscapeCookies(reddit, System.currentTimeMillis() / 1000 + 365L * 24 * 3600)
    )
    request.addOption("--cookies", file.absolutePath)
}

fun triggerBackgroundYtDlpUpdate(context: Context) {
    com.michelle.raouf.fetch_jet.core.network.AndroidDownloadNetworkMonitor.install(context)
    if (!com.michelle.raouf.fetch_jet.core.network.DownloadNetworkPolicy.allowsTransfer(
            com.michelle.raouf.fetch_jet.core.settings.BehaviorSettings.wifiOnlyDownloads.value,
            com.michelle.raouf.fetch_jet.core.network.AndroidDownloadNetworkMonitor.currentSnapshot()
        )
    ) return
    if (isUpdatingYtDlp.compareAndSet(false, true)) {
        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
            try {
                RuntimeManager.init(context)
                RuntimeManager.updateYTDL(context, RuntimeManager.UpdateChannel.STABLE)
            } catch (_: Exception) {
            } finally {
                isUpdatingYtDlp.set(false)
            }
        }
    }
}

internal fun ensureRuntimeInitialized(): Boolean {
    val context = PathResolver.appContext ?: return false
    return try {
        RuntimeManager.init(context)
        RuntimeManager.assertInit()
        true
    } catch (_: Exception) {
        false
    }
}

actual suspend fun resolvePlatformStream(url: String): String? = withContext(Dispatchers.IO) {
    if (!ensureRuntimeInitialized()) return@withContext null

    try {
        val request = YTDLRequest(url)
        request.addOption("-g")
        request.addOption("--no-warnings")
        PathResolver.appContext?.let { ctx ->
            FileUtil.getCookieFile(ctx) { cookiePath ->
                request.addOption("--cookies", cookiePath)
            }
        }

        val response = RuntimeManager.getInstance().execute(request)
        if (response.exitCode == 0 && response.out.isNotBlank()) {
            return@withContext response.out.lineSequence().firstOrNull { it.isNotBlank() }?.trim()
        }
    } catch (_: Exception) {
    }

    null
}

actual suspend fun inspectPlatformPlaylist(
    url: String,
    headers: Map<String, String>
): MediaPlaylist? =
    withContext(Dispatchers.IO) {
        val trimmedUrl = normalizePlaylistUrl(url)
        if (trimmedUrl.isEmpty() || !ensureRuntimeInitialized()) return@withContext null
        val context = PathResolver.appContext ?: return@withContext null
        val request = YTDLRequest(trimmedUrl)
        request.addOption("--flat-playlist")
        request.addOption("-J")
        request.addOption("--no-warnings")
        request.addOption("--yes-playlist")
        androidYtDlpHeaderArgs(headers, trimmedUrl).chunked(2)
            .forEach { (k, v) -> request.addOption(k, v) }
        addAndroidCookies(context, request, headers, trimmedUrl)
        val response = try {
            RuntimeManager.getInstance().execute(request)
        } catch (_: Exception) {
            null
        } ?: return@withContext null
        parsePlaylistJson(response.out)
    }

/** Last "ERROR:" line yt-dlp printed while inspecting, so the Add dialog can say why it failed. */
@Volatile
internal var lastYtDlpError: String? = null

actual fun lastMediaInspectionError(): String? = lastYtDlpError

internal fun ytDlpErrorLine(text: String?): String? = text?.lineSequence()
    ?.lastOrNull { it.contains("ERROR", ignoreCase = true) }
    ?.take(400)
    ?: text?.lineSequence()?.lastOrNull { it.isNotBlank() }?.take(400)

actual suspend fun runYtDlpJson(
    url: String,
    selector: String,
    headers: Map<String, String>
): String? =
    withContext(Dispatchers.IO) {
        val trimmedUrl = url.trim()
        if (trimmedUrl.isEmpty() || !ensureRuntimeInitialized()) return@withContext null
        val context = PathResolver.appContext ?: return@withContext null
        val request = YTDLRequest(trimmedUrl)
        request.addOption("-j")
        request.addOption("--no-warnings")
        request.addOption("--no-playlist")
        request.addOption("-f", selector)
        androidYtDlpHeaderArgs(headers, url).chunked(2).forEach { (k, v) -> request.addOption(k, v) }
        addAndroidCookies(context, request, headers, url)
        val response = try {
            RuntimeManager.getInstance().execute(request)
        } catch (e: Exception) {
            AppLog.d {
                "runYtDlpJson: yt-dlp failed: ${
                    e.message?.lineSequence()?.lastOrNull { it.isNotBlank() }
                }"
            }
            null
        }
        response?.out?.trim()?.takeIf { it.isNotBlank() }
    }
