"""Find files on this page: files the server will not hand over (401 sign-in, 403 refused) are left out of the
list with a note, the sign-in step is offered for the 401 ones, and saving a login brings them back
(local test server, page /site/gated.html)."""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from corehost import Core, CheckFailed, SERVER

PAGE = SERVER + "/site/gated.html"


def rows(core):
    return core.rows("addLinks")


def names(core):
    return sorted(r.get("title", "") for r in rows(core))


def grab(core):
    core.action("SetUrl", text=PAGE)
    core.wait_for("the page card", lambda: core.snapshot("add").get("grabShown", False), 20)
    core.action("GrabPage")
    core.wait_for("the grab and the checks to finish", lambda: not core.snapshot("add").get("grabRunning", False) and
                  core.snapshot("add").get("grabNote", "") != "", 40)
    core.pump(2.0)


def run():
    core = Core("grabaccess")
    try:
        core.pump(0.5)
        strings = core.strings()
        core.action("ShowAddDialog", show=True)
        core.pump(0.3)

        print("a page with an open file, a refused file and a file that wants a login")
        grab(core)
        add = core.snapshot("add")
        print("   files:", names(core), "| note:", repr(add.get("grabNote")))
        core.check("only the open file is left in the list", len(rows(core)) == 1 and "1KB" in names(core)[0], names(core))
        note = add.get("grabNote", "")
        core.check("the note says one file needs a sign-in", strings["grabNeedLogin"].replace("%1", "1") in note, note)
        core.check("the note says one file is refused", strings["grabFilesRefused"].replace("%1", "1") in note, note)
        core.check("the sign-in button is offered for the site", add.get("signInSite", "").startswith("http://127.0.0.1"), add.get("signInSite"))

        print("save the login")
        core.action("ToggleSignIn")
        core.action("SetSignInUser", value="gate")
        core.action("SetSignInPassword", value="pw")
        core.pump(0.3)
        core.action("SaveSignIn")
        core.wait_for("the page is read again", lambda: len(rows(core)) >= 2 and core.snapshot("add").get("grabNote", "") != "", 40)
        core.pump(2.0)
        add = core.snapshot("add")
        print("   files:", names(core), "| note:", repr(add.get("grabNote")))
        core.check("the file that wanted a login is listed now", len(rows(core)) == 2 and any("3KB" in n for n in names(core)), names(core))
        core.check("the refused file stays out", not any("2KB" in n for n in names(core)), names(core))
        core.check("no sign-in note or button any more", strings["grabNeedLogin"].replace("%1", "1") not in add.get("grabNote", "") and
                   not add.get("signInSite"), (add.get("grabNote"), add.get("signInSite")))
        core.action("ShowAddDialog", show=False)
        core.pump(0.3)
    except CheckFailed as failure:
        core.check(str(failure), False)
        print(core.log_text()[-2000:])
    core.finish()


if __name__ == "__main__":
    run()
