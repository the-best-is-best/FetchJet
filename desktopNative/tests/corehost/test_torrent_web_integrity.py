import os
import sys
import time
from pathlib import Path

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from test_torrent import Seeder, TORRENT_DLL, SEED_EXE, find_file
from corehost import Core, sha256_of_file


def run():
    assert os.path.isfile(TORRENT_DLL) and os.path.isfile(SEED_EXE), "local torrent test tools required"
    core=Core("torrent-web-integrity-"+str(time.time_ns()),fresh=False)
    seeders=[]
    try:
        core.pump(0.5)
        def seed_and_start(name,corrupt):
            folder=Path(core.work)/name
            folder.mkdir()
            p=Seeder("dir="+str(folder),"out="+str(folder/(name+".torrent")),"name="+name,
                     "files=payload.bin:1048576","piece=65536","web=1","peer=0")
            seeders.append(p)
            info=p.ready()
            assert info,p.lines[-5:]
            source=folder/name/"payload.bin"
            expected=sha256_of_file(source)
            if corrupt:
                raw=bytearray(source.read_bytes());raw[0]^=0xff;source.write_bytes(raw)
                assert sha256_of_file(source)!=expected
            torrent=info["torrent"]
            core.action("ShowAddDialog",show=False);core.pump(0.2)
            core.action("SetUrl",text=torrent);core.action("ShowAddDialog",show=True)
            core.wait_for("torrent start enabled",lambda:(core.snapshot("add") or {}).get("primaryEnabled") and len(core.rows("addTorrentFiles"))>0,30)
            core.action("StartDownload")
            task=core.wait_for("torrent task",lambda:core.task(url_part=Path(torrent).name),30)
            return task,expected,p
        good,expected,_=seed_and_start("valid-webseed",False)
        finished=core.wait_task("COMPLETED",timeout=60,task_id=good["id"])
        path=find_file(core.downloads,"valid-webseed/payload.bin")
        assert path and sha256_of_file(path)==expected
        print("Valid local web-seeded torrent saved exact bytes",flush=True)
        bad,expected,p=seed_and_start("bad-webseed",True)
        core.wait_for("webseed actually served data",lambda:any(line.startswith("GET ") for line in p.lines),30)
        core.pump(8.0)
        result=core.task(task_id=bad["id"])
        assert result is not None
        wrong=find_file(core.downloads,"bad-webseed/payload.bin")
        assert result["status"]!="COMPLETED", (result["status"],sha256_of_file(wrong) if wrong else None,expected)
        print("Same-length corrupted webseed actually fetched; torrent not reported complete",flush=True)
        core.action("Remove",id=bad["id"]);core.pump(0.2)
        core.action("ConfirmRemove",deleteFiles=True)
        core.wait_for("damaged task removed",lambda:core.task(task_id=bad["id"]) is None,20)
    finally:
        core.shutdown()
        for p in seeders:p.stop()


if __name__=="__main__":
    run()
