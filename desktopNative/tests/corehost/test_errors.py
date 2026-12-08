"""Download error cards: 403, 404, 410 and 503 text, action, help, Retry and link refresh
(own local test server, no internet; headless, so no browser is opened)."""
import os
from pathlib import Path
import runpy
import sys
import threading

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from corehost import Core, CheckFailed, ENUMS, sha256_of_file

FORCED = {}


def start_server():
    fixture = runpy.run_path(str(Path(__file__).resolve().parents[2] / "tools" / "testserver" / "server.py"))

    class Handler(fixture["Handler"]):
        def q(self, name, default=None):
            if name == "status":
                for key, code in list(FORCED.items()):
                    if "key=%s&" % key in self.path:
                        return code
            return super().q(name, default)

    server = fixture["make_server"](0)
    server.RequestHandlerClass = Handler
    server.handle_error = lambda request, address: None
    threading.Thread(target=server.serve_forever, daemon=True).start()
    return "http://127.0.0.1:%d" % server.server_port


def card(core, task_id):
    core.action("RowClick", id=task_id)
    core.pump(0.5)
    return core.snapshot("details") or {}


def action_name(code):
    return ENUMS["DetailActionCode"][code]


def check_card(core, details, code, action):
    core.check("%s: a plain summary without the status" % code, details.get("error") and code not in details["error"], details.get("error"))
    core.check("%s: the action is %s" % (code, action), action_name(details.get("errorAction", 0)) == action,
               (action_name(details.get("errorAction", 0)), details.get("errorActionLabel")))
    core.check("%s: help has a title and keeps the status" % code,
               details.get("errorHelpTitle") and code in details.get("errorHelp", ""), (details.get("errorHelpTitle"), details.get("errorHelp")))


def failed(core, base, key, code):
    FORCED[key] = code
    core.debug("addDirect", {"url": "%s/file/1MB.bin?key=%s&x=1" % (base, key), "fileName": key + ".bin"})
    return core.wait_task("ERROR", timeout=90, url_part="key=%s&" % key)


def run():
    base = start_server()
    core = Core("errors")
    refresh = ENUMS["ChoiceDialogKind"].index("LINK_REFRESH_NEEDED")

    def prompts():
        return [c for c in core.rows("choices") if c["kind"] == refresh]

    try:
        core.pump(0.5)

        print("403")
        task = failed(core, base, "e403", "403")
        details = card(core, task["id"])
        check_card(core, details, "403", "OPEN_IN_BROWSER")
        core.check("403: no prompt of any kind", not core.rows("choices"), core.rows("choices"))
        core.action("DetailsAction", code=details["errorAction"], primary=False)
        core.pump(0.5)
        core.check("403: the action opens the link in the browser", task["url"] in core.debug("opened")["links"], core.debug("opened"))

        print("404")
        task = failed(core, base, "e404", "404")
        check_card(core, card(core, task["id"]), "404", "OPEN_IN_BROWSER")

        print("503")
        task = failed(core, base, "e503", "503")
        details = card(core, task["id"])
        check_card(core, details, "503", "RESUME")
        del FORCED["e503"]
        core.action("DetailsAction", code=details["errorAction"], primary=False)
        done = core.wait_task("COMPLETED", timeout=60, task_id=task["id"])
        core.check("503: Retry completes the same task", os.path.getsize(os.path.join(done["destinationPath"], done["fileName"])) == 1 << 20)

        print("410 during a download")
        core.debug("addDirect", {"url": "%s/file/8MB.bin?key=e410&throttle=384" % base, "fileName": "e410.bin"})
        task = core.wait_task("DOWNLOADING", timeout=20, url_part="key=e410&")
        core.wait_for("partial bytes", lambda: core.task(task_id=task["id"])["downloadedBytes"] > 512 * 1024, 20)
        core.action("Pause", id=task["id"])
        core.wait_task("PAUSED", timeout=15, task_id=task["id"])
        FORCED["e410"] = "410"
        core.action("Resume", id=task["id"])
        core.wait_task("ERROR", timeout=60, task_id=task["id"])
        core.wait_for("the refresh prompt", prompts, 15)
        core.action("ChoiceDismiss", kind=refresh)
        core.wait_for("the prompt closed", lambda: not prompts(), 10)
        details = card(core, task["id"])
        check_card(core, details, "410", "REFRESH_LINK")
        core.action("Resume", id=task["id"])
        core.wait_for("Resume reopens the prompt", prompts, 15)
        core.check("410: Resume reopens the refresh prompt", prompts())
        core.action("ChoiceDismiss", kind=refresh)
        core.wait_for("the prompt closed again", lambda: not prompts(), 10)
        core.action("DetailsAction", code=details["errorAction"], primary=False)
        core.pump(1.0)
        core.check("410: Refresh link keeps the task and its bytes",
                   core.task(task_id=task["id"]) and core.task(task_id=task["id"])["downloadedBytes"] > 0, core.task(task_id=task["id"]))
    except CheckFailed as failure:
        core.check(str(failure), False)
        print(core.log_text()[-3000:])
    core.finish()


if __name__ == "__main__":
    run()
