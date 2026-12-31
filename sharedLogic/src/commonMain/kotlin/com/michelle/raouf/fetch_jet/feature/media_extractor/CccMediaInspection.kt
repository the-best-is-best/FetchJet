package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.core.network.NetworkClient
import com.michelle.raouf.fetch_jet.core.network.NetworkSettings
import com.michelle.raouf.fetch_jet.domain.model.DownloadTask
import com.michelle.raouf.fetch_jet.domain.model.MediaQualityEntry
import com.michelle.raouf.fetch_jet.domain.model.withQualityTag
import fetchjet.MediaCcc
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import okio.ByteString.Companion.encodeUtf8

// Only public event pages are eligible. No arbitrary query parameters (e.g. access tokens).
private val publicPage = Regex("""https://media\.ccc\.de/v/[A-Za-z0-9_-]{1,180}/?(?:[?#]t=\d{1,10})?""")
private val publicRecording = Regex("""https://cdn\.media\.ccc\.de/[A-Za-z0-9_./%+-]+\.(mp4|webm|mp3|opus|ogg)""")
private const val FORMAT_PREFIX = "ccc-recording-"
private const val METADATA_LIMIT = 2 * 1024 * 1024

fun isPublicCccEvent(url: String): Boolean = publicPage.matches(url.trim())

internal fun useCccPrimary(url: String, headers: Map<String, String>): Boolean =
    headers.isEmpty() && isPublicCccEvent(url)

// Distinct stable identities for same-height MP4/WebM and every audio/language recording.
// They are internal FetchJet identifiers, never passed to yt-dlp.
internal fun cccRecordingId(url: String): String = FORMAT_PREFIX + url.encodeUtf8().sha256().hex().take(32)

internal fun isCccRecordingId(id: String?): Boolean = id?.startsWith(FORMAT_PREFIX) == true

internal fun cccDirectRecording(task: DownloadTask): ResolvedMedia? {
    if (!isCccRecordingId(task.formatId) || !isPublicCccEvent(task.originalUrl.orEmpty()) ||
        task.formatId != cccRecordingId(task.url) || !publicRecording.matches(task.url) ||
        task.requestHeaders.isNotEmpty() || task.pairedAudioUrl != null) return null
    val ext = task.url.substringAfterLast('.')
    return ResolvedMedia(
        title = null,
        streams = listOf(ResolvedStream(
            url = task.url, ext = ext, size = -1L, sizeExact = false,
            hasVideo = ext == "mp4" || ext == "webm",
            hasAudio = true, headers = emptyMap()
        )),
        durationSeconds = 0L
    )
}

internal sealed interface CccMetadata {
    data class Body(val json: String) : CccMetadata
    data object Retry : CccMetadata
    data object Refused : CccMetadata
}

internal class CccAccessRefused : Exception("The public media.ccc.de event is unavailable or access was refused.")
internal class CccRecordingUnavailable : Exception("The selected media.ccc.de recording is unavailable. Inspect the link again.")

// No site cookie/login plugins and no redirects. The public API request is HTTPS only;
// the regular app proxy still applies.
private val cccClient = NetworkClient {
    HttpClient {
        followRedirects = false
        expectSuccess = false
        engine { proxy = NetworkSettings.ktorProxy() }
        install(HttpTimeout) {
            requestTimeoutMillis = 12000
            connectTimeoutMillis = 5000
            socketTimeoutMillis = 8000
        }
    }
}

internal fun cccHttpFailure(status: Int): CccMetadata =
    if (status == 408 || status in 500..599 && status != 511) CccMetadata.Retry else CccMetadata.Refused

internal suspend fun fetchCccMetadata(endpoint: String): CccMetadata = try {
    cccClient.current.prepareGet(endpoint) {
        header(HttpHeaders.Accept, "application/json")
        header(HttpHeaders.AcceptEncoding, "identity")
    }.execute { response ->
        if (response.status.value != 200) return@execute cccHttpFailure(response.status.value)
        val mime = response.headers[HttpHeaders.ContentType]?.substringBefore(';')?.trim()
        if (mime != "application/json" && mime?.endsWith("+json") != true) return@execute CccMetadata.Refused
        if ((response.headers[HttpHeaders.ContentLength]?.toLongOrNull() ?: 0L) > METADATA_LIMIT)
            return@execute CccMetadata.Retry
        val channel = response.bodyAsChannel()
        val data = ByteArray(METADATA_LIMIT + 1)
        var offset = 0
        while (offset < data.size) {
            val count = channel.readAvailable(data, offset, data.size - offset)
            if (count < 0) break
            offset += count
        }
        if (offset > METADATA_LIMIT) CccMetadata.Retry
        else CccMetadata.Body(data.decodeToString(0, offset, throwOnInvalidSequence = true))
    }
} catch (e: CancellationException) {
    throw e
} catch (_: HttpRequestTimeoutException) {
    CccMetadata.Retry
} catch (_: ConnectTimeoutException) {
    CccMetadata.Retry
} catch (_: SocketTimeoutException) {
    CccMetadata.Retry
}
// Unknown transport failures (including TLS errors) propagate; never retry via a
// different extractor that may have different trust/authorization settings.

private val cccExtByMime = mapOf(
    "video/mp4" to "mp4", "video/webm" to "webm", "audio/mpeg" to "mp3",
    "audio/opus" to "opus", "audio/ogg" to "ogg"
)

internal fun cccQualities(url: String, json: String): List<MediaQualityEntry> {
    val root = Json.parseToJsonElement(json).jsonObject
    val slug = MediaCcc.endpoint(url)?.substringAfterLast('/')
    val actual = (root["slug"] as? JsonPrimitive)?.contentOrNull
    // A denied/mismatched response is not a technical failure to work around.
    if (actual != null && slug != actual || "error" in root || "errors" in root)
        throw CccAccessRefused()
    val duration = (root["duration"] as? JsonPrimitive)?.longOrNull
        ?: (root["length"] as? JsonPrimitive)?.longOrNull ?: 0L
    val event = MediaCcc.parse(url, json)
    // Do not silently hide a supported advertised recording whose fields cannot be
    // mapped (including a requested language or one of two containers at the same height).
    val advertised = root.getValue("recordings").jsonArray.mapNotNull { it as? JsonObject }
        .filter { row -> (row["mime_type"] as? JsonPrimitive)?.contentOrNull in cccExtByMime }
    val usable = event.recordings.mapNotNull { rec ->
        val ext = cccExtByMime[rec.mimeType] ?: return@mapNotNull null
        if (!publicRecording.matches(rec.url) || !rec.url.endsWith(".$ext")) return@mapNotNull null
        val label = rec.height?.let { withQualityTag(it.toString() + "p") } ?: "Audio"
        val language = rec.language?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,20}")) }
        MediaQualityEntry(
            index = 0,
            qualityLabel = listOfNotNull(label, ext.uppercase(), language).joinToString(" · "),
            directUrl = rec.url, format = ext, size = -1L,
            formatId = cccRecordingId(rec.url), originalUrl = url,
            videoTitle = event.title, durationSeconds = duration.coerceAtLeast(0L)
        ) to (rec.height ?: 0)
    }
    val represented = usable.map { it.first.directUrl }.toSet()
    if (usable.size != represented.size || advertised.any { row ->
            val address = (row["recording_url"] as? JsonPrimitive)?.contentOrNull
            val mime = (row["mime_type"] as? JsonPrimitive)?.contentOrNull
            val height = (row["height"] as? JsonPrimitive)?.intOrNull
            address !in represented || (mime?.startsWith("video/") == true && (height == null || height <= 0))
        }) return emptyList()
    return usable.sortedByDescending { it.second }
        .mapIndexed { i, (entry, _) -> entry.copy(index = i, isSelected = i == 0) }
}

/** A single primary attempt and at most one existing platform pipeline invocation.
 * A null result means the caller must retain its existing non-CCC flow. */
internal suspend fun inspectCccOrFallback(
    url: String,
    headers: Map<String, String>,
    fetch: suspend (String) -> CccMetadata,
    fallback: suspend () -> List<MediaQualityEntry>
): List<MediaQualityEntry>? {
    if (!useCccPrimary(url, headers)) return null
    val endpoint = requireNotNull(MediaCcc.endpoint(url.trim()))
    val metadata = fetch(endpoint)
    val result = when (metadata) {
        CccMetadata.Refused -> throw CccAccessRefused()
        CccMetadata.Retry -> emptyList()
        is CccMetadata.Body -> try { cccQualities(url.trim(), metadata.json) }
        catch (e: CccAccessRefused) { throw e }
        catch (e: CancellationException) { throw e }
        catch (_: IllegalArgumentException) { emptyList() }
        catch (_: NoSuchElementException) { emptyList() }
    }
    return result.takeIf { it.isNotEmpty() } ?: fallback()
}
