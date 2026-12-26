"""Exercise the three independent preferences in a fresh local test profile and on restart."""
import json
import os
from pathlib import Path
import subprocess
import sys

os.environ["FETCHJET_TORRENT_LOCAL_ONLY"] = "1"
from corehost import Core
from test_settings import nav, row, open_page

NAME = "torrent-connectivity-settings"
KEYS = ("torrentPortMapping", "torrentDht", "torrentLocalDiscovery")


def open_torrent(core):
    core.action("OpenSettings")
    core.pump(0.5)
    core.debug("sections", {"all": "true"})
    core.pump(0.4)
    titles = [s.get("title") for s in nav(core).get("sections", [])]
    open_page(core, titles.index(core.strings()["sectionTorrent"]))


def checked(core):
    items = tuple(row(core, key) for key in KEYS)
    assert all(item.get("id") == key for item, key in zip(items, KEYS)), items
    return tuple(item.get("checked", False) for item in items)


def verify_restart():
    core = Core(NAME, fresh=False)
    try:
        open_torrent(core)
        core.check("all three independent choices restored", checked(core) == (True, False, True), checked(core))
        if not core.failures:
            print("FRESH PROCESS: preferences restored exactly", flush=True)
    finally:
        core.finish()


def run():
    core = Core(NAME)
    try:
        open_torrent(core)
        core.check("mapping and local discovery off, DHT on", checked(core) == (False, True, False), checked(core))
        for key, on, expected in zip(KEYS, (True, False, True), ((True, True, False), (True, False, False), (True, False, True))):
            core.action("SettingToggle", id=key, on=on)
            core.pump(0.5)
            core.check(key + " independently selectable", checked(core) == expected, checked(core))
        files = list(Path(core.home).rglob("torrent-connectivity.json"))
        core.check("preferences persisted in one non-secret file", len(files) == 1, files)
        if len(files) == 1:
            core.check("persisted values exact", json.loads(files[0].read_text()) ==
                       {"portMapping": True, "dht": False, "localDiscovery": True})
        core.check("no native crash", not core.crash_text(), core.crash_text())
    finally:
        core.shutdown()
    result = subprocess.run([sys.executable, __file__, "--restart"], check=False, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    print(result.stdout, flush=True)
    assert "FRESH PROCESS: preferences restored exactly" in result.stdout, result.stdout
    sys.exit(1 if core.failures or result.returncode else 0)


if __name__ == "__main__":
    if "--restart" in sys.argv:
        verify_restart()
    else:
        run()
