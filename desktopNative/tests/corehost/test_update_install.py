import os
import shutil
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from corehost import Core, REPO

FAKE = os.path.join(REPO, "desktopNative", "tests", "fakes", "build", "fake-installer.exe")


def run():
    if not os.path.isfile(FAKE):
        raise SystemExit("build the fake first: desktopNative/tests/fakes/build.cmd")
    core = Core("update_install")
    folder = os.path.join(core.home, "fetchjet-update")
    os.makedirs(folder, exist_ok=True)
    installer = os.path.join(folder, "FetchJet-9.9.9-setup.exe")
    shutil.copy2(FAKE, installer)
    ran = os.path.join(folder, "installer-ran.txt")
    try:
        core.pump(1.0)
        missing = core.debug("installUpdate", {"path": os.path.join(folder, "nothing.exe")})
        core.check("a missing installer is refused", str(missing).startswith("error"), missing)

        outside = os.path.join(core.home, "outside.exe")
        shutil.copy2(FAKE, outside)
        wrong_folder = core.debug("installUpdate", {"path": outside})
        core.check("an installer outside the protected update folder is refused", str(wrong_folder).startswith("error"), wrong_folder)

        unsigned = core.debug("installUpdate", {"path": installer})
        core.check("an unsigned installer is refused", str(unsigned).startswith("error"), unsigned)
        with open(installer + ".sig", "w", encoding="utf-8") as f:
            f.write("not-a-valid-signature")
        invalid = core.debug("installUpdate", {"path": installer})
        core.check("an invalid signature is refused", str(invalid).startswith("error") and "signature" in str(invalid).lower(), invalid)
        core.pump(1.0)
        core.check("invalid signature must not start the executable", not os.path.exists(ran))
        core.check("the installer remains in the test folder", os.path.isfile(installer))
        core.check("the application has not requested exit", not any("EXIT" in str(e) for e in core.take_effects()))
        core.check("no native crash", core.crash_text() == "", core.crash_text()[:300])
    finally:
        core.finish()


if __name__ == "__main__":
    run()
