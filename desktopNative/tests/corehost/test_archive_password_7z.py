"""Actual header-encrypted 7z password dialog; test files are synthetic."""
import functools
import http.server
import os
from pathlib import Path
import subprocess
import threading
import corehost as host
from corehost import Core
from test_archives7z import seven_zip, password_alert
from test_bridge import ALERT

def run():
    stage = Path(os.environ["FJ_BRIDGE_TEST_CORE"]).resolve(strict=True)
    dll_dir = os.add_dll_directory(str(stage.parent)) if os.name == "nt" else None
    host.dll_path = lambda release=False: str(stage)
    tool = seven_zip()
    assert tool, "7-Zip is unavailable"
    core = Core("encrypted-7z")
    server = None
    try:
        work = Path(core.work)
        src = work/"fixture"; src.mkdir()
        (src/"alpha.txt").write_text("synthetic alpha",encoding="utf-8")
        (src/"beta.txt").write_text("synthetic beta",encoding="utf-8")
        site=work/"site"; site.mkdir()
        archive=site/"encrypted.7z"
        subprocess.run([tool,"a","-t7z","-pfixture-pass","-mhe=on",str(archive),"alpha.txt","beta.txt"],cwd=src,check=True,stdout=subprocess.DEVNULL)
        subprocess.run([tool,"t","-pfixture-pass",str(archive)],check=True,stdout=subprocess.DEVNULL)
        class Handler(http.server.SimpleHTTPRequestHandler):
            def log_message(self,*_): pass
        server=http.server.ThreadingHTTPServer(("127.0.0.1",0),functools.partial(Handler,directory=str(site)))
        threading.Thread(target=server.serve_forever,daemon=True).start()
        url=f"http://127.0.0.1:{server.server_address[1]}/encrypted.7z"
        assert core.debug("addDirect",{"url":url,"fileName":"encrypted.7z"})=="ok"
        task=core.wait_task("COMPLETED",timeout=30,file_name="encrypted.7z")
        core.action("RowExtract",id=task["id"])
        alert=core.wait_for("password dialog",lambda: password_alert(core),30)
        core.check("password field hidden", bool(alert.get("inputSecret")))
        core.action("AlertText",kind=ALERT["ARCHIVE_PASSWORD"],text="fixture-wrong")
        core.action("AlertConfirm",kind=ALERT["ARCHIVE_PASSWORD"],checked=False)
        core.pump(1)
        again=core.wait_for("wrong password prompt",lambda: password_alert(core),30)
        core.check("wrong password clear", "wrong" in again.get("hint","").lower(),again.get("hint"))
        output=Path(core.downloads)/"encrypted"
        core.check("no files with wrong password",not output.exists())
        core.action("AlertText",kind=ALERT["ARCHIVE_PASSWORD"],text="fixture-pass")
        core.action("AlertConfirm",kind=ALERT["ARCHIVE_PASSWORD"],checked=False)
        core.wait_for("both files present",lambda:(output/"alpha.txt").is_file() and (output/"beta.txt").is_file(),30)
        core.check("correct password byte exact",(output/"alpha.txt").read_bytes()==(src/"alpha.txt").read_bytes() and (output/"beta.txt").read_bytes()==(src/"beta.txt").read_bytes())
        core.check("archive retained",(Path(core.downloads)/"encrypted.7z").is_file())
        core.check("password not persisted",all(b"fixture-pass" not in p.read_bytes() and b"fixture-wrong" not in p.read_bytes() for p in Path(core.home).glob("*.properties")))
    except Exception as failure:
        core.check("fixture completed", False, repr(failure))
        import traceback
        traceback.print_exc()
    finally:
        if server: server.shutdown(); server.server_close()
        core.finish()
        if dll_dir: dll_dir.close()
if __name__=="__main__": run()
