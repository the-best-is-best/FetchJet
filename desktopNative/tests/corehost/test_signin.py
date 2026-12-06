"""The Add dialog's sign-in step: a Direct link that answers 401 shows the site-login form;
saving a login re-runs the check and it passes (local test server, no internet)."""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from corehost import Core, CheckFailed, SERVER, install_fake_ytdlp


def run():
    core = Core("signin", before_start=install_fake_ytdlp)
    try:
        core.pump(0.5)
        core.action("ShowAddDialog", show=True)
        core.pump(0.3)

        print("a link that wants a login")
        core.action("SetUrl", text=SERVER + "/file/1KB.bin?auth=site:pw&key=signin-a")
        core.pump(0.5)
        add = core.snapshot("add")
        core.check("no sign-in button before any check", not add.get("signInSite"), add.get("signInSite"))
        core.action("TestLink")
        core.pump(3.0)
        add = core.snapshot("add")
        core.check("the check says it is not ok", add.get("testLinkText") and not add.get("testLinkOk"), (add.get("testLinkText"), add.get("testLinkOk")))
        core.check("the sign-in button is offered for this site", add.get("signInSite", "").startswith("http://127.0.0.1"), add.get("signInSite"))
        core.check("the form starts closed", not add.get("signInOpen"), add.get("signInOpen"))

        core.action("ToggleSignIn")
        core.pump(0.3)
        add = core.snapshot("add")
        core.check("the form opens, save is off", add.get("signInOpen") and not add.get("signInCanSave"), (add.get("signInOpen"), add.get("signInCanSave")))
        core.action("SetSignInUser", value="site")
        core.action("SetSignInPassword", value="pw")
        core.pump(0.3)
        add = core.snapshot("add")
        core.check("a user name turns save on", add.get("signInCanSave"), add.get("signInCanSave"))
        rev = add.get("signInRev", 0)

        core.action("SaveSignIn")
        core.pump(3.0)
        add = core.snapshot("add")
        core.check("the form closes and its fields are cleared", not add.get("signInOpen") and add.get("signInRev", 0) > rev, (add.get("signInOpen"), add.get("signInRev"), rev))
        core.check("the check ran again and passes with the saved login", add.get("testLinkOk") and not add.get("signInSite"),
                   (add.get("testLinkOk"), add.get("testLinkText"), add.get("signInSite")))

        print("a link with no login needed")
        core.action("SetUrl", text=SERVER + "/file/1KB.bin?key=signin-b")
        core.pump(0.5)
        core.action("TestLink")
        core.pump(3.0)
        add = core.snapshot("add")
        core.check("no sign-in button", add.get("testLinkOk") and not add.get("signInSite"), (add.get("testLinkOk"), add.get("signInSite")))

        print("a video that wants a sign-in (fake yt-dlp)")
        calls = os.path.join(core.home, "tools", "yt-dlp-dir", "fake-calls.log")
        strings = core.strings()
        core.action("SetUrl", text="https://www.youtube.com/watch?v=needlogin")
        core.wait_for("the failed inspection", lambda: core.snapshot("add").get("error"), 60)
        add = core.snapshot("add")
        core.check("the error is the plain sign-in text, no tool output", add.get("error") == strings["errorSignInSummary"], add.get("error"))
        core.check("the sign-in button is offered for the video site", add.get("signInSite", "").startswith("https://www.youtube.com"), add.get("signInSite"))
        before = open(calls, encoding="utf-8").read().count("needlogin") if os.path.isfile(calls) else 0
        core.action("ToggleSignIn")
        core.action("SetSignInUser", value="me")
        core.action("SetSignInPassword", value="secret")
        core.pump(0.3)
        core.action("SaveSignIn")
        core.wait_for("the inspection runs again and fails the same way", lambda: core.snapshot("add").get("signInSite"), 40)
        after = open(calls, encoding="utf-8").read().count("needlogin") if os.path.isfile(calls) else 0
        add = core.snapshot("add")
        core.check("saving a login runs the inspection again", after > before, (before, after))
        core.check("the form is closed and still offered (the fake still refuses)", not add.get("signInOpen") and add.get("signInSite"), (add.get("signInOpen"), add.get("signInSite")))

        print("a video that is just unavailable (fake yt-dlp)")
        core.action("SetUrl", text="https://www.youtube.com/watch?v=broken")
        core.wait_for("the failed inspection", lambda: "not available" in core.snapshot("add").get("error", ""), 60)
        add = core.snapshot("add")
        core.check("the real reason is shown without the tag", "This video is not available" in add.get("error", "") and "[fake]" not in add.get("error", ""), add.get("error"))
        core.check("no sign-in button for it", not add.get("signInSite"), add.get("signInSite"))

        core.action("ShowAddDialog", show=False)
        core.pump(0.3)
    except CheckFailed as failure:
        core.check(str(failure), False)
        print(core.log_text()[-2000:])
    core.finish()


if __name__ == "__main__":
    run()
