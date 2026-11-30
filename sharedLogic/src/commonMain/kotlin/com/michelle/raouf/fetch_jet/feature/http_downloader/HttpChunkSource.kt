package com.michelle.raouf.fetch_jet.feature.http_downloader

import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import kotlin.coroutines.cancellation.CancellationException

private val DEAD_LINK_STATUSES = setOf(401, 403, 404, 410)

private fun ResolvedHttpMetadata.isFile(): Boolean =
    statusCode in 200..299 && !contentType.contains("text/html", ignoreCase = true)

internal suspend fun HttpChunkDownloader.fromOriginalLink(
    task: DownloadTask,
    answer: ResolvedHttpMetadata
): ResolvedHttpMetadata {
    val source = task.sourceUrl ?: return answer
    if (answer.isFile() || (answer.statusCode !in DEAD_LINK_STATUSES && answer.statusCode !in 200..299)) return answer
    val headers = buildMap {
        task.requestHeaders.forEach { (name, value) ->
            if (name.equals("Referer", true) || name.equals("User-Agent", true)) put(name, value)
        }
        task.sourceCookie?.let { put("Cookie", it) }
    }
    val again = try {
        resolveFinalUrlAndMetadata(source, headers)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        return answer
    }
    val sameSize = task.totalBytes <= 0L || again.contentLength == task.totalBytes
    return if (again.isFile() && sameSize) again.copy(finalUrl = again.answeredBy) else answer
}
