"""A .torrent link that answers 401 shows the sign-in step; once a login is saved the file is fetched.
A fresh core on purpose: test_signin.py saves a login for the same test server."""
import os
import sys

os.environ["FETCHJET_TORRENT_DLL"] = os.environ.get("FETCHJET_TORRENT_DLL", "E:/tools/probes/fjtorrent/build/fjtorrent.dll")
os.environ["FETCHJET_TORRENT_LOCAL_ONLY"] = "1"
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from corehost import Core, CheckFailed, SERVER


def run():
    """A fresh core (no login saved yet): a .torrent link that answers 401."""
    core = Core("signin_torrent")
    try:
        core.pump(0.5)
        strings = core.strings()
        core.action("ShowAddDialog", show=True)
        core.pump(0.3)

        print("a .torrent link that wants a login (local server, fresh core)")
        core.action("SetUrl", text=SERVER + "/file/1KB.bin?auth=site:pw&key=signin-t.torrent")
        core.wait_for("the torrent inspection fails", lambda: core.snapshot("add").get("error"), 40)
        add = core.snapshot("add")
        print("   error:", repr(add.get("error")), "site:", repr(add.get("signInSite")))
        core.check("the error says a sign-in is needed", add.get("error") == strings["errorSignInSummary"], add.get("error"))
        core.check("the sign-in button is offered for the torrent's site", add.get("signInSite", "").startswith("http://127.0.0.1"), add.get("signInSite"))
        core.action("ToggleSignIn")
        core.action("SetSignInUser", value="site")
        core.action("SetSignInPassword", value="pw")
        core.pump(0.3)
        core.action("SaveSignIn")
        core.wait_for("the torrent is read again", lambda: not core.snapshot("add").get("signInSite") or core.snapshot("add").get("signInSite"), 5)
        core.pump(6.0)
        add = core.snapshot("add")
        print("   after the login: error", repr(add.get("error")), "site", repr(add.get("signInSite")))
        core.check("with the saved login the file is fetched (no sign-in error any more)",
                   add.get("error") != strings["errorSignInSummary"] and not add.get("signInSite"), (add.get("error"), add.get("signInSite")))
        core.check("a file that is not a torrent says so plainly, not as bencode noise",
                   add.get("error") == strings["sysFailedToParseTorrentMetadata"], add.get("error"))
        core.action("ShowAddDialog", show=False)
        core.pump(0.3)
    except CheckFailed as failure:
        core.check(str(failure), False)
        print(core.log_text()[-2000:])
    core.finish()




if __name__ == "__main__":
    run()
