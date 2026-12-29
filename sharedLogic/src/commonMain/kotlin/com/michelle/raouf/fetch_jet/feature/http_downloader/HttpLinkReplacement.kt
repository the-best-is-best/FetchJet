package com.michelle.raouf.fetch_jet.feature.http_downloader

import com.michelle.raouf.fetch_jet.core.filesystem.AppFileSystem
import com.michelle.raouf.fetch_jet.domain.model.DownloadErrorAction
import com.michelle.raouf.fetch_jet.domain.model.DownloadErrorClassifier
import com.michelle.raouf.fetch_jet.domain.model.DownloadStatus
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.EngineType
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.request
import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import io.ktor.http.hostWithPort
import okio.Path.Companion.toPath

fun DownloadTask.canReplaceHttpLink(): Boolean =
    !isModelTransfer && engineType == EngineType.HTTP_DIRECT &&
        (status == DownloadStatus.PAUSED || status == DownloadStatus.ERROR) && url.isPlainHttpUrl()

internal fun DownloadTask.needsLinkRefresh(): Boolean =
    DownloadErrorClassifier.classify(this)?.action == DownloadErrorAction.REFRESH_LINK

fun DownloadTask.replacementSourcePage(): String? =
    (requestHeaders.entries.firstOrNull { it.key.equals("Referer", true) }?.value ?: sourceUrl)
        ?.takeIf { it != url && it.isPlainHttpUrl() }

fun DownloadTask.recapturePage(): String =
    replacementSourcePage() ?: Url(url).let { "${it.protocol.name}://${it.hostWithPort}/" }

fun DownloadTask.credentialOrigin(): String =
    url.takeIf { it.isPlainHttpUrl() }?.let { address ->
        Url(address).let { "${it.protocol.name}://${it.hostWithPort}" }
    }.orEmpty()

internal fun String.isPlainHttpUrl(): Boolean {
    if (length > 8192 || any { it.isWhitespace() || it.isISOControl() } ||
        !(startsWith("https://", true) || startsWith("http://", true))) return false
    val parsed = runCatching { Url(this) }.getOrNull() ?: return false
    return parsed.host.isNotBlank() && parsed.user == null
}

internal data class HttpLinkReplacement(
    val original: DownloadTask,
    val url: String,
    val size: Long,
    val keepParts: Boolean,
)

internal suspend fun HttpChunkDownloader.probeLinkReplacement(task: DownloadTask, url: String): HttpLinkReplacement? {
    if (!task.canReplaceHttpLink() || !url.isPlainHttpUrl() || url == task.url) return null
    val metadata = resolveFinalUrlAndMetadata(url)
    if (metadata.statusCode != 200 ||
        metadata.contentType.contains("text/html") || !metadata.answeredBy.isPlainHttpUrl()) return null

    val candidate = metadata.identity
    val keepParts = if (candidate.strongETag != null && candidate.resource.isNotEmpty() && task.fileName.isNotBlank() &&
        !task.restartHttpFromZero) {
        val name = pathResolver.sanitizeFileName(task.fileName)
        val sidecar = "${pathResolver.getDownloadTempDirectory(task.id, task.destinationPath)}/task_${task.id}/$name.identity".toPath()
        val previous = runCatching {
            AppFileSystem.read(sidecar) { FileIdentity.decode(readUtf8()) }
        }.getOrNull()
        previous != null && previous.resource == candidate.resource && previous.canResume(candidate) &&
            client.prepareGet(metadata.answeredBy) {
                applyDownloadHeaders(metadata.answeredBy, emptyMap())
                header(HttpHeaders.Range, "bytes=0-0")
                header(HttpHeaders.IfRange, candidate.strongETag)
            }.execute { response ->
                response.status.value == 206 &&
                    response.headers[HttpHeaders.ContentRange]?.trim()?.equals("bytes 0-0/${candidate.size}", true) == true &&
                    response.headers[HttpHeaders.ETag]?.trim() == candidate.strongETag &&
                    httpResourceKey(response.request.url.toString()) == candidate.resource
            }
    } else false
    return HttpLinkReplacement(task, url, candidate.size.coerceAtLeast(0), keepParts)
}
