"""Opt-in native handoff. Only three small, pinned public Apache-2.0 files."""
import hashlib
import json
import os
import subprocess
import sys
import tempfile
from pathlib import Path

from corehost import Core

REPO = "sentence-transformers/all-MiniLM-L6-v2"
REV = "962c8cb905fce1ec0dc137846db4772f59a3c810"
SCOPE = REPO + "@" + REV
ROOT = "https://huggingface.co/" + REPO
# Provider Git blob IDs from the pinned listing. These are not bare file hashes.
FILES = {
    "config.json": (612, "72b987fd805cfa2b58c4c8c952b274a11bfd5a00"),
    "tokenizer.json": (466247, "cb202bfe2e3c98645018a6d12f182a434c9d3e02"),
    "tokenizer_config.json": (350, "c79f2b6a0cea6f4b564fed1938984bace9d30ff0"),
}


def submit(c):
    def add():
        return c.snapshot("add")

    def choose(key, scope=SCOPE):
        c.action("ModelChoice", scope=scope, key=key)
        c.pump(.3)
        return add()

    c.action("SetLanguage", choice="en")
    c.pump(.5)
    for cancel in (True, False):
        c.action("ShowAddDialog", show=True)
        c.pump(.4)
        assert not add().get("modelScope")
        c.action("SetUrl", text=ROOT + "/tree/" + REV)
        c.pump(.6)
        c.action("StartDownload")
        c.wait_for("pinned public metadata", lambda: add().get("modelScope") == SCOPE, 25)
        assert not choose("../x").get("primaryEnabled")
        assert not choose("config.json", REPO + "@" + "0" * 40).get("primaryEnabled")
        for name in FILES:
            choose(name)
        review = choose(":review")
        assert review["modelReview"] and review["modelAction"] == ":download"
        assert sorted(x["key"] for x in review["modelRows"]) == sorted(FILES)
        assert "467209 B" in review["modelSummary"]
        choose(":download", SCOPE + "x")
        assert not c.tasks()
        if cancel:
            titles = set()
            for lang in "ar de es fa fr hi id it ja ko pt ru tr zh en".split():
                c.action("SetLanguage", choice=lang)
                c.pump(.65)
                a = add()
                assert a["modelScope"] == SCOPE and a["modelReview"]
                assert sorted(x["key"] for x in a["modelRows"]) == sorted(FILES)
                assert a["modelRows"][0]["group"] and not any(x.get("group") for x in a["modelRows"][1:])
                assert "467209" in a["modelSummary"]
                titles.add(a["modelTitle"])
                print(lang, a["modelTitle"], a["modelSummary"])
            assert len(titles) == 15
            c.action("ShowAddDialog", show=False)
            c.pump(.5)
            choose(":download")
            assert not c.tasks() and not list(Path(c.downloads).iterdir())
            print("PASS stale revision, unsafe key, cancel, stale confirmation")
    blocker = Path(c.home, "tasks_cache.json.tmp")
    blocker.mkdir()
    try:
        choose(":download")
        c.wait_for("save error", lambda: "Check storage" in add().get("modelSummary", ""), 8)
        assert not c.tasks() and not list(Path(c.downloads).iterdir())
        print("PASS failed commit leaves no batch or folder")
    finally:
        blocker.rmdir()
    for _ in range(2):
        c.action("ModelChoice", scope=SCOPE, key=":download")


def check(c):
    for name in FILES:
        t = c.wait_task("COMPLETED", file_name=name, timeout=40)
        assert t["url"] == ROOT + "/resolve/" + REV + "/" + name
    assert len(c.tasks()) == 3
    folder, = Path(c.downloads).iterdir()
    assert not folder.is_symlink() and sorted(x.name for x in folder.iterdir()) == sorted(FILES)
    cache = Path(c.home, "tasks_cache.json")

    def committed():
        rows = json.loads(cache.read_text())
        return rows if len(rows) == 3 and all(x["status"] == "COMPLETED" for x in rows) else None

    c.wait_for("completed cache", committed, 10)
    batch = committed()
    group, = {x["playlistId"] for x in batch}
    assert group.startswith("hf-") and sorted(x["fileName"] for x in batch) == sorted(FILES)
    for row in batch:
        name = row["fileName"]
        n, blob = FILES[name]
        assert row["modelRoot"] == row["destinationPath"] == str(folder)
        assert row["modelRelative"] == name and row["playlistTitle"] == REPO + " · " + REV[:12]
        data = (folder / name).read_bytes()
        assert len(data) == row["modelBytes"] == row["downloadedBytes"] == n
        assert hashlib.sha1(b"blob %d" % n + bytes(1) + data).hexdigest() == row["modelBlob"] == blob
    return [group, str(folder), sorted(x["id"] for x in batch)]


if __name__ == "__main__":
    if os.environ.get("FJ_HF4_PUBLIC") != "1":
        raise SystemExit("Set FJ_HF4_PUBLIC=1 to download the three pinned files")
    if len(sys.argv) == 1:
        with tempfile.TemporaryDirectory() as temp:
            for phase in ("submit", "restore"):
                subprocess.run([sys.executable, __file__, phase], check=True, timeout=140,
                               env=dict(os.environ, FJ_CORE_WORK=temp))
    else:
        restore = sys.argv[1] == "restore"
        core = Core("hf4", fresh=False)
        try:
            state = Path(core.work, "identity.json")
            if not restore:
                submit(core)
            identity = check(core)
            if restore:
                assert json.loads(state.read_text()) == identity
            else:
                state.write_text(json.dumps(identity))
            print("PASS", sys.argv[1], identity)
        finally:
            core.shutdown()
