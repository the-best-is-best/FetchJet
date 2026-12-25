import os
import sys
import time
from pathlib import Path

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from corehost import Core, server_sha256, sha256_of_file

BASE = "ftp://fj:secret@127.0.0.1:" + os.environ["FJ_FTP_CONTRACT_PORT"]


def run():
    core = Core("ftp-contract-" + str(time.time_ns()), fresh=False)
    try:
        core.pump(0.8)
        def add(link, name):
            assert core.debug("addDirect", {"url": BASE + link, "fileName": name}) == "ok"
            return core.wait_for("queued FTP job", lambda: core.task(url_part=link), 20)
        def completed(task, size):
            result = core.wait_task(["COMPLETED","ERROR"], timeout=120, task_id=task["id"])
            assert result["status"] == "COMPLETED", (result["status"], result.get("error"))
            path = Path(result["destinationPath"]) / result["fileName"]
            assert path.is_file() and sha256_of_file(path) == server_sha256(size)
            return path
        first=add("/first/3MB.bin","shared.bin")
        second=add("/second/4MB.bin","shared.bin")
        a=completed(first,"3MB.bin")
        b=completed(second,"4MB.bin")
        assert a != b, "FTP destination name collision"
        assert sha256_of_file(a) == server_sha256("3MB.bin") and sha256_of_file(b) == server_sha256("4MB.bin")
        print("FTP name collision: two distinct correct files")
        task=add("/pause/16MB.bin","resume.bin")
        core.wait_for("FTP partial data",lambda: int(core.task(task_id=task["id"]).get("downloadedBytes",0))>=128*1024,30)
        core.action("Pause",id=task["id"])
        paused=core.wait_task("PAUSED",timeout=20,task_id=task["id"])
        saved=int(paused["downloadedBytes"])
        assert 0<saved<16*1024*1024
        core.pump(0.8)
        assert int(core.task(task_id=task["id"])["downloadedBytes"])==saved
        core.action("Resume",id=task["id"])
        completed(task,"16MB.bin")
        print("FTP pause/resume: frozen partial then exact final file")
        task=add("/cancel/32MB.bin","cancel.bin")
        core.wait_for("FTP partial before cancel",lambda: int(core.task(task_id=task["id"]).get("downloadedBytes",0))>=128*1024,30)
        core.action("Remove",id=task["id"])
        core.pump(0.3)
        assert core.debug("state")["removeConfirmation"]==task["id"]
        core.action("ConfirmRemove",deleteFiles=True)
        core.wait_for("FTP canceled and removed",lambda: core.task(task_id=task["id"]) is None,20)
        assert not (Path(core.downloads)/"cancel.bin").exists()
        core.wait_for("FTP cancellation scratch removed",lambda: not any(p.is_file() for p in Path(core.work).rglob("*") if "task_"+task["id"] in str(p.parent)),20)
        print("FTP cancellation: no result or partial scratch")
        print("FTP contract 3/3 passed; server digest unsupported by this FTP fixture")
    finally:
        core.shutdown()


if __name__=="__main__":
    run()
