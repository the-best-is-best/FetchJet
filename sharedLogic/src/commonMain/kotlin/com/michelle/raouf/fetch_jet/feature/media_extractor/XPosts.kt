package com.michelle.raouf.fetch_jet.feature.media_extractor

/**
 * yt-dlp reads only the videos of a post on X, so a post made of pictures ends as "No video could be
 * found in this tweet" although the answer lists them. This plugin keeps yt-dlp's own request and
 * login handling: when yt-dlp finds no video and the post holds pictures, they become a list of
 * files (original size) read like a TikTok photo post; `/photo/N` gives just that picture. A post
 * with a video is left to yt-dlp.
 */
const val FETCHJET_X_POST_PLUGIN_PY =
    """from yt_dlp.extractor.twitter import TwitterIE
from yt_dlp.utils import ExtractorError, url_or_none

_original_extract = TwitterIE._real_extract
_original_status = TwitterIE._extract_status


def _extract_status(self, twid):
    status = _original_status(self, twid)
    self._fetchjet_status = status
    return status


def _picture(media):
    link = url_or_none(media.get('media_url_https') or media.get('media_url'))
    if not link:
        return None
    ext = link.rsplit('.', 1)[-1].split('?')[0].lower()
    ext = ext if ext in ('jpg', 'jpeg', 'png', 'webp') else 'jpg'
    return link.split('?')[0] + '?name=orig', ext


def _real_extract(self, url):
    self._fetchjet_status = None
    failure = None
    result = None
    try:
        result = _original_extract(self, url)
    except ExtractorError as error:
        failure = error

    status = self._fetchjet_status or {}
    media = [m for m in ((status.get('extended_entities') or {}).get('media') or [])
             if isinstance(m, dict)]
    match = self._match_valid_url(url)
    index = match.group('index')
    photo_selected = index and '/photo/' in url.split('?', 1)[0]
    if photo_selected:
        position = int(index) - 1
        if position < 0 or position >= len(media) or media[position].get('type') != 'photo':
            raise ExtractorError('Requested photo is unavailable')
        media = [media[position]]
    elif index:
        if failure is not None:
            raise failure
        return result
    else:
        quoted = ((status.get('quoted_status') or {}).get('extended_entities') or {}).get('media') or []
        has_video = any(isinstance(m, dict) and m.get('type') in ('video', 'animated_gif')
                        for m in media + quoted)
        card_name = str((status.get('card') or {}).get('name') or '').split(':')[-1]
        external_only = isinstance(result, dict) and result.get('_type') in ('url', 'url_transparent')
        no_formats = isinstance(result, dict) and not result.get('formats') and not result.get('_type')
        if has_video or card_name not in ('', 'summary', 'summary_large_image') or not (failure or external_only or no_formats):
            if failure is not None:
                raise failure
            return result

    photos = [m for m in media if m.get('type') == 'photo']
    pictures = [p for p in map(_picture, photos) if p]
    if not pictures:
        if failure is not None:
            raise failure
        if photo_selected:
            raise ExtractorError('Requested photo is unavailable')
        return result
    twid = match.group('id')
    entries = [{'_type': 'url', 'url': link, 'title': str(number), 'fetchjet_ext': ext}
               for number, (link, ext) in enumerate(pictures, 1)]
    text = (status.get('full_text') or status.get('text') or '').replace('\n', ' ').strip()
    owner = (status.get('user') or {}).get('screen_name')
    title = text.rsplit(' https://t.co/', 1)[0].strip() or ('x-' + twid)
    return self.playlist_result(entries, twid, title, uploader_id=owner, fetchjet_photo_post=True,
                                    fetchjet_source_kind='x', fetchjet_source_id=twid,
                                    fetchjet_expected_photos=len(photos))


TwitterIE._extract_status = _extract_status
TwitterIE._real_extract = _real_extract
"""

private val X_POST =
    Regex("""^https?://(?:www\.|mobile\.)?(?:x|twitter)\.com/(?:i/web|[^/?#]+)/status(?:es)?/\d+""", RegexOption.IGNORE_CASE)

/** A post link on X: it may hold only pictures, so it is read as a list first. */
fun isXPostUrl(url: String): Boolean = X_POST.containsMatchIn(url.trim())
