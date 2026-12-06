package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.core.util.MiniJson
import com.michelle.raouf.fetch_jet.core.util.getArray
import com.michelle.raouf.fetch_jet.core.util.getString
import com.michelle.raouf.fetch_jet.core.network.useNetworkSettings
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import io.ktor.http.encodedPath

const val FETCHJET_REDDIT_POST_PLUGIN_PY =
    """import json
from urllib.parse import urlsplit

from yt_dlp.extractor.reddit import RedditIE
from yt_dlp.utils import ExtractorError, determine_ext, unescapeHTML, url_or_none
from yt_dlp.utils.traversal import traverse_obj

_original_download_json = RedditIE._download_json
_original_extract = RedditIE._real_extract
_image_exts = {'jpg', 'jpeg', 'png', 'webp', 'gif', 'avif'}


def _signed_in_json(self, url, args, kwargs):
    # www.reddit.com answers yt-dlp with a block page; the signed-in API host accepts the web token
    token = traverse_obj(self._get_cookies('https://www.reddit.com/'), ('token_v2', 'value', {str}))
    if not token or not self._is_logged_in:
        return None
    path = urlsplit(url).path
    try:
        return _original_download_json(
            self, 'https://oauth.reddit.com' + path, args[0] if args else None,
            note='Retrying with the signed-in token', fatal=False, expected_status=403,
            headers={'Authorization': 'Bearer ' + token}, query={'raw_json': '1'})
    except ExtractorError:
        return None


def _download_json(self, url, *args, **kwargs):
    try:
        result = _original_download_json(self, url, *args, **kwargs)
    except ExtractorError as error:
        if not (isinstance(url, str) and urlsplit(url).path.endswith('/.json')
                and isinstance(error.cause, json.JSONDecodeError)):
            raise
        result = _signed_in_json(self, url, args, kwargs)
        if not isinstance(result, list):
            raise
    if isinstance(url, str) and urlsplit(url).path.endswith('/.json'):
        self._fetchjet_post = traverse_obj(result, (0, 'data', 'children', 0, 'data', {dict}))
    return result


def _picture(url, trusted_host=False):
    link = url_or_none(unescapeHTML(url)) if isinstance(url, str) else None
    if not link or not link.startswith('https://'):
        return None
    if trusted_host and urlsplit(link).hostname not in {'i.redd.it', 'preview.redd.it', 'i.redditmedia.com'}:
        return None
    ext = determine_ext(link)
    return (link, ext) if ext in _image_exts else None


def _image_playlist(self):
    post = self._fetchjet_post or {}
    if (post.get('is_video') or traverse_obj(post, (('media', 'secure_media'), 'reddit_video'))
            or post.get('post_hint') in ('hosted:video', 'rich:video')):
        return None
    if post.get('is_gallery'):
        media = post.get('media_metadata') or {}
        ids = traverse_obj(post, ('gallery_data', 'items', ..., 'media_id', {str}))
        pictures = []
        for media_id in ids:
            item = media.get(media_id) or {}
            if item.get('e') in ('Image', 'AnimatedImage'):
                pictures.append(_picture(traverse_obj(item, ('s', ('gif', 'u'), {str}), get_all=False), True))
    else:
        url = post.get('url_overridden_by_dest') or post.get('url')
        pictures = [_picture(url, trusted_host=post.get('post_hint') != 'image')]

    entries = [
        {'_type': 'url', 'url': link, 'title': str(number), 'fetchjet_ext': ext}
        for number, (link, ext) in enumerate(filter(None, pictures), 1)
    ]
    if not entries:
        return None
    post_id = post.get('id')
    return self.playlist_result(entries, post_id, post.get('title') or ('reddit-' + str(post_id)),
                                fetchjet_photo_post=True)


def _real_extract(self, url):
    self._fetchjet_post = None
    try:
        result = _original_extract(self, url)
    except ExtractorError:
        pictures = _image_playlist(self)
        if pictures is None:
            raise
        return pictures
    return _image_playlist(self) or result


RedditIE._download_json = _download_json
RedditIE._real_extract = _real_extract
"""

private val REDDIT_POST_ORIGIN = Regex(
    """^https?://(?:(?:www|old|new|m|np)\.)?reddit\.com(?=/(?:(?:(?:r|u|user)/[^/?#]+/)?comments|(?:r|u|user)/[^/?#]+/s)/)""",
    RegexOption.IGNORE_CASE
)
private val REDDIT_GALLERY_OR_SHORT_LINK = Regex(
    """^https?://(?:(?:(?:www|old|new|m|np)\.)?reddit\.com/gallery|redd\.it)/([a-z0-9]+)(?:[/?#].*)?$""",
    RegexOption.IGNORE_CASE
)
private val REDDIT_SHARE_PATH = Regex("""^/(?:r|u|user)/[^/]+/s/[\w-]+/?$""", RegexOption.IGNORE_CASE)
private val REDDIT_PROFILE_POST_ALIAS = Regex("""^https://www\.reddit\.com/u/(?=[^/?#]+/comments/)""", RegexOption.IGNORE_CASE)

internal fun isRedditShareUrl(url: String): Boolean =
    isRedditSessionOrigin(url) && runCatching {
        REDDIT_SHARE_PATH.matches(Url(url).encodedPath)
    }.getOrDefault(false)

internal fun canonicalRedditShareTarget(url: String): String? =
    redditPostUrl(url)?.takeUnless(::isRedditShareUrl)

internal fun redditPostUrl(url: String): String? {
    val link = url.trim()
    if (REDDIT_POST_ORIGIN.containsMatchIn(link)) {
        return link.replaceFirst(REDDIT_POST_ORIGIN, "https://www.reddit.com")
            .replaceFirst(REDDIT_PROFILE_POST_ALIAS, "https://www.reddit.com/user/")
    }
    val id = REDDIT_GALLERY_OR_SHORT_LINK.matchEntire(link)?.groupValues?.get(1) ?: return null
    return "https://www.reddit.com/comments/$id/"
}

private val REDDIT_POST_ID = Regex("""/comments/([a-z0-9]+)(?:/|$)""", RegexOption.IGNORE_CASE)

internal fun redditPostId(url: String): String? =
    canonicalRedditShareTarget(url)?.let { REDDIT_POST_ID.find(Url(it).encodedPath)?.groupValues?.get(1) }

internal fun redditBrowserPlaylist(postId: String, json: String): MediaPlaylist? {
    @Suppress("UNCHECKED_CAST")
    val data = runCatching { MiniJson.parse(json) as? Map<String, Any?> }.getOrNull() ?: return null
    if (data.getString("id") != postId) return null
    val title = data.getString("title")?.trim()?.take(100)?.takeIf { it.isNotEmpty() } ?: "reddit-$postId"
    val urls = data.getArray("urls").orEmpty().filterIsInstance<String>().distinct().mapNotNull { link ->
        val parsed = runCatching { Url(link) }.getOrNull() ?: return@mapNotNull null
        if (!link.startsWith("https://", ignoreCase = true) || parsed.port != 443) return@mapNotNull null
        Triple(link, parsed.host.lowercase(), parsed.encodedPath.substringAfterLast('.').lowercase())
    }
    if (data.getString("kind") == "video") {
        val video = urls.firstOrNull { (_, host, ext) -> host == "v.redd.it" && ext == "m3u8" } ?: return null
        return MediaPlaylist(title, listOf(PlaylistEntry(0, title, video.first)), fromBrowser = true)
    }
    if (data.getString("kind") != "image") return null
    val images = urls.filter { (_, host, ext) ->
        host in setOf("i.redd.it", "preview.redd.it", "i.redditmedia.com") &&
            ext in setOf("jpg", "jpeg", "png", "webp", "gif", "avif")
    }.map { (link, _, ext) -> mapOf("url" to link, "fetchjet_ext" to ext) }
    return photoPostPlaylist(mapOf("id" to postId, "title" to title), images)
}

private fun Any?.asMap(): Map<String, Any?>? =
    (this as? Map<*, *>)?.entries?.associate { it.key.toString() to it.value }

private val REDDIT_IMAGE_TYPES = mapOf(
    "image/jpg" to "jpg", "image/jpeg" to "jpg", "image/png" to "png",
    "image/gif" to "gif", "image/webp" to "webp", "image/avif" to "avif"
)

/** A photo list or the HLS stream of a Reddit post, from the post data Reddit's API returns. */
internal fun redditApiPlaylist(postId: String, json: String): MediaPlaylist? {
    val listing = runCatching { MiniJson.parse(json) as? List<*> }.getOrNull() ?: return null
    val children = listing.firstOrNull().asMap()?.get("data").asMap()?.getArray("children") ?: return null
    val post = children.firstOrNull().asMap()?.get("data").asMap() ?: return null
    if (post.getString("id") != postId) return null
    val title = post.getString("title")?.trim()?.take(100)?.takeIf { it.isNotEmpty() } ?: "reddit-$postId"

    val video = (post["secure_media"].asMap() ?: post["media"].asMap())?.get("reddit_video").asMap()
    val hls = video?.getString("hls_url")?.replace("&amp;", "&")
    if (hls != null && hls.startsWith("https://v.redd.it/")) {
        return MediaPlaylist(title, listOf(PlaylistEntry(0, title, hls)), fromBrowser = true)
    }

    val pictures = if (post["is_gallery"] == true) {
        val metadata = post["media_metadata"].asMap().orEmpty()
        post["gallery_data"].asMap()?.getArray("items").orEmpty().mapNotNull { item ->
            val id = item.asMap()?.getString("media_id") ?: return@mapNotNull null
            val file = metadata[id].asMap() ?: return@mapNotNull null
            val kind = file.getString("e")
            val ext = REDDIT_IMAGE_TYPES[file.getString("m")]
            if ((kind != "Image" && kind != "AnimatedImage") || ext == null || !id.all { it.isLetterOrDigit() }) {
                return@mapNotNull null
            }
            mapOf("url" to "https://i.redd.it/$id.$ext", "fetchjet_ext" to ext)
        }
    } else {
        val link = (post.getString("url_overridden_by_dest") ?: post.getString("url"))?.replace("&amp;", "&")
        val parsed = link?.let { runCatching { Url(it) }.getOrNull() }
        val ext = parsed?.encodedPath?.substringAfterLast('.', "")?.lowercase()
        if (parsed != null && parsed.host == "i.redd.it" && link.startsWith("https://") &&
            ext in setOf("jpg", "jpeg", "png", "webp", "gif", "avif")
        ) listOf(mapOf("url" to link, "fetchjet_ext" to ext)) else emptyList()
    }
    return photoPostPlaylist(mapOf("id" to postId, "title" to title), pictures)
}

/**
 * Reads a Reddit post with the saved sign-in. Reddit answers yt-dlp on www.reddit.com with a block
 * page, but its API host accepts the signed-in web token, so this works the same on every platform.
 */
internal suspend fun inspectRedditPostWithSession(url: String): MediaPlaylist? {
    val token = redditSessionCookie(emptyMap(), url)?.split(';')?.map { it.trim() }
        ?.firstOrNull { it.startsWith("token_v2=") }?.substringAfter('=')?.takeIf { it.isNotBlank() }
        ?: return null
    val browserAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    val client = HttpClient {
        install(HttpTimeout) {
            requestTimeoutMillis = 20_000L
            connectTimeoutMillis = 15_000L
            socketTimeoutMillis = 20_000L
        }
        useNetworkSettings()
    }
    return try {
        val postId = redditPostId(url) ?: redditShareTargetId(client, url, token, browserAgent)
            ?: return null
        val response = client.get("https://oauth.reddit.com/comments/$postId.json?raw_json=1") {
            header(HttpHeaders.Authorization, "Bearer $token")
            header(HttpHeaders.UserAgent, browserAgent)
        }
        val body = response.bodyAsText()
        if (response.status.isSuccess()) redditApiPlaylist(postId, body) else null
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    } finally {
        client.close()
    }
}

/** A share link (`/r/x/s/code`) redirects to its post: follow it with the sign-in and read the post id. */
private suspend fun redditShareTargetId(client: HttpClient, url: String, token: String, agent: String): String? {
    if (!isRedditShareUrl(url)) return null
    val path = runCatching { Url(url).encodedPath }.getOrNull() ?: return null
    val response = client.get("https://oauth.reddit.com$path") {
        header(HttpHeaders.Authorization, "Bearer $token")
        header(HttpHeaders.UserAgent, agent)
    }
    return REDDIT_POST_ID.find(response.call.request.url.encodedPath)?.groupValues?.get(1)
}
