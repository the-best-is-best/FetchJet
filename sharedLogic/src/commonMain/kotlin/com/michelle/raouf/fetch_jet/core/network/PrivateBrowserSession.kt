package com.michelle.raouf.fetch_jet.core.network

import com.michelle.raouf.fetch_jet.domain.model.EngineType
import com.michelle.raouf.fetch_jet.feature.http_downloader.googleDriveFileId
import com.michelle.raouf.fetch_jet.feature.queue_manager.DetectLinkTypeUseCase
import io.ktor.http.Url

private const val NO_RETURN_PAGE = ""

class PrivateAttachment internal constructor(internal val source: String, val url: String)

class PrivateBrowserSession(private val settings: BrowserSettings) {
    private var closed = false
    private var candidate: PrivateAttachment? = null
    private var review: PrivateAttachment? = null

    fun permits(url: String): Boolean = !closed && url.startsWith("https://", ignoreCase = true) &&
        desktopOrigin(url) != null && url.none { it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }

    fun resolve(typed: String): String? = if (closed) null else settings.resolve(typed)?.takeIf(::permits)

    fun cancel() {
        candidate = null
        review = null
    }

    fun close() {
        closed = true
        cancel()
    }

    fun navigate(source: String, target: String, tappedGet: Boolean) {
        cancel()
        if (!tappedGet || !settings.reviewAttachments || !permits(source) || !permits(target) ||
            desktopOrigin(source) != desktopOrigin(target) || source == target || !eligible(target)) return
        candidate = PrivateAttachment(source, target)
    }

    fun attachment(source: String, target: String): PrivateAttachment? {
        val current = candidate
        cancel()
        if (current == null || current.source != source || current.url != target || !eligible(target)) return null
        review = current
        return current
    }

    fun confirm(item: PrivateAttachment, liveUrl: String): Boolean {
        if (item !== review) return false
        cancel()
        if (closed || liveUrl != item.source || !eligible(item.url)) return false
        val send = ExternalDownloadBridge.onExternalRequest ?: return false
        close()
        send(ExternalDownloadRequest(url = item.url, review = true, browserPage = NO_RETURN_PAGE))
        return true
    }

    private fun eligible(target: String): Boolean {
        if (target.length > 2048 || target.any { it in "?#%;=" || it.code !in 33..126 }) return false
        if (BrowserRecapture.active() != null || BrowserRecapture.blocksUnboundRequest(target)) return false
        val path = target.substringAfter("://").substringAfter('/', "")
        if (!filePath.matches(path) || path.split('/').any { it == "." || it == ".." }) return false
        val host = Url(target).host
        return NetworkSettings.loginFor(host) == null && NetworkSettings.cookieFor(host) == null &&
            googleDriveFileId(target) == null && DetectLinkTypeUseCase()(target) == EngineType.HTTP_DIRECT
    }

    private val filePath = Regex("""(?:[a-zA-Z0-9_.-]+/)*[a-zA-Z0-9_-][a-zA-Z0-9_.-]*\.(?:pdf|zip|7z|mp4|mp3|webm|ogg|wav|flac|m4a|mov|mkv)""", RegexOption.IGNORE_CASE)
}
