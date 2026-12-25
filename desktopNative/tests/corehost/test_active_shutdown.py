"""A graceful native host shutdown must stop HTTP writers before cache flush."""
import json
import os
from pathlib import Path
import runpy
import sys
import threading
import time
import urllib.request
import corehost as host
from corehost import Core

def run():
    stage = Path(os.environ["FJ_BRIDGE_TEST_CORE"]).resolve(strict=True)
    dll_dir = os.add_dll_directory(str(stage.parent)) if os.name == "nt" else None
    host.dll_path = lambda release=False: str(stage)
    fixture = runpy.run_path(str(Path(__file__).resolve().parents[2] / "tools" / "testserver" / "server.py"))
    server = fixture["make_server"](0)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    base = "http://127.0.0.1:%s" % server.server_address[1]
    core = Core("active-close")
    try:
        url = base + "/file/8MB.bin?key=active-close&throttle=64"
        assert core.debug("addDirect", {"url": url, "fileName": "active-close.bin"}) == "ok"
        task = core.wait_task("DOWNLOADING", timeout=20, url_part="active-close")
        core.wait_for("partial bytes", lambda: core.task(task_id=task["id"])["downloadedBytes"] > 128*1024, 20)
        core.shutdown()
        time.sleep(1.5)
        stats = json.loads(urllib.request.urlopen(base+"/stats?of=active-close", timeout=5).read())
        core.check("graceful shutdown closes every network writer", stats.get("active", -1) == 0, stats.get("active"))
        cache = Path(core.home) / "tasks_cache.json"
        entries = json.loads(cache.read_text(encoding="utf-8"))
        restored = next((e for e in entries if e["id"] == task["id"]), {})
        core.check("shutdown flushed paused partial", restored.get("status") == "PAUSED" and 0 < restored.get("downloadedBytes",0) < 8*1024*1024, (restored.get("status"), restored.get("downloadedBytes")))
        core.check("no entries in native-crash.log", core.crash_text() == "")
        print("%d checks, %d failed" % (core.checks, len(core.failures)))
        if core.failures: raise SystemExit(1)
    finally:
        server.shutdown()
        server.server_close()
        if dll_dir: dll_dir.close()

if __name__ == "__main__":
    run()
