package com.michelle.raouf.fetch_jet.feature.media_extractor

const val FETCHJET_YOUTUBE_POST_PLUGIN_PY =
    """import re
from urllib.parse import parse_qs, urlsplit

from yt_dlp.extractor.youtube._base import YoutubeBaseInfoExtractor
from yt_dlp.extractor.youtube._video import YoutubeIE
from yt_dlp.networking import HEADRequest
from yt_dlp.utils import ExtractorError, determine_ext, int_or_none, mimetype2ext, url_or_none

_IMAGE_HOSTS = {'yt3.ggpht.com', 'yt3.googleusercontent.com', 'i.ytimg.com'}
_IMAGE_EXTS = {'jpg', 'jpeg', 'png', 'webp', 'gif', 'avif'}
_VIDEO_ID = re.compile(r'[A-Za-z0-9_-]{11}')
_YOUTUBE_HOSTS = {'youtube.com', 'www.youtube.com', 'm.youtube.com', 'youtu.be'}


def _objects(value):
    pending = [value]
    while pending:
        node = pending.pop()
        if isinstance(node, dict):
            yield node
            pending.extend(reversed(list(node.values())))
        elif isinstance(node, list):
            pending.extend(reversed(node))


def _best_image(value):
    links = []
    for item in _objects(value):
        link = item.get('url')
        if isinstance(link, str) and link.startswith('//'):
            link = 'https:' + link
        link = url_or_none(link)
        if link and link.startswith('https://') and urlsplit(link).hostname in _IMAGE_HOSTS:
            size = (int_or_none(item.get('width')) or 0) * (int_or_none(item.get('height')) or 0)
            links.append((size, link))
    best = max(links, key=lambda item: item[0], default=None)
    return best[1] if best else None


def _images(attachment):
    for item in _objects(attachment):
        for key in ('backstageImageRenderer', 'imageAttachmentViewModel'):
            image = item.get(key)
            if isinstance(image, dict):
                link = _best_image(image.get('image') or image)
                if link:
                    yield link


def _text(value):
    if isinstance(value, str):
        return value
    if not isinstance(value, dict):
        return ''
    if isinstance(value.get('simpleText'), str):
        return value['simpleText']
    if isinstance(value.get('content'), str):
        return value['content']
    return ''.join(item['text'] for item in (value.get('runs') or [])
                   if isinstance(item, dict) and isinstance(item.get('text'), str))


def _video_id(link):
    if not isinstance(link, str):
        return None
    if link.startswith('/'):
        link = 'https://www.youtube.com' + link
    try:
        parsed = urlsplit(link)
        if parsed.hostname in _YOUTUBE_HOSTS and parsed.path == '/redirect':
            link = (parse_qs(parsed.query).get('q') or [''])[0]
            parsed = urlsplit(link)
        if parsed.scheme in ('http', 'https') and parsed.hostname in _YOUTUBE_HOSTS and YoutubeIE.suitable(link):
            return YoutubeIE._match_id(link)
    except ValueError:
        pass


def _videos(attachment, content):
    for node in _objects(attachment):
        video_id = node.get('videoId')
        if isinstance(video_id, str) and _VIDEO_ID.fullmatch(video_id):
            yield video_id
    for node in _objects(content):
        watch = node.get('watchEndpoint') or {}
        video_id = watch.get('videoId') if isinstance(watch, dict) else None
        if isinstance(video_id, str) and _VIDEO_ID.fullmatch(video_id):
            yield video_id
        endpoint = node.get('urlEndpoint') or {}
        link = endpoint.get('url') if isinstance(endpoint, dict) else None
        video_id = _video_id(link)
        if video_id:
            yield video_id
    for link in re.findall(r'https?://[^\s<>"\u200b]+', _text(content)):
        video_id = _video_id(link)
        if video_id:
            yield video_id


class FetchJetYouTubePostIE(YoutubeBaseInfoExtractor):
    IE_NAME = 'fetchjet:youtube-post'
    _VALID_URL = r'https?://(?:(?:www|m)\.)?youtube\.com/post/(?P<id>[\w-]+)(?:[/?#]|$)'

    def _image_extension(self, link, post_id):
        ext = determine_ext(link)
        if ext in _IMAGE_EXTS:
            return ext
        response = self._request_webpage(HEADRequest(link), post_id, note=False, errnote=False, fatal=False)
        if response:
            with response:
                ext = mimetype2ext(response.headers.get('Content-Type'))
        return ext if ext in _IMAGE_EXTS else 'jpg'

    def _real_extract(self, url):
        post_id = self._match_id(url)
        webpage = self._download_webpage('https://www.youtube.com/post/' + post_id, post_id)
        data = self.extract_yt_initial_data(post_id, webpage)
        post = next((node for node in _objects(data) if node.get('postId') == post_id
                     and any(key in node for key in ('backstageAttachment', 'attachment', 'contentText', 'content'))), {})
        attachment = post.get('backstageAttachment') or post.get('attachment') or {}
        content = post.get('contentText') or post.get('content')
        pictures = dict.fromkeys(_images(attachment))
        videos = dict.fromkeys(_videos(attachment, content))
        if not pictures and not videos:
            raise ExtractorError('No downloadable images or videos were found in this YouTube Community post', expected=True)
        entries = []
        for index, link in enumerate(pictures, 1):
            entries.append({'_type': 'url', 'url': link, 'title': str(index),
                            'fetchjet_ext': self._image_extension(link, post_id)})
        for index, video_id in enumerate(videos, len(entries) + 1):
            entries.append(self.url_result('https://www.youtube.com/watch?v=' + video_id, YoutubeIE,
                                           video_id, str(index)))
        title = _text(content).strip() or ('youtube-post-' + post_id)
        return self.playlist_result(entries, post_id, title, fetchjet_photo_post=True)
"""

private val YOUTUBE_COMMUNITY_POST = Regex(
    """^https?://(?:(?:www|m)\.)?youtube\.com/post/([A-Za-z0-9_-]+)(?:[/?#]|$)""",
    RegexOption.IGNORE_CASE
)

internal fun youtubeCommunityPostUrl(url: String): String? =
    YOUTUBE_COMMUNITY_POST.find(url.trim())?.groupValues?.get(1)?.let { "https://www.youtube.com/post/$it" }
