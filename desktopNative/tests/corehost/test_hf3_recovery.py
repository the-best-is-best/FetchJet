"""Offline test of the actual HTTP engine shared by model and normal downloads."""
import os
import subprocess
import sys
from pathlib import Path

from corehost import Core, SERVER, server_sha256, server_stats, sha256_of_file
from test_resume_integrity import pause_partial, saved_checkpoint

assert SERVER.startswith("http://127.0.0.1:"), "Local test server required"
name = "hf3-recovery"
key = "hf3-partial"

def run():
    if "--pause" in sys.argv:
        core = Core(name)
        try:
            t = pause_partial(core, key)
            offsets, unchanged = saved_checkpoint(core, key + ".bin")
            assert unchanged()
            print("PAUSED", t["id"], "saved offsets", sorted(offsets))
        finally:
            core.shutdown()
        return
    subprocess.run([sys.executable, __file__, "--pause"], check=True, timeout=48)
    core = Core(name, fresh=False)
    try:
        task = core.wait_task("PAUSED", timeout=16, url_part=key)
        offsets, unchanged = saved_checkpoint(core, key + ".bin")
        assert offsets and unchanged()
        prior = len(server_stats(key).get("ranges", []))
        core.action("Resume", id=task["id"])
        done = core.wait_task("COMPLETED", timeout=60, task_id=task["id"])
        ranges = server_stats(key)["ranges"][prior:]
        assert any(int(r.split("=")[1].split("-")[0]) in offsets for r in ranges if r.startswith("bytes=")), ranges
        path = Path(done["destinationPath"], done["fileName"])
        assert sha256_of_file(str(path)) == server_sha256("8MB.bin")
        print("PASS restart, saved byte offsets, SHA-256", ranges)
        url = SERVER + "/file/300KB.bin?key=hf3-corrupt&digest=bad"
        assert core.debug("addDirect", {"url": url, "fileName": "hf3-bad.bin"}) == "ok"
        failed = core.wait_task("ERROR", timeout=25, url_part="hf3-corrupt")
        assert failed.get("checksumVerified") == "false" and "checksum" in failed["error"].lower()
        assert not Path(failed["destinationPath"], failed["fileName"]).exists()
        print("PASS bad digest refused, no final file")

        # Cancel only our distinct, synthetic loopback transfer after actual partial bytes.
        name_on_disk = "hf4-cancel.bin"
        url = SERVER + "/file/8MB.bin?key=hf4-cancel&throttle=256"
        assert core.debug("addDirect", {"url": url, "fileName": name_on_disk}) == "ok"
        active = core.wait_task("DOWNLOADING", timeout=20, url_part="hf4-cancel")
        tid = active["id"]
        core.wait_for("partial", lambda: core.task(task_id=tid)["downloadedBytes"] > 131072, 20)
        core.action("Remove", id=tid)
        core.wait_for("remove prompt", lambda: core.debug("state").get("removeConfirmation") == tid, 5)
        core.action("ConfirmRemove", deleteFiles=True)
        core.wait_for("removed", lambda: core.task(task_id=tid) is None, 20)
        core.wait_for("scratch cleanup", lambda: not any(
            f.is_file() and ("task_" + tid) in f.parts for f in Path(core.work).rglob("*")), 20)
        assert not Path(core.downloads, name_on_disk).exists()
        print("PASS canceled partial transfer, no scratch or final file")
    finally:
        core.shutdown()


if __name__ == "__main__":
    run()
