"""Stop real paired-media transport on orderly native host exit (synthetic bytes)."""
import json
import os
from pathlib import Path
import runpy
import threading
import time
import urllib.request
import corehost as host
from corehost import Core, install_fake_ytdlp
from test_bridge import request, ORIGIN, ALERT, PORT

def run():
    stage = Path(os.environ["FJ_BRIDGE_TEST_CORE"]).resolve(strict=True)
    dll_dir = os.add_dll_directory(str(stage.parent)) if os.name == "nt" else None
    host.dll_path = lambda release=False: str(stage)
    fixture = runpy.run_path(str(Path(__file__).resolve().parents[2] / "tools" / "testserver" / "server.py"))
    server = fixture["make_server"](0)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    base = "http://127.0.0.1:%s" % server.server_address[1]
    core = Core("media-close", before_start=install_fake_ytdlp, config={"bridge": True, "bridgePort": PORT})
    try:
        core.pump(1.5)
        headers = {"Origin": ORIGIN, "X-FetchJet": "1", "X-FetchJet-Pairing": "1"}
        approved = False
        def respond():
            nonlocal approved
            if not approved and core.rows("alerts"):
                approved = True
                core.action("AlertDismiss", kind=ALERT["BRIDGE_PAIRING"], fromScrim=False)
        pair = request(core, "POST", "/pair", headers, {}, timeout=30, while_waiting=respond)
        token = (pair.json() or {}).get("token", "")
        assert pair.status == 200 and token, "Synthetic pairing failed"
        headers["X-FetchJet-Token"] = token
        url = base + "/file/8MB.bin?key=media-close-video&throttle=64&mime=video%2Fmp4&clen=8388608"
        audio = base + "/file/8MB.bin?key=media-close-audio&throttle=64&mime=audio%2Fmp4&clen=8388608"
        ans = request(core, "POST", "/add", headers, {"url":url,"audioUrl":audio,"direct":True,"fileName":"media-close.mp4"})
        assert ans.status == 200, (ans.status, ans.body)
        task = core.wait_task("DOWNLOADING", timeout=30, file_name="media-close.mp4")
        core.wait_for("actual media partial", lambda: core.task(task_id=task["id"])["downloadedBytes"] > 128*1024, 30)
        core.shutdown()
        time.sleep(1.5)
        stats = json.loads(urllib.request.urlopen(base+"/stats?of=media-close-video", timeout=5).read())
        core.check("graceful shutdown closes paired-media writers", stats.get("active", -1)==0, stats.get("active"))
        entries = json.loads((Path(core.home)/"tasks_cache.json").read_text(encoding="utf-8"))
        restored = next((e for e in entries if e["id"]==task["id"]),{})
        core.check("media partial remains paused in cache", restored.get("status")=="PAUSED" and restored.get("downloadedBytes",0)>0, (restored.get("status"),restored.get("downloadedBytes")))
        core.check("no entries in native-crash.log", core.crash_text()=="")
        print("%d checks, %d failed" % (core.checks,len(core.failures)))
        if core.failures: raise SystemExit(1)
    finally:
        server.shutdown()
        server.server_close()
        if dll_dir: dll_dir.close()

if __name__ == "__main__":
    run()
