import hashlib
import os
import shutil
import socket
import subprocess
import sys
import time
from pathlib import Path

from PIL import Image

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from corehost import Core, ENUMS, REPO
import test_bridge


def free_port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


def run():
    port = free_port()
    test_bridge.PORT = port
    core = Core("real-image-handoff-" + str(time.time_ns()), release=True, fresh=False,
                config={"bridge": True, "bridgePort": port})
    child = None
    try:
        root = Path(core.work)
        fixture = root / "gallery"
        fixture.mkdir()
        for name, color in (("a", "red"), ("b", "green"), ("c", "blue")):
            Image.new("RGB", (320, 320), color).save(fixture / (name + ".jpg"), quality=90)
        extension = root / "chrome-extension"
        shutil.copytree(Path(REPO) / "extension", extension)
        background = extension / "background.js"
        text = background.read_text(encoding="utf-8")
        old = "const FETCHJET_PORT = 28450;"
        assert text.count(old) == 1
        background.write_text(text.replace(old, f"const FETCHJET_PORT = {port};"), encoding="utf-8")
        output = root / "browser.log"
        done = root / "done"
        env = dict(os.environ, FJ_CHROME_EXTENSION=str(extension), FJ_REAL_IMAGE_DIR=str(fixture),
                   FJ_REAL_IMAGE_DONE=str(done), FJ_SITE_PORT=str(free_port()), FJ_DEBUG_PORT=str(free_port()))
        with output.open("w", encoding="utf-8") as log:
            child = subprocess.Popen(["node", str(Path(REPO) / "extension/test/chrome-check.js")],
                                     env=env, stdout=log, stderr=subprocess.STDOUT)
            deadline = time.monotonic() + 75
            paired = False
            while time.monotonic() < deadline and child.poll() is None:
                core.pump(0.15)
                for alert in core.rows("alerts"):
                    if alert.get("kind") == ENUMS["AlertKind"].index("BRIDGE_PAIRING"):
                        core.action("AlertDismiss", kind=alert["kind"], fromScrim=False)
                        paired = True
                tasks = core.tasks()
                if tasks and all(t.get("status") in ("COMPLETED", "ERROR") for t in tasks):
                    break
            assert paired, "actual desktop pairing dialog not observed"
            tasks = core.tasks()
            assert len(tasks) == 1, f"expected exactly one task, observed {len(tasks)}"
            assert tasks[0]["status"] == "COMPLETED" and tasks[0]["url"].endswith("/b.jpg"), tasks[0]
            files = [p for p in Path(core.downloads).rglob("*") if p.is_file()]
            assert len(files) == 1 and files[0].suffix.lower() == ".jpg", [p.name for p in files]
            expect = hashlib.sha256((fixture / "b.jpg").read_bytes()).hexdigest()
            actual = hashlib.sha256(files[0].read_bytes()).hexdigest()
            assert actual == expect, "selected B bytes did not match"
            done.touch()
            deadline = time.monotonic() + 15
            while child.poll() is None and time.monotonic() < deadline:
                core.pump(0.1)
            assert child.poll() == 0, output.read_text(encoding="utf-8")
        print(output.read_text(encoding="utf-8"))
        print("Actual core: only B saved, SHA-256 matches fixture:", actual)
    finally:
        if child is not None and child.poll() is None:
            child.terminate()
            child.wait(timeout=10)
        core.shutdown()


if __name__ == "__main__":
    run()
