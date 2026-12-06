"""Runs the X post plugin (XPosts.kt) inside the bundled yt-dlp against local fixtures, no network.

    python tools/test-x-post-plugin.py [path to the yt-dlp zipapp]
"""
import re
import sys

ZIP = sys.argv[1] if len(sys.argv) > 1 else "androidApp/src/main/assets/ytdlp"
KT = "sharedLogic/src/commonMain/kotlin/com/michelle/raouf/fetch_jet/feature/media_extractor/XPosts.kt"
sys.path.insert(0, ZIP)
import yt_dlp  # noqa: E402
from yt_dlp.extractor.twitter import TwitterIE  # noqa: E402

plugin = re.search(r'const val FETCHJET_X_POST_PLUGIN_PY =\s*"""(.*?)"""', open(KT, encoding="utf-8").read(), re.S).group(1)


def photo(n, ext="jpg"):
    return {"type": "photo", "id_str": str(n), "media_url_https": "https://pbs.twimg.com/media/pic%d.%s" % (n, ext)}


STATUSES = {
    "1": {"full_text": "one picture https://t.co/abc", "user": {"screen_name": "someone"}, "extended_entities": {"media": [photo(1)]}},
    "2": {"full_text": "four pictures\nin a post https://t.co/abc", "user": {"screen_name": "someone"},
          "extended_entities": {"media": [photo(1), photo(2, "png"), photo(3), photo(4)]}},
    "3": {"full_text": "no media", "user": {"screen_name": "someone"}},
    "4": {"full_text": "a video", "user": {"screen_name": "someone"}, "extended_entities": {"media": [
        {"type": "video", "id_str": "9", "media_url_https": "https://pbs.twimg.com/ext_tw_video_thumb/9/pu/img/t.jpg",
         "video_info": {"variants": [{"content_type": "video/mp4", "bitrate": 832000, "url": "https://video.twimg.com/v/9.mp4"}]}}]}},
}
TwitterIE._extract_status = lambda self, twid: STATUSES[twid]
exec(compile(plugin, "fetchjet_x_post.py", "exec"))

failed = 0


def check(name, ok, got=None):
    global failed
    failed += 0 if ok else 1
    print("  %s  %s%s" % ("ok  " if ok else "FAIL", name, "" if ok else " : %r" % (got,)))


def extract(url):
    with yt_dlp.YoutubeDL({"quiet": True, "skip_download": True, "extract_flat": "in_playlist", "no_warnings": True}) as ydl:
        return ydl.extract_info(url, download=False)


one = extract("https://x.com/someone/status/1")
check("one picture is a list of one", one.get("fetchjet_photo_post") is True and len(one["entries"]) == 1, one.get("entries"))
check("original size asked", one["entries"][0]["url"] == "https://pbs.twimg.com/media/pic1.jpg?name=orig", one["entries"][0]["url"])
check("title is the post text without the short link", one["title"] == "one picture", one["title"])

four = extract("https://twitter.com/someone/status/2")
check("four pictures in order", [e["title"] for e in four["entries"]] == ["1", "2", "3", "4"], four["entries"])
check("a png keeps its type", [e["fetchjet_ext"] for e in four["entries"]] == ["jpg", "png", "jpg", "jpg"], four["entries"])

second = extract("https://x.com/someone/status/2/photo/2")
check("/photo/2 gives only that picture", len(second["entries"]) == 1 and second["entries"][0]["url"].endswith("pic2.png?name=orig"), second["entries"])

try:
    extract("https://x.com/someone/status/3")
    check("a post with nothing in it still says so", False)
except Exception as error:
    check("a post with nothing in it still says so", "No video could be found" in str(error), str(error))

video = extract("https://x.com/someone/status/4")
check("a video post is left to yt-dlp (no photo flag)", not video.get("fetchjet_photo_post") and video.get("formats"), video.get("fetchjet_photo_post"))

print("%d failed" % failed)
sys.exit(1 if failed else 0)
