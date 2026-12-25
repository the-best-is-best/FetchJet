"""Real native bridge: a media pair accepts only an absolute HTTP(S) audio URL."""
import os
from pathlib import Path
import sys
from corehost import Core
import corehost as host
from test_bridge import request, ORIGIN, ALERT

def run():
    stage = Path(os.environ["FJ_BRIDGE_TEST_CORE"]).resolve(strict=True)
    dll_dir = os.add_dll_directory(str(stage.parent)) if os.name == "nt" else None
    host.dll_path = lambda release=False: str(stage)
    core = Core("bridge-audio-url", config={"bridge": True, "bridgePort": int(os.environ["FJ_BRIDGE_PORT"])})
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
        root = "http://127.0.0.1:1/fixture"
        invalid = ["file:///nonexistent-fixture/audio", "ftp://127.0.0.1:1/audio", "magnet:?xt=fixture", "https://", "https:///audio", "https://example.invalid/a\r\nb", "https://example.invalid/"+"x"*8200]
        for i, audio in enumerate(invalid):
            ans = request(core, "POST", "/add", headers, {"url": root + str(i) + ".mp4", "audioUrl": audio, "review": True})
            core.check("invalid audio " + str(i) + " rejected", ans.status == 400, ans.status)
            if core.snapshot("add").get("visible"):
                core.action("ShowAddDialog", show=False)
                core.pump(.2)
        ans = request(core, "POST", "/add", headers, {"url": root + "valid.mp4", "audioUrl": root + ".m4a", "review": True})
        core.check("valid HTTP pair accepted", ans.status == 200, ans.status)
        core.check("review never creates a download", len(core.tasks()) == 0, len(core.tasks()))
    except Exception as failure:
        core.check("fixture completed", False, repr(failure))
        import traceback
        traceback.print_exc()
    finally:
        core.finish()
        if dll_dir: dll_dir.close()

if __name__ == "__main__":
    run()
