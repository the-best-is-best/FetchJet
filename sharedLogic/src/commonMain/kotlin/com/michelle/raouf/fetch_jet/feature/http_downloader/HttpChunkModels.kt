package com.michelle.raouf.fetch_jet.feature.http_downloader

import io.ktor.http.Url
import io.ktor.http.encodedPath
import okio.ByteString.Companion.encodeUtf8

internal class ServerBusyException(message: String, val retryAfterMs: Long? = null) : Exception(message)

internal data class ResolvedHttpMetadata(
    val finalUrl: String,
    val statusCode: Int,
    val statusDescription: String,
    val contentType: String,
    val contentLength: Long,
    val acceptRanges: Boolean,
    val contentDisposition: String?,
    val etag: String = "",
    val lastModified: String = "",
    val pageText: String = "",
    val pageHead: String = "",
    val serverChecksum: ServerChecksum? = null,
    /** Where the answer really came from: the client follows redirects on its own. */
    val answeredBy: String = finalUrl
) {
    val identity: FileIdentity get() = FileIdentity(etag, lastModified, contentLength, httpResourceKey(answeredBy))
}

private val volatileUrlCredentials = setOf(
    "signature", "sig", "policy", "key-pair-id", "expires", "exp", "token", "auth",
    "hdnts", "hdnea", "x-amz-signature", "x-amz-credential", "x-amz-date", "x-amz-security-token", "x-amz-expires",
    "x-goog-signature", "x-goog-credential", "x-goog-date", "x-goog-expires"
)

internal fun stableHttpQuery(value: String, includeShortCdnKeys: Boolean = false): String {
    val base = value.substringBefore('#')
    val qIdx = base.indexOf('?')
    if (qIdx < 0) return ""
    val kept = base.substring(qIdx + 1).split('&').filter { part ->
        val key = part.substringBefore('=').lowercase()
        key !in volatileUrlCredentials && !(includeShortCdnKeys && key in setOf("st", "e", "h"))
    }
    return if (kept.isEmpty()) "" else "?${kept.joinToString("&")}"
}

internal fun httpResourceKey(value: String): String {
    val url = runCatching { Url(value) }.getOrNull() ?: return ""
    return "${url.protocol.name}://${url.host}:${url.port}${url.encodedPath}${stableHttpQuery(value)}".encodeUtf8().sha256().hex()
}

/** What tells one version of a file on a server from another. */
internal class FileIdentity(val etag: String, val lastModified: String, val size: Long, val resource: String = "") {
    val strongETag: String? get() = etag.takeIf { it.length >= 2 && it.first() == '"' && it.last() == '"' }

    fun canResume(other: FileIdentity): Boolean =
        size > 0 && size == other.size && strongETag != null && strongETag == other.strongETag &&
            (resource.isEmpty() || other.resource.isEmpty() || resource == other.resource)

    /** The value for an If-Range header: a strong ETag, else Last-Modified (a weak ETag never matches). */
    val ifRange: String get() = etag.takeIf { it.isNotEmpty() && !it.startsWith("W/", ignoreCase = true) } ?: lastModified

    /** Size first, then Last-Modified, then the ETag (servers behind a load balancer may give every node its own ETag). */
    fun sameAs(other: FileIdentity): Boolean {
        if (size > 0 && other.size > 0 && size != other.size) return false
        if (lastModified.isNotEmpty() && other.lastModified.isNotEmpty()) return lastModified == other.lastModified
        if (etag.isNotEmpty() && other.etag.isNotEmpty()) return etag == other.etag
        return true
    }

    fun encode(): String = "$etag\n$lastModified\n$size\n$resource"

    companion object {
        fun decode(text: String): FileIdentity? {
            val lines = text.lines()
            if (lines.size < 3) return null
            return FileIdentity(lines[0].trim(), lines[1].trim(), lines[2].trim().toLongOrNull() ?: -1L, lines.getOrNull(3).orEmpty())
        }
    }
}

internal class IfRangeState(@kotlin.concurrent.Volatile var value: String)
