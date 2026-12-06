package com.michelle.raouf.fetch_jet.feature.media_extractor

/**
 * yt-dlp builds an Instagram post's items from `video_versions` only, so a photo (or a photo
 * inside a carousel) ends as "No video formats found" although Instagram's answer lists its
 * pictures. This plugin keeps yt-dlp's own request and login handling and only changes how the
 * answer is turned into items: a post with any photo becomes a list of files (best picture or
 * best video of each item), read like a TikTok photo post. Video-only posts stay untouched.
 */
const val FETCHJET_INSTAGRAM_POST_PLUGIN_PY =
    """from yt_dlp.extractor.instagram import InstagramBaseIE
from yt_dlp.utils import url_or_none

_original_extract_product = InstagramBaseIE._extract_product


def _best_url(items, key, size):
    best = None
    for item in items or []:
        link = url_or_none(item.get('url')) if isinstance(item, dict) else None
        if link and (best is None or size(item) > size(best)):
            best = item
    return best['url'] if best else None


def _picture(media):
    candidates = ((media.get('image_versions2') or {}).get('candidates')) or []
    return _best_url(candidates, 'url', lambda c: (c.get('width') or 0) * (c.get('height') or 0))


def _video(media):
    return _best_url(media.get('video_versions'), 'url', lambda v: (v.get('height') or 0))


def _extract_product(self, product_info, video_id=None, get_comments=True):
    info = product_info[0] if isinstance(product_info, list) else product_info
    items = [m for m in (info.get('carousel_media') or []) if isinstance(m, dict)] or [info]
    only_videos = all(m.get('video_versions') or m.get('video_dash_manifest') for m in items)
    if only_videos:
        return _original_extract_product(self, product_info, video_id, get_comments)
    entries = []
    for number, media in enumerate(items, 1):
        video = _video(media)
        link = video or _picture(media)
        if link:
            entries.append({'_type': 'url', 'url': link, 'title': str(number), 'fetchjet_ext': 'mp4' if video else 'jpg'})
    if not entries:
        return _original_extract_product(self, product_info, video_id, get_comments)
    post = str(info.get('code') or video_id or info.get('pk') or '')
    caption = ((info.get('caption') or {}).get('text') or '').strip()
    title = caption or ('instagram-' + post)
    return self.playlist_result(entries, post, title, fetchjet_photo_post=True)


InstagramBaseIE._extract_product = _extract_product
"""

private val INSTAGRAM_POST =
    Regex("""^https?://(?:www\.)?instagram\.com/(?:[^/?#]+/)?p/[\w-]+""", RegexOption.IGNORE_CASE)

/** A post link (`/p/…`): it may hold photos and videos, so it is read as a list first. */
fun isInstagramPostUrl(url: String): Boolean = INSTAGRAM_POST.containsMatchIn(url.trim())
