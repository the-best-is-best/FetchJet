"""A site yt-dlp will never support (Suno, Udio, a DRM service) is refused at once, with no request to it:
"Find files on this page", "Test the link" and the Media inspection all say so."""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from corehost import Core, CheckFailed, ENUMS, install_fake_ytdlp

ENGINE = {name: index for index, name in enumerate(ENUMS["EngineCode"])}
def media(core):
    return core.snapshot("addMedia") or {}


SUNO = "https://suno.com/s/02MPeL67QmUSylhu"


def run():
    core = Core("refused", before_start=install_fake_ytdlp)
    try:
        core.pump(0.5)
        strings = core.strings()
        core.action("ShowAddDialog", show=True)
        core.pump(0.3)

        print("Find files on a Suno page")
        core.action("SetUrl", text=SUNO)
        core.wait_for("the page card", lambda: core.snapshot("add").get("grabShown", False), 10)
        core.action("GrabPage")
        core.pump(1.0)
        add = core.snapshot("add")
        core.check("the note says the site is not supported", add.get("grabNote") == strings["sysSiteRefused"], add.get("grabNote"))
        core.check("no files are listed", len(core.rows("addLinks")) == 0, len(core.rows("addLinks")))

        print("Test the link")
        core.action("TestLink")
        core.pump(1.0)
        add = core.snapshot("add")
        core.check("the test says the same, not ok", add.get("testLinkText") == strings["sysSiteRefused"] and not add.get("testLinkOk"),
                   (add.get("testLinkText"), add.get("testLinkOk")))

        print("Media")
        core.action("SetEngine", engine=ENGINE["MEDIA_STREAM"])
        core.pump(1.5)
        add = core.snapshot("add")
        core.check("the media card shows the same message", media(core).get("error") == strings["sysSiteRefused"], media(core).get("error"))

        core.check("no retry button for a refused site", media(core).get("retryHidden") is True, media(core).get("retryHidden"))

        print("a DRM site")
        core.action("SetUrl", text="https://open.spotify.com/track/abc")
        core.action("SetEngine", engine=ENGINE["MEDIA_STREAM"])
        core.pump(1.5)
        add = core.snapshot("add")
        core.check("a DRM site says it is protected", media(core).get("error") == strings["sysDrmProtected"], media(core).get("error"))
        core.action("ShowAddDialog", show=False)
        core.pump(0.3)
    except CheckFailed as failure:
        core.check(str(failure), False)
        print(core.log_text()[-2000:])
    core.finish()


if __name__ == "__main__":
    run()
