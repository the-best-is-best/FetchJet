import ctypes
import json
import os
import subprocess
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from corehost import Core, CheckFailed, DEFAULT_WORK, ENUMS, SERVER, dll_path
from test_bridge import ORIGIN, EDGE, PORT, ALERT, request

BUSY = "This file is already downloading"
IN_LIST = "This item is already in your download queue"
STATE = os.path.join(DEFAULT_WORK, "samelink.json")
SLOW = SERVER + "/file/A.zip?size=2MB&throttle=20"
EFFECT = {name: index for index, name in enumerate(ENUMS["EffectKind"])}


def pair(core):
    headers = {"X-FetchJet": "1", "Origin": ORIGIN, "User-Agent": EDGE, "X-FetchJet-Ext": "3.8.0"}
    asked = {}

    def allow():
        if core.rows("alerts") and not asked:
            asked["done"] = True
            core.action("AlertDismiss", kind=ALERT["BRIDGE_PAIRING"], fromScrim=False)

    answer = request(core, "POST", "/pair", {**headers, "X-FetchJet-Pairing": "1"}, {}, timeout=30, while_waiting=allow)
    headers["X-FetchJet-Token"] = answer.json()["token"]
    return headers


def click(core, headers, url, **extra):
    config = request(core, "GET", "/config", headers).json()
    return request(core, "POST", "/handoff", headers, {
        "instance": config["handoffInstance"], "id": f"{time.time_ns() // 1_000_000}:click", "action": "submit",
        "request": {"url": url, "fileName": "A.zip", **extra},
    })


def toast(core):
    shell = core.snapshot("shell") or {}
    return shell.get("toastText", "") if shell.get("toastShown") else ""


def shown_existing(core, name, task_id, status, message):
    try:
        core.wait_for("toast", lambda: toast(core) == message, 8)
    except CheckFailed:
        pass
    core.check(name + ": the message", toast(core) == message, toast(core))
    core.check(name + ": no Add dialog", not (core.snapshot("add") or {}).get("visible", False))
    core.check(name + ": exactly one task", len(core.tasks()) == 1, core.tasks())
    core.check(name + ": state untouched", core.task(task_id=task_id)["status"] in status, core.task(task_id=task_id)["status"])
    core.check(name + ": the window comes forward", any(e.get("kind", 0) == EFFECT["SHOW_WINDOW"] for e in core.take_effects()))
    chrome = core.snapshot("chrome") or {}
    core.check(name + ": the list is asked to show the task", chrome.get("focusRow", 0) > 0 and chrome.get("focusRev", 0) > revealed[0], chrome)
    revealed[0] = chrome.get("focusRev", 0)
    core.check(name + ": the row is highlighted", chrome.get("focusId") == task_id, chrome.get("focusId"))
    core.wait_for("toast gone", lambda: not toast(core), 15)


def opens_add(core, name, url):
    click(core, headers_box[0], url)
    core.pump(1.0)
    add = core.snapshot("add") or {}
    core.check(name + ": the usual Add dialog", add.get("visible") and add.get("url") == url, (add.get("visible"), add.get("url")))
    core.check(name + ": no second task yet", len(core.tasks()) == 1, len(core.tasks()))
    core.action("ShowAddDialog", show=False)
    core.pump(0.3)


headers_box = [None]
revealed = [0]
bridge = {"bridge": True, "bridgePort": PORT}


def run():
    core = Core("samelink", config=bridge)
    core.pump(1.5)
    headers = headers_box[0] = pair(core)
    core.pump(1.0)

    print("running")
    click(core, headers, SLOW, direct=True)
    task_id = core.wait_task("DOWNLOADING", timeout=20, url_part="A.zip")["id"]
    core.wait_for("no toast", lambda: not toast(core), 15)
    core.take_effects()
    click(core, headers, SLOW)
    shown_existing(core, "same link while running", task_id, ["DOWNLOADING", "CONNECTING"], BUSY)
    click(core, headers, SLOW, direct=True)
    shown_existing(core, "same direct link while running", task_id, ["DOWNLOADING", "CONNECTING"], BUSY)

    print("other links")
    opens_add(core, "same file name, another link", SLOW + "&key=other")
    opens_add(core, "path differs in case", SLOW.replace("/A.zip", "/a.zip"))
    opens_add(core, "query differs in case", SLOW.replace("size=2MB", "size=2mb"))

    print("paused")
    core.action("Pause", id=task_id)
    core.wait_task("PAUSED", timeout=15, task_id=task_id)
    core.pump(1.0)
    click(core, headers, SLOW)
    shown_existing(core, "same link while paused", task_id, ["PAUSED"], IN_LIST)

    print("after a full restart")
    core.action("Resume", id=task_id)
    core.wait_task("DOWNLOADING", timeout=20, task_id=task_id)
    core.pump(2.0)
    with open(STATE, "w", encoding="utf-8") as handle:
        json.dump({"task": task_id, "headers": headers}, handle)
    core.finish()


def prepare(core):
    dll = ctypes.CDLL(dll_path(os.environ.get("FJ_TEST_RELEASE") == "1"))
    dll.fj_prepare.argtypes = [ctypes.c_char_p]
    dll.fj_prepare.restype = ctypes.c_void_p
    dll.fj_prepare(json.dumps({"home": core.home, "downloads": core.downloads, "kind": "development", "bridge": False,
                               "automaticDownloads": False, "args": [SLOW]}).encode("utf-8"))


def restarted():
    with open(STATE, encoding="utf-8") as handle:
        saved = json.load(handle)
    task_id = saved["task"]
    headers_box[0] = saved["headers"]
    revealed[0] = 0
    core = Core("samelink", fresh=False, config={**bridge, "args": [SLOW]}, before_start=prepare)
    core.pump(0.2)
    status = core.task(task_id=task_id)["status"]
    shown_existing(core, "link that starts the app", task_id, [status], IN_LIST if status == "PAUSED" else BUSY)
    headers = headers_box[0]
    click(core, headers, SLOW)
    shown_existing(core, "same link after the restart", task_id, [status], IN_LIST if status == "PAUSED" else BUSY)
    print("  status after the restart: " + status)
    print("finished file")
    done = SERVER + "/file/1MB.bin?key=done"
    click(core, headers, done, direct=True, fileName="done.bin")
    core.wait_task("COMPLETED", timeout=40, url_part="key=done")
    core.pump(0.5)
    count = len(core.tasks())
    kind = ENUMS["ChoiceDialogKind"].index("FILE_CONFLICT")

    def asked(name):
        click(core, headers, done, fileName="done.bin")
        core.pump(1.0)
        choices = core.rows("choices")
        core.check(name + ": asks about the existing file", any(row.get("kind") == kind for row in choices), choices)
        core.check(name + ": no Add dialog", not (core.snapshot("add") or {}).get("visible", False))
        core.check(name + ": nothing new queued yet", len(core.tasks()) == count, len(core.tasks()))

    asked("finished link, cancel")
    core.action("ChoiceDismiss", kind=kind)
    core.pump(0.5)
    core.check("cancel adds nothing", len(core.tasks()) == count and not core.rows("choices"), core.rows("choices"))
    asked("finished link, save a copy")
    core.action("ChoicePrimary", kind=kind)
    core.wait_for("the copy", lambda: len(core.tasks()) == count + 1 and all(t["status"] == "COMPLETED" for t in core.tasks() if "key=done" in t["url"]), 40)
    names = sorted(t["fileName"] for t in core.tasks() if "key=done" in t["url"])
    core.check("save a copy downloads a second file", names == ["done (1).bin", "done.bin"], names)
    count += 1
    asked("finished link, replace")
    core.action("ChoiceSecondary", kind=kind)
    core.pump(3.0)
    names = sorted(t["fileName"] for t in core.tasks() if "key=done" in t["url"])
    core.check("replace keeps the number of tasks", len(names) == 2, names)
    core.finish()


if __name__ == "__main__":
    if len(sys.argv) > 1:
        run() if sys.argv[1] == "first" else restarted()
    else:
        sys.exit(max(subprocess.call([sys.executable, __file__, phase]) for phase in ("first", "second")))
