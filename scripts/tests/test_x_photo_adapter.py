import re
import sys
import types
import unittest
from pathlib import Path
from urllib.parse import urlsplit

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / "sharedLogic/src/commonMain/kotlin/com/michelle/raouf/fetch_jet/feature/media_extractor/XPosts.kt"

class ExtractorError(Exception):
    pass

class TwitterIE:
    def __init__(self, status, result=None, failure=False):
        self.status, self.result, self.failure = status, result, failure
    def _extract_status(self, twid):
        return self.status
    def _real_extract(self, url):
        self._extract_status(self._match_valid_url(url).group("id"))
        if self.failure:
            raise ExtractorError("No video")
        return self.result
    def _match_valid_url(self, url):
        return re.match(r"https://x\.com/test/status/(?P<id>\d+)(?:/(?:video|photo)/(?P<index>\d+))?", url)
    def playlist_result(self, entries, twid, title, **kwargs):
        return {"_type":"playlist","entries":entries,"id":twid,"title":title,**kwargs}

def url_or_none(value):
    return value if isinstance(value,str) and urlsplit(value).scheme in ("http","https") else None

twitter = types.ModuleType("yt_dlp.extractor.twitter")
twitter.TwitterIE = TwitterIE
utils = types.ModuleType("yt_dlp.utils")
utils.ExtractorError, utils.url_or_none = ExtractorError, url_or_none
for name in ("yt_dlp", "yt_dlp.extractor"):
    sys.modules[name] = types.ModuleType(name)
sys.modules[twitter.__name__], sys.modules[utils.__name__] = twitter, utils
exec(SOURCE.read_text(encoding="utf-8").split('"""',2)[1], {})

URL = "https://x.com/test/status/123"
PHOTO = {"type":"photo","media_url_https":"https://pbs.twimg.com/media/a.jpg?name=small"}
PHOTO2 = {"type":"photo","media_url_https":"https://pbs.twimg.com/media/b.png"}
VIDEO = {"type":"video","media_url_https":"https://pbs.twimg.com/media/v.jpg"}
EXTERNAL = {"_type":"url","url":"https://example.org/article"}
MOVIE = {"id":"clip","formats":[{"url":"https://video.example.org/clip.mp4"}]}
def post(media, **extra):
    return {"extended_entities":{"media":media},"text":"Example https://t.co/test","user":{"screen_name":"test"},**extra}

class XPhotoAdapterTest(unittest.TestCase):
    def test_photo_and_external_article(self):
        result = TwitterIE(post([PHOTO]), EXTERNAL)._real_extract(URL)
        self.assertTrue(result.get("fetchjet_photo_post"))
        self.assertEqual(result["entries"][0]["url"], "https://pbs.twimg.com/media/a.jpg?name=orig")
    def test_plain_photos_fallback(self):
        result = TwitterIE(post([PHOTO,PHOTO2]), failure=True)._real_extract(URL)
        self.assertEqual([e["fetchjet_ext"] for e in result["entries"]],["jpg","png"])
    def test_summary_card_is_not_the_picture(self):
        result = TwitterIE(post([PHOTO],card={"name":"summary"}), EXTERNAL)._real_extract(URL)
        self.assertTrue(result.get("fetchjet_photo_post"))
    def test_embedded_player_is_preserved(self):
        result = TwitterIE(post([PHOTO],card={"name":"player"}), EXTERNAL)._real_extract(URL)
        self.assertEqual(result, EXTERNAL)
    def test_video_and_mixed_normal_post_preserve_upstream(self):
        for media in ([VIDEO],[PHOTO,VIDEO]):
            self.assertEqual(TwitterIE(post(media),MOVIE)._real_extract(URL),MOVIE)
    def test_explicit_photo_keeps_original_media_position(self):
        result = TwitterIE(post([VIDEO,PHOTO,PHOTO2]),failure=True)._real_extract(URL+"/photo/2")
        self.assertEqual([e["url"] for e in result["entries"]],["https://pbs.twimg.com/media/a.jpg?name=orig"])
    def test_out_of_range_does_not_select_other_photos(self):
        with self.assertRaises(ExtractorError):
            TwitterIE(post([PHOTO,PHOTO2]),failure=True)._real_extract(URL+"/photo/3")
    def test_no_photo_preserves_external_link(self):
        self.assertEqual(TwitterIE(post([]),EXTERNAL)._real_extract(URL),EXTERNAL)

if __name__ == "__main__":
    unittest.main(verbosity=2)
