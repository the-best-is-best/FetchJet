package com.michelle.raouf.fetch_jet.feature.media_extractor

const val FETCHJET_PINTEREST_POST_PLUGIN_PY =
    """from yt_dlp.extractor.pinterest import PinterestIE
from yt_dlp.utils import determine_ext, int_or_none, url_or_none
from yt_dlp.utils.traversal import traverse_obj

_original_extract_video = PinterestIE._extract_video


def _image_url(images):
    if not isinstance(images, dict):
        return None
    original = traverse_obj(images, ('orig', 'url', {url_or_none}))
    if original:
        return original
    candidates = [item for item in images.values()
                  if isinstance(item, dict) and url_or_none(item.get('url'))]
    best = max(candidates, key=lambda item: (int_or_none(item.get('width')) or 0)
               * (int_or_none(item.get('height')) or 0), default=None)
    return best['url'] if best else None


def _extract_video(self, data, extract_formats=True):
    result = _original_extract_video(self, data, extract_formats)
    if (not extract_formats or result.get('formats') or result.get('_type')
            or traverse_obj(data, ('videos', 'video_list'))
            or traverse_obj(data, ('story_pin_data', 'pages', ..., 'blocks', ..., 'video'))):
        return result

    story_images = traverse_obj(data, ('story_pin_data', 'pages', ..., 'blocks', ..., 'image', {dict}))
    links = [_image_url(image.get('images')) or _image_url(image)
             or url_or_none(image.get('url')) for image in story_images]
    if not any(links):
        links = [_image_url(data.get('images'))]
    pictures = dict.fromkeys(link for link in links if link and link.startswith('https://'))
    if not pictures:
        return result
    entries = [
        {'_type': 'url', 'url': link, 'title': str(number), 'fetchjet_ext': determine_ext(link, 'jpg')}
        for number, link in enumerate(pictures, 1)
    ]
    pin = result['id']
    return self.playlist_result(entries, pin, result.get('title') or ('pinterest-' + pin), fetchjet_photo_post=True)


PinterestIE._extract_video = _extract_video
"""

private val PINTEREST_POST = Regex(
    """^https?://(?:[\w-]+\.)*pinterest\.(?:com|fr|de|ch|jp|cl|ca|it|co\.uk|nz|ru|com\.au|at|pt|co\.kr|es|com\.mx|dk|ph|th|com\.uy|co|nl|info|kr|ie|vn|com\.vn|ec|mx|in|pe|co\.at|hu|co\.in|co\.nz|id|com\.ec|com\.py|tw|be|uk|com\.bo|com\.pe)/pin/\d+(?:[/?#]|$)""",
    RegexOption.IGNORE_CASE
)

private val PINTEREST_SHORT = Regex("""^https?://pin\.it/[\w-]+(?:[/?#]|$)""", RegexOption.IGNORE_CASE)

internal fun isPinterestPostUrl(url: String): Boolean =
    PINTEREST_POST.containsMatchIn(url.trim()) || PINTEREST_SHORT.containsMatchIn(url.trim())
