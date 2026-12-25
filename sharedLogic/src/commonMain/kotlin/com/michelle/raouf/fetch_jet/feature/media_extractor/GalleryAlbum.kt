package com.michelle.raouf.fetch_jet.feature.media_extractor

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

enum class GalleryCoverage { COMPLETE, PARTIAL, UNVERIFIED }

data class GalleryAlbumCoverage(
    val sourceId: String,
    val expected: Int?,
    val status: GalleryCoverage,
    val provider: String = "gallery-dl",
)

internal data class GalleryAlbumSource(val url: String, val id: String)

internal data class GalleryToolOutput(
    val stdout: String,
    val stderr: String,
    val exitCode: Int,
    val timedOut: Boolean = false,
    val overflow: Boolean = false,
)

private val flickrAlbum = Regex(
    """^https://(?:www\.)?flickr\.com/photos/([a-z0-9_.@-]{1,128})/albums/(\d{1,30})/?(?:\?[^#\s]*)?(?:#\S*)?$""",
    RegexOption.IGNORE_CASE,
)
private val flickrImage = Regex(
    """^https://(?:live|farm\d+)\.staticflickr\.com/\d+/(\d+)(_[a-z0-9_-]{1,160}\.(jpg|jpeg|png|webp|gif|tiff))(?:\?[^#\s]*)?$""",
    RegexOption.IGNORE_CASE,
)
private const val MAX_GALLERY_JSON = 2 * 1024 * 1024
private const val MAX_GALLERY_FILES = 500
private val skippedGalleryItem = Regex("""\b(?:warning|skip(?:ping|ped)?|error|failed|incomplete)\b""", RegexOption.IGNORE_CASE)

internal fun galleryAlbumSource(url: String): GalleryAlbumSource? {
    val match = flickrAlbum.matchEntire(url.trim()) ?: return null
    val owner = match.groupValues[1]
    val id = match.groupValues[2]
    return GalleryAlbumSource("https://www.flickr.com/photos/$owner/albums/$id/", id)
}

private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull
private fun JsonObject.count(key: String): Int? =
    text(key)?.takeIf { it.matches(Regex("""\d{1,7}""")) }?.toIntOrNull()

internal fun parseGalleryAlbum(source: GalleryAlbumSource, output: GalleryToolOutput): MediaPlaylist? {
    if (output.overflow || output.stdout.length > MAX_GALLERY_JSON || output.stderr.length > MAX_GALLERY_JSON) return null
    val rows = try { Json.parseToJsonElement(output.stdout) as? JsonArray } catch (_: Exception) { null } ?: return null
    if (rows.size > 2 * MAX_GALLERY_FILES + 100) return null
    val entries = LinkedHashMap<String, PlaylistEntry>()
    val dimensions = mutableMapOf<String, Long>()
    var title = ""
    var expected: Int? = null
    var missingExpected = false
    var partial = output.exitCode != 0 || output.timedOut || skippedGalleryItem.containsMatchIn(output.stderr)
    for (raw in rows) {
        val row = raw as? JsonArray
        if (row == null) { partial = true; continue }
        val type = (row.getOrNull(0) as? JsonPrimitive)?.contentOrNull
        if (type == "2") continue
        if (type != "3" || row.size != 3) { partial = true; continue }
        val url = (row[1] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val meta = row[2] as? JsonObject
        val album = meta?.get("album") as? JsonObject
        if (meta == null || album == null || meta.text("category") != "flickr" ||
            meta.text("subcategory") != "album" || album.text("id") != source.id
        ) { partial = true; continue }
        val count = album.count("count_photos")
        if (count == null) missingExpected = true
        else if (expected == null) expected = count
        else if (expected != count) partial = true
        if ((album.count("count_videos") ?: 0) > 0) partial = true
        if (title.isEmpty()) title = album.text("title").orEmpty().replace(Regex("""[\s\p{C}]+"""), " ").trim().take(100)
        if (meta.text("media") != "photo" || url.length > 8192) { partial = true; continue }
        val image = flickrImage.matchEntire(url)
        val id = meta.text("id")
        if (image == null || id == null || id != image.groupValues[1] ||
            !image.groupValues[3].equals(meta.text("extension"), ignoreCase = true)
        ) { partial = true; continue }
        val width = meta.count("width") ?: 0
        val height = meta.count("height") ?: 0
        val pixels = width.toLong() * height
        if (width <= 0 || height <= 0) partial = true
        if (id in entries && (dimensions[id] ?: 0) >= pixels) continue
        if (id !in entries && entries.size == MAX_GALLERY_FILES) { partial = true; continue }
        val name = url.substringBefore('?').substringAfterLast('/')
        entries[id] = PlaylistEntry(entries[id]?.index ?: entries.size, name, url, isSelected = false,
            fileName = name, imageWidth = width, imageHeight = height)
        dimensions[id] = pixels
    }
    if (entries.isEmpty()) return null
    val cleanTitle = title.ifBlank { "Flickr-" + source.id }
    val folder = cleanTitle.replace(Regex("""[\\/:*?"<>|]"""), "_").trim().trimEnd('.').take(80).ifBlank { "Flickr" } + "-"+source.id
    val coverage = when {
        partial || expected != null && (missingExpected || expected != entries.size) -> GalleryCoverage.PARTIAL
        expected == null -> GalleryCoverage.UNVERIFIED
        else -> GalleryCoverage.COMPLETE
    }
    return MediaPlaylist(cleanTitle, entries.values.toList(), fromBrowser = true, folderName = folder,
        photoPost = true, imageAlbumCoverage = GalleryAlbumCoverage(source.id, expected, coverage))
}

internal suspend fun routeImageAlbum(
    url: String,
    external: suspend (GalleryAlbumSource) -> MediaPlaylist?,
    legacy: suspend () -> MediaPlaylist?,
): MediaPlaylist? {
    val source = galleryAlbumSource(url) ?: return legacy()
    val candidate = try { external(source) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    val valid = candidate?.takeIf { it.photoPost && it.imageAlbumCoverage?.sourceId == source.id }
    if (valid?.imageAlbumCoverage?.status == GalleryCoverage.COMPLETE) return valid
    val fallback = try {
        if (valid != null) withTimeoutOrNull(25_000L) { legacy() } else legacy()
    } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    val attributed = fallback?.takeIf { it.photoPost && it.imageAlbumCoverage?.sourceId == source.id }
    if (valid == null) return attributed
    return attributed?.takeIf { it.imageAlbumCoverage?.status == GalleryCoverage.COMPLETE } ?: valid
}

internal expect suspend fun inspectExternalGalleryAlbum(source: GalleryAlbumSource): MediaPlaylist?
