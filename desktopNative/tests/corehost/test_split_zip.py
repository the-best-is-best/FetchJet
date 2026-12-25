"""Exercise ZIP .001 volumes: no partial publication while a volume is missing."""
import functools
import hashlib
import http.server
import os
from pathlib import Path
import random
import subprocess
import threading
import corehost as host
from corehost import Core
from test_archives7z import seven_zip

def run():
    stage=Path(os.environ["FJ_BRIDGE_TEST_CORE"]).resolve(strict=True)
    dll_dir=os.add_dll_directory(str(stage.parent)) if os.name=="nt" else None
    host.dll_path=lambda release=False:str(stage)
    tool=seven_zip()
    assert tool
    core=Core("split-zip")
    server=None
    try:
        work=Path(core.work)
        source=work/"source"; source.mkdir()
        data=random.Random(2512).randbytes(300*1024)
        (source/"noise.bin").write_bytes(data)
        (source/"notes.txt").write_text("synthetic",encoding="utf-8")
        site=work/"site"; site.mkdir()
        subprocess.run([tool,"a","-tzip","-v120k",str(site/"split.zip"),"noise.bin","notes.txt"],cwd=source,check=True,stdout=subprocess.DEVNULL)
        parts=sorted(site.glob("split.zip.*"))
        assert len(parts)>=3
        class Handler(http.server.SimpleHTTPRequestHandler):
            def log_message(self,*_): pass
        server=http.server.ThreadingHTTPServer(("127.0.0.1",0),functools.partial(Handler,directory=str(site)))
        threading.Thread(target=server.serve_forever,daemon=True).start()
        core.action("SettingToggle",id="extractArchives",on=True)
        core.pump(.4)
        output=Path(core.downloads)/"split"
        def add_part(path):
            url=f"http://127.0.0.1:{server.server_address[1]}/{path.name}"
            assert core.debug("addDirect",{"url":url,"fileName":path.name})=="ok"
            core.wait_task("COMPLETED",timeout=40,file_name=path.name)
        add_part(parts[0]); core.pump(3)
        core.check("first ZIP part is not enough",not output.exists())
        for part in parts[1:-1]: add_part(part)
        core.pump(3)
        core.check("one missing ZIP volume blocks extraction",not output.exists())
        add_part(parts[-1])
        core.wait_for("all split ZIP files extracted",lambda:(output/"noise.bin").is_file() and (output/"notes.txt").is_file(),40)
        core.check("ZIP output byte exact",hashlib.sha256((output/"noise.bin").read_bytes()).digest()==hashlib.sha256(data).digest() and (output/"notes.txt").read_text(encoding="utf-8")=="synthetic")
        core.check("all source volumes retained",all((Path(core.downloads)/p.name).is_file() for p in parts))
    except Exception as failure:
        core.check("fixture completed", False, repr(failure))
        import traceback
        traceback.print_exc()
    finally:
        if server: server.shutdown(); server.server_close()
        core.finish()
        if dll_dir: dll_dir.close()
if __name__=="__main__": run()
