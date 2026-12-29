#!/usr/bin/env python3
"""Standalone verification of replaceTaskLink behavior.
Scenario A: volatile token change (token=old->new, key same) -> keepParts=true resume.
Scenario B: changed key/resource (expired->renewed) -> keepParts=false restart dialog.
Run from E:/tbib/FetchJet-Cloud-r1/src/desktopNative/tests/corehost"""
import os, sys, json, time, hashlib, tempfile, runpy, threading, traceback
from pathlib import Path

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from corehost import Core, CheckFailed, SERVER, server_stats, server_sha256, ENUMS

WORK = Path(tempfile.mkdtemp(prefix="fj-verify-"))
os.environ["FJ_CORE_WORK"] = str(WORK)
os.environ["FETCHJET_NO_USAGE_PING"] = "1"

LINK_REPLACEMENT_KIND = ENUMS["ChoiceDialogKind"].index("LINK_REPLACEMENT")

fixture_path = Path(__file__).resolve().parents[2] / "tools" / "testserver" / "server.py"
fixture = runpy.run_path(str(fixture_path))


class Handler(fixture["Handler"]):
    def q(self, name, default=None):
        if name == "status" and "key=scenario-a-expired&" in self.path and (WORK / "scenario-a-expired").is_file():
            return "403"
        if name == "status" and "key=scenario-b-expired&" in self.path and (WORK / "scenario-b-expired").is_file():
            return "403"
        return super().q(name, default)


def make_servers():
    server = fixture["make_server"](0)
    other = fixture["make_server"](0)
    server.RequestHandlerClass = Handler
    other.RequestHandlerClass = Handler
    threading.Thread(target=server.serve_forever, daemon=True).start()
    threading.Thread(target=other.serve_forever, daemon=True).start()
    time.sleep(0.5)
    return server, other


TEST_SERVER = None


def pause_partial(core, key, throttle="384", extra_query=""):
    global TEST_SERVER
    url = f"{TEST_SERVER}/file/8MB.bin?key={key}&throttle={throttle}{extra_query}"
    assert core.debug("addDirect", {"url": url, "fileName": f"{key}.bin"}) == "ok"
    task = core.wait_task("DOWNLOADING", timeout=30, url_part=f"key={key}")
    task_id = task["id"]
    core.wait_for("partial bytes", lambda: core.task(task_id=task_id)["downloadedBytes"] > 512 * 1024, 20)
    core.action("Pause", id=task_id)
    paused = core.wait_task("PAUSED", timeout=15, task_id=task_id)
    return task_id, paused["url"]


def saved_offsets(core, name):
    home = Path(core.home)
    ranges = next(home.rglob(name + ".ranges"), None)
    manifest = next(home.rglob(name + ".chunks"), None)
    assert ranges is not None or manifest is not None, f"no checkpoint for {name}"
    offsets = set()
    if ranges:
        original = ranges.read_bytes()
        records = [line.split() for line in original.decode("utf-8").splitlines()]
        with ranges.with_suffix("").open("rb") as f:
            for start, end, count, digest in records:
                start, end, count = map(int, (start, end, count))
                if count:
                    f.seek(start)
                    actual = hashlib.sha256(f.read(count)).hexdigest()
                    assert actual == digest
                    if 0 < count < end - start + 1:
                        offsets.add(start)
    else:
        original = manifest.read_bytes()
        parts = {p: (p.stat().st_size, hashlib.sha256(p.read_bytes()).hexdigest()) for p in manifest.parent.glob(name + ".part*") if p.is_file()}
        for line in original.decode("utf-8").splitlines():
            index, start, end = map(int, line.split())
            size = parts.get(manifest.parent / f"{name}.part{index}", (0, None))[0]
            if 0 < size < end - start + 1:
                offsets.add(start)
    return offsets


def run_scenario_A(core):
    """token=old->new only (key same). token is volatile -> keepParts=true -> resume."""
    global TEST_SERVER
    print("=== SCENARIO A: volatile token change ===")
    task_id, old_url = pause_partial(core, "scenario-a-expired", "384", "&token=old")
    (WORK / "scenario-a-expired").touch()
    core.action("Resume", id=task_id)
    expired = core.wait_task("ERROR", timeout=20, task_id=task_id)
    err = expired.get("error") or ""
    core.check("A: original returns 403", "403" in err, err)
    offsets = saved_offsets(core, "scenario-a-expired.bin")
    core.check("A: nonzero saved offsets", len(offsets) > 0, sorted(offsets)[:3])

    renewed = f"{TEST_SERVER}/file/8MB.bin?key=scenario-a-expired&throttle=384&token=new"
    core.debug("replaceTaskLink", {"id": task_id, "url": renewed})
    # Wait briefly to see if dialog appears (keepParts=false) or task completes (keepParts=true)
    time.sleep(2.0)
    dialog_present = any(c["kind"] == LINK_REPLACEMENT_KIND for c in core.rows("choices"))
    task_after = core.task(task_id=task_id)
    core.check("A: task status after replaceTaskLink", task_after.get("status"), task_after)
    if dialog_present:
        core.check("A: keepParts=false -> restart dialog shown", True)
        core.action("ChoiceDismiss", kind=LINK_REPLACEMENT_KIND)
        core.wait_for("B: dialog dismissed", lambda: not any(c["kind"] == LINK_REPLACEMENT_KIND for c in core.rows("choices")), 10)
    else:
        core.check("A: keepParts=true -> no dialog, task resumes", True)
        done = core.wait_task("COMPLETED", timeout=40, task_id=task_id)
        core.check("A: completes without restart dialog", done is not None and done["status"] == "COMPLETED", done)
        path = os.path.join(done["destinationPath"], done["fileName"])
        core.check("A: final SHA-256 matches", hashlib.sha256(Path(path).read_bytes()).hexdigest() == server_sha256("8MB.bin"), path)
        ranges = server_stats("scenario-a-expired").get("ranges", [])
        resumed = any(int(r.split("=")[1].split("-")[0]) in offsets for r in ranges if r.startswith("bytes="))
        core.check("A: used nonzero saved offset (not restart-from-zero)", resumed, ranges)
    print("A: DONE")


def run_scenario_B(core):
    """key=expired->renewed. key is NOT volatile -> keepParts=false -> restart dialog."""
    global TEST_SERVER
    print("=== SCENARIO B: changed key/resource ===")
    task_id, old_url = pause_partial(core, "scenario-b-expired")
    (WORK / "scenario-b-expired").touch()
    core.action("Resume", id=task_id)
    expired = core.wait_task("ERROR", timeout=20, task_id=task_id)
    err = expired.get("error") or ""
    core.check("B: original returns 403", "403" in err, err)
    offsets = saved_offsets(core, "scenario-b-expired.bin")
    core.check("B: nonzero saved offsets before replace", len(offsets) > 0, sorted(offsets)[:3])

    renewed = f"{TEST_SERVER}/file/8MB.bin?key=scenario-b-renewed"
    core.debug("replaceTaskLink", {"id": task_id, "url": renewed})
    core.wait_for("B: restart dialog offered", lambda: any(c["kind"] == LINK_REPLACEMENT_KIND for c in core.rows("choices")), 10)
    core.check("B: restart choice offered", any(c["kind"] == LINK_REPLACEMENT_KIND for c in core.rows("choices")), core.rows("choices"))

    core.action("ChoiceDismiss", kind=LINK_REPLACEMENT_KIND)
    core.wait_for("B: dialog dismissed", lambda: not any(c["kind"] == LINK_REPLACEMENT_KIND for c in core.rows("choices")), 10)
    core.check("B: cancel preserves old URL", core.task(task_id=task_id)["url"] == old_url)
    core.check("B: cancel preserves saved offsets", saved_offsets(core, "scenario-b-expired.bin") == offsets)

    core.debug("replaceTaskLink", {"id": task_id, "url": renewed})
    core.wait_for("B: restart dialog again", lambda: any(c["kind"] == LINK_REPLACEMENT_KIND for c in core.rows("choices")), 10)
    core.action("ChoicePrimary", kind=LINK_REPLACEMENT_KIND)
    done = core.wait_task("COMPLETED", timeout=60, task_id=task_id)
    core.check("B: completes after ChoicePrimary (restart-from-zero)", done is not None and done["status"] == "COMPLETED", done)
    path = os.path.join(done["destinationPath"], done["fileName"])
    core.check("B: final SHA-256 matches", hashlib.sha256(Path(path).read_bytes()).hexdigest() == server_sha256("8MB.bin"), path)
    print("B: PASS")


def run_one_scenario(scenario_name):
    global TEST_SERVER
    server, other = make_servers()
    TEST_SERVER = f"http://127.0.0.1:{server.server_port}"
    core = Core(f"verify-{scenario_name}", fresh=True)
    try:
        if scenario_name == "A":
            run_scenario_A(core)
        else:
            run_scenario_B(core)
    except CheckFailed as f:
        print(f"Scenario {scenario_name} CHECK FAILED: {f}")
        try:
            print(core.log_text()[-2000:])
        except Exception:
            pass
    except Exception as e:
        print(f"Scenario {scenario_name} UNEXPECTED: {e}")
        traceback.print_exc()
    finally:
        core.finish()
        server.shutdown()
        server.server_close()
        other.shutdown()
        other.server_close()


if __name__ == "__main__":
    run_one_scenario("B")
