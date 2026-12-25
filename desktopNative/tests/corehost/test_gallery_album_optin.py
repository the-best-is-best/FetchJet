import os
import sys
import time
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from corehost import Core, ENUMS

ALBUM = "https://www.flickr.com/photos/nasacommons/albums/72157649059305918/"
STATE = {name: index for index, name in enumerate(ENUMS["MediaStateCode"])}


@unittest.skipUnless(os.environ.get("FETCHJET_GALLERY_DL_APPROVED") == "1",
                     "Requires separately approved and verified gallery-dl executable")
class GalleryAlbumNativeTest(unittest.TestCase):
    def test_nasa_album_partial_and_explicit_selection(self):
        core = Core("gallery-album-optin-" + str(time.time_ns()), release=True, fresh=False)
        try:
            core.action("SetUrl", text=ALBUM)
            core.action("ShowAddDialog", show=True)
            core.wait_for("album preview", lambda: (core.snapshot("addMedia") or {}).get("state") == STATE["PLAYLIST"], 90)
            media = core.snapshot("addMedia")
            rows = core.rows("addPlaylist")
            self.assertEqual(len(rows), 25)
            self.assertIn("25/26", media.get("playlistSummary", ""))
            self.assertFalse(media.get("playlistAllSelected"))
            self.assertEqual([], core.tasks())
            print("Native album preview:", media.get("playlistSummary"), "rows:", len(rows))
        finally:
            core.shutdown()


if __name__ == "__main__":
    unittest.main(verbosity=2)
