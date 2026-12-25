import os
import sys
import time
from pathlib import Path

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from test_torrent import Seeder, TORRENT_DLL, SEED_EXE, find_file
from corehost import Core, ENUMS, sha256_of_file


def run():
    assert os.path.isfile(TORRENT_DLL) and os.path.isfile(SEED_EXE), "local torrent test tools required"
    core=Core("torrent-contract-"+str(time.time_ns()),fresh=False)
    seeders=[]
    try:
        core.pump(0.5)
        def seed(label,name,size,rate=0):
            folder=Path(core.work)/label
            folder.mkdir()
            p=Seeder("dir="+str(folder),"out="+str(folder/(label+".torrent")),"name="+name,
                    "files=payload.bin:"+str(size),"piece=65536","rate="+str(rate))
            seeders.append(p)
            info=p.ready()
            assert info, p.lines[-5:]
            return folder,info["torrent"]
        def start(torrent,allow_conflict=False):
            core.action("ShowAddDialog",show=False)
            core.pump(0.2)
            core.action("SetUrl",text=torrent)
            core.action("ShowAddDialog",show=True)
            core.wait_for("torrent start enabled",lambda: (core.snapshot("add") or {}).get("primaryEnabled") and len(core.rows("addTorrentFiles"))>0,30)
            core.action("StartDownload")
            def next_step():
                return core.task(url_part=Path(torrent).name) or core.rows("choices") or None
            result=core.wait_for("torrent task or explicit conflict",next_step,30)
            if isinstance(result,list):
                kind=result[0]["kind"]
                assert allow_conflict and kind==ENUMS["ChoiceDialogKind"].index("FILE_CONFLICT"), result
                core.action("ChoicePrimary",kind=kind)
                return core.wait_for("save-as-copy torrent task",lambda: core.task(url_part=Path(torrent).name),30)
            return result
        seed_dir,torrent=seed("resume-seed","ramp-torrent",4*1024*1024,384*1024)
        task=start(torrent)
        core.wait_for("torrent partial",lambda: int((core.task(task_id=task["id"]) or {}).get("downloadedBytes",0))>=128*1024,45)
        core.action("Pause",id=task["id"])
        paused=core.wait_task("PAUSED",timeout=20,task_id=task["id"])
        saved=int(paused["downloadedBytes"])
        assert 0<saved<4*1024*1024
        core.pump(1.2)
        assert int(core.task(task_id=task["id"])["downloadedBytes"])==saved
        core.action("Resume",id=task["id"])
        done=core.wait_task("COMPLETED",timeout=60,task_id=task["id"])
        final=find_file(core.downloads,"ramp-torrent/payload.bin")
        assert final and sha256_of_file(final)==sha256_of_file(seed_dir/"ramp-torrent"/"payload.bin")
        before=sha256_of_file(final)
        print("Torrent pause/resume: saved progress retained and exact final file",flush=True)

        other_dir,other=seed("collision-seed","ramp-torrent",2*1024*1024,0)
        second=start(other,allow_conflict=True)
        result=core.wait_task(["COMPLETED","ERROR"],timeout=60,task_id=second["id"])
        assert os.path.isfile(final) and sha256_of_file(final)==before, "colliding torrent overwrote earlier download"
        if result["status"]=="COMPLETED":
            wanted=sha256_of_file(other_dir/"ramp-torrent"/"payload.bin")
            matches=[p for p in Path(core.downloads).rglob("payload.bin") if p.is_file() and sha256_of_file(p)==wanted]
            assert matches and all(os.path.normcase(str(p))!=os.path.normcase(final) for p in matches)
            print("Torrent collision: second content stored separately, original preserved",flush=True)
        else:
            assert result.get("error"), "collision refusal lacks explanation"
            print("Torrent collision: explained refusal; original preserved",flush=True)

        _,cancel=seed("cancel-seed","cancel-torrent",8*1024*1024,384*1024)
        third=start(cancel)
        core.wait_for("torrent cancel partial",lambda: int((core.task(task_id=third["id"]) or {}).get("downloadedBytes",0))>=128*1024,45)
        core.action("Remove",id=third["id"])
        core.pump(0.3)
        assert core.debug("state")["removeConfirmation"]==third["id"]
        core.action("ConfirmRemove",deleteFiles=True)
        core.wait_for("torrent canceled",lambda: core.task(task_id=third["id"]) is None,25)
        core.wait_for("torrent partial removed",lambda: not find_file(core.downloads,"cancel-torrent/payload.bin"),25)
        print("Torrent cancellation: partial removed",flush=True)
    finally:
        core.shutdown()
        for p in seeders:p.stop()


if __name__=="__main__":
    run()
