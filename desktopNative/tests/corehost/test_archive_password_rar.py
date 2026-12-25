"""Password-protected RAR synthetic fixture (libarchive public upstream, pinned).
Fetch separately from:
https://github.com/libarchive/libarchive/blob/2d3a853910193791ca11e71784542603e17f4924/libarchive/test/test_read_format_rar_encryption_data.rar.uu
UU-decode it into a local file, and pass FJ_ENCRYPTED_RAR_FIXTURE. Not bundled.
"""
import functools
import hashlib
import http.server
import os
from pathlib import Path
import shutil
import subprocess
import threading
import corehost as host
from corehost import Core
from test_archives7z import seven_zip, password_alert
from test_bridge import ALERT

def run():
    source = Path(os.environ["FJ_ENCRYPTED_RAR_FIXTURE"]).resolve(strict=True)
    assert hashlib.sha256(source.read_bytes()).hexdigest() == "84ba9afcf0673aab0d1421d931e76a19294b12117483879c4b58598d3d71e83e"
    stage = Path(os.environ["FJ_BRIDGE_TEST_CORE"]).resolve(strict=True)
    dll_dir = os.add_dll_directory(str(stage.parent)) if os.name == "nt" else None
    host.dll_path = lambda release=False: str(stage)
    tool = seven_zip()
    assert tool
    core = Core("encrypted-rar")
    server = None
    try:
        work=Path(core.work)
        expected=work/"expected"; expected.mkdir()
        site=work/"site"; site.mkdir()
        archive=site/"encrypted.rar"
        shutil.copyfile(source,archive)
        subprocess.run([tool,"x","-p12345678","-y","-o"+str(expected),str(archive)],check=True,stdout=subprocess.DEVNULL)
        assert sorted(p.name for p in expected.iterdir())==["bar.txt","foo.txt"]
        class Handler(http.server.SimpleHTTPRequestHandler):
            def log_message(self,*_): pass
        server=http.server.ThreadingHTTPServer(("127.0.0.1",0),functools.partial(Handler,directory=str(site)))
        threading.Thread(target=server.serve_forever,daemon=True).start()
        url=f"http://127.0.0.1:{server.server_address[1]}/encrypted.rar"
        assert core.debug("addDirect",{"url":url,"fileName":"encrypted.rar"})=="ok"
        task=core.wait_task("COMPLETED",timeout=30,file_name="encrypted.rar")
        core.action("RowExtract",id=task["id"])
        alert=core.wait_for("password dialog",lambda: password_alert(core),30)
        core.check("RAR password input hidden", bool(alert.get("inputSecret")))
        core.action("AlertText",kind=ALERT["ARCHIVE_PASSWORD"],text="fixture-wrong")
        core.action("AlertConfirm",kind=ALERT["ARCHIVE_PASSWORD"],checked=False)
        core.pump(1)
        again=core.wait_for("wrong password prompt",lambda: password_alert(core),30)
        core.check("wrong password clear", "wrong" in again.get("hint","").lower(),again.get("hint"))
        output=Path(core.downloads)/"encrypted"
        core.check("no files with wrong password",not output.exists())
        core.action("AlertText",kind=ALERT["ARCHIVE_PASSWORD"],text="12345678")
        core.action("AlertConfirm",kind=ALERT["ARCHIVE_PASSWORD"],checked=False)
        core.wait_for("both files present",lambda:(output/"foo.txt").is_file() and (output/"bar.txt").is_file(),30)
        core.check("RAR correct password byte exact",all((output/n).read_bytes()==(expected/n).read_bytes() for n in ["foo.txt","bar.txt"]))
        core.check("archive retained",(Path(core.downloads)/"encrypted.rar").is_file())
        core.check("password not persisted",all(b"12345678" not in p.read_bytes() and b"fixture-wrong" not in p.read_bytes() for p in Path(core.home).glob("*.properties")))
    except Exception as failure:
        core.check("fixture completed", False, repr(failure))
        import traceback
        traceback.print_exc()
    finally:
        if server: server.shutdown(); server.server_close()
        core.finish()
        if dll_dir: dll_dir.close()

if __name__=="__main__": run()
