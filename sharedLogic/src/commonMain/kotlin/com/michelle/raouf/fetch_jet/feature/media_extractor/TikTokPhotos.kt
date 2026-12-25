package com.michelle.raouf.fetch_jet.feature.media_extractor

import com.michelle.raouf.fetch_jet.core.util.getString

const val FETCHJET_TIKTOK_PHOTO_PLUGIN_PY =
    """from yt_dlp.extractor.tiktok import TikTokBaseIE
from yt_dlp.networking import HEADRequest
from yt_dlp.utils import ExtractorError, int_or_none, url_or_none
from yt_dlp.utils.traversal import traverse_obj


class FetchJetTikTokPhotoIE(TikTokBaseIE):
    IE_NAME = 'fetchjet:tiktokphoto'
    _VALID_URL = r'https?://(?:www\.|m\.)?tiktok\.com/@(?P<user>[\w.-]*)/photo/(?P<id>\d+)'

    def _real_extract(self, url):
        user, post = self._match_valid_url(url).group('user', 'id')
        data, status = self._extract_web_data_and_status(f'https://www.tiktok.com/@{user or "_"}/video/{post}', post)
        data = data or {}
        images = traverse_obj(data, ('imagePost', 'images', ..., 'imageURL', 'urlList', 0, {url_or_none}))
        if not images:
            raise ExtractorError(f'No pictures were found in this post (TikTok status {int_or_none(status)})', expected=True)
        entries = [{'_type': 'url', 'url': image, 'title': str(n + 1), 'fetchjet_ext': 'jpg'} for n, image in enumerate(images)]
        music = traverse_obj(data, ('music', 'playUrl', {url_or_none}))
        if music:
            head = self._request_webpage(HEADRequest(music), post, note=False, errnote=False, fatal=False)
            kind = (head.headers.get('Content-Type') or '') if head else ''
            entries.append({'_type': 'url', 'url': music, 'title': 'music', 'fetchjet_ext': 'm4a' if 'mp4' in kind else 'mp3'})
        title = (data.get('desc') or '').strip() or f'tiktok-{post}'
        return self.playlist_result(entries, post, title, fetchjet_photo_post=True)
"""

private val TIKTOK_PHOTO = Regex("""^https?://(?:www\.|m\.)?tiktok\.com/@[\w.-]*/photo/\d+""", RegexOption.IGNORE_CASE)
private val TIKTOK_SHORT = Regex("""^https?://(?:(?:vm|vt)\.tiktok\.com/|(?:www\.)?tiktok\.com/t/)""", RegexOption.IGNORE_CASE)
private const val PHOTO_NAME_LENGTH = 60

fun isTikTokPhotoUrl(url: String): Boolean = TIKTOK_PHOTO.containsMatchIn(url.trim())

fun isTikTokShortUrl(url: String): Boolean = TIKTOK_SHORT.containsMatchIn(url.trim())

internal fun photoPostPlaylist(root: Map<String, Any?>, entries: List<Any?>): MediaPlaylist? {
    val title = root.getString("title").orEmpty().replace(Regex("""\s+"""), " ").trim()
        .take(PHOTO_NAME_LENGTH).trimEnd { it.isHighSurrogate() }.trim()
        .ifBlank { "tiktok-${root.getString("id").orEmpty()}" }
    val xSourceId = root.getString("fetchjet_source_id")?.takeIf {
        root.getString("fetchjet_source_kind") == "x" && it.matches(Regex("""\d{1,25}"""))
    }
    val files = entries.mapNotNull { raw ->
        @Suppress("UNCHECKED_CAST")
        val entry = raw as? Map<String, Any?> ?: return@mapNotNull null
        val link = entry.getString("url")?.takeIf { it.startsWith("https://", true) } ?: return@mapNotNull null
        val youtubeVideo = entry.getString("ie_key") == "Youtube" &&
            link.startsWith("https://www.youtube.com/watch?v=") && MediaUrls.youTubeVideoId(link) != null
        val extension = entry.getString("fetchjet_ext") ?: "jpg"
        if (xSourceId != null && (youtubeVideo || xGalleryAsset(link, extension) == null)) return@mapNotNull null
        link to if (youtubeVideo) null else extension
    }.mapIndexed { index, (link, extension) ->
        if (extension == null) return@mapIndexed PlaylistEntry(index, "${title}_${index + 1}", link)
        val name = if (extension == "mp3" || extension == "m4a") "$title.$extension" else "${title}_${index + 1}.$extension"
        PlaylistEntry(index = index, title = name, url = link, fileName = name)
    }
    if (files.isEmpty()) return null
    val coverage = xSourceId?.let {
        val expected = (root["fetchjet_expected_photos"] as? Number)?.toInt()?.takeIf { count -> count in 1..500 }
        GalleryAlbumCoverage(it, expected, when {
            expected == null -> GalleryCoverage.UNVERIFIED
            expected != files.size || files.map { file -> file.url }.distinct().size != files.size -> GalleryCoverage.PARTIAL
            else -> GalleryCoverage.COMPLETE
        }, "legacy-x", "x")
    }
    return MediaPlaylist(title, files, fromBrowser = true, photoPost = files.any { it.isFile }, imageAlbumCoverage = coverage)
}
