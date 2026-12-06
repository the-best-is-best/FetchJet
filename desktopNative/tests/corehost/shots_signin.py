"""Pictures of the Add dialog's sign-in step (button, and the open form). Needs the local test server."""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from corehost import Core, CheckFailed, SERVER, install_fake_ytdlp
from shots import shot


def run():
    core = Core("shots_signin", before_start=install_fake_ytdlp)
    failed = 0
    try:
        core.pump(1.0)
        core.action("SystemTheme", dark=True)
        core.action("ShowAddDialog", show=True)
        core.action("SetUrl", text=SERVER + "/file/1KB.bin?auth=site:pw&key=shot-a")
        core.pump(0.5)
        core.action("TestLink")
        core.pump(3.0)
        failed += not shot(core, "signin-button")
        core.action("ToggleSignIn")
        core.action("SetSignInUser", value="site")
        core.pump(0.5)
        failed += not shot(core, "signin-open")
        core.action("SetUrl", text="https://www.youtube.com/watch?v=needlogin")
        core.wait_for("the failed inspection", lambda: core.snapshot("add").get("error"), 60)
        core.pump(0.5)
        failed += not shot(core, "signin-media")
    except CheckFailed as failure:
        print("FAIL " + str(failure))
        failed += 1
    core.finish()
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    run()
