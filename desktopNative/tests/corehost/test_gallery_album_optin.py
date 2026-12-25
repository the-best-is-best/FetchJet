import hashlib
import os
import shutil
import sys
import time
import unittest
from pathlib import Path

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from corehost import Core, ENUMS, YTDLP_PROGRAM

ALBUM = "https://www.flickr.com/photos/nasacommons/albums/72157649059305918/"
STATE = {name: index for index, name in enumerate(ENUMS["MediaStateCode"])}


def seed_verified_legacy(core):
    path = Path(os.environ["FETCHJET_TEST_YTDLP_PATH"])
    expected = os.environ["FETCHJET_TEST_YTDLP_SHA256"].lower()
    if not path.is_absolute() or path.name != YTDLP_PROGRAM or not path.is_file():
        raise ValueError("Provide the existing verified yt-dlp executable for this platform")
    if hashlib.sha256(path.read_bytes()).hexdigest() != expected:
        raise ValueError("The fixture yt-dlp SHA-256 did not match")
    target = Path(core.home) / "tools" / "yt-dlp-dir" / YTDLP_PROGRAM
    target.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(path, target)



@unittest.skipUnless(os.environ.get("FETCHJET_GALLERY_DL_APPROVED") == "1",
                     "Requires separately approved and verified gallery-dl executable")
class GalleryAlbumNativeTest(unittest.TestCase):
    def test_nasa_album_partial_and_explicit_selection(self):
        core = Core("gallery-album-optin-" + str(time.time_ns()), release=True, fresh=False, before_start=seed_verified_legacy)
        try:
            core.pump(1.0)
            core.action("SetUrl", text=ALBUM)
            core.action("ShowAddDialog", show=True)
            core.wait_for("album preview", lambda: (core.snapshot("addMedia") or {}).get("state") == STATE["PLAYLIST"], 90)
            media = core.snapshot("addMedia")
            rows = core.rows("addPlaylist")
            self.assertEqual(len(rows), 25)
            self.assertIn("25/26", media.get("playlistSummary", ""))
            self.assertFalse(media.get("playlistAllSelected"))
            self.assertFalse(any(row.get("selected") for row in rows))
            self.assertEqual([], core.tasks())
            print("Native album preview:", media.get("playlistSummary"), "rows:", len(rows))
        finally:
            core.shutdown()


if __name__ == "__main__":
    unittest.main(verbosity=2)
