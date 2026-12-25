import hashlib
import json
import os
from pathlib import Path
import runpy
import subprocess
import sys
import tempfile
import threading

from corehost import Core, CheckFailed, ENUMS, SERVER, server_sha256, server_stats, sha256_of_file


def pause_partial(core, key, query=""):
    url = f"{SERVER}/file/8MB.bin?key={key}&throttle=384{query}"
    assert core.debug("addDirect", {"url": url, "fileName": f"{key}.bin"}) == "ok"
    task = core.wait_task("DOWNLOADING", timeout=20, url_part=f"key={key}")
    task_id = task["id"]
    core.wait_for("partial bytes", lambda: core.task(task_id=task_id)["downloadedBytes"] > 512 * 1024, 20)
    core.action("Pause", id=task_id)
    return core.wait_task("PAUSED", timeout=15, task_id=task_id)


def verify_resumed_file(core, task_id, expected):
    core.action("Resume", id=task_id)
    task = core.wait_task("COMPLETED", timeout=45, task_id=task_id)
    path = os.path.join(task["destinationPath"], task["fileName"])
    core.check("resumed file matches the expected SHA-256", sha256_of_file(path) == expected)


def saved_checkpoint(core, name):
    home=Path(core.home)
    ranges=next(home.rglob(name + ".ranges"),None)
    manifest=next(home.rglob(name + ".chunks"),None)
    assert ranges is not None or manifest is not None, "no saved range checkpoint"
    offsets=set()
    if ranges is not None:
        data=ranges.with_suffix("")
        original=ranges.read_bytes()
        records=[line.split() for line in original.decode("utf-8").splitlines()]
        saved=[]
        with data.open("rb") as f:
            for start,end,count,digest in records:
                start,end,count=map(int,(start,end,count))
                if count:
                    f.seek(start)
                    actual=hashlib.sha256(f.read(count)).hexdigest()
                    assert actual==digest, "saved range bytes do not match journal"
                    saved.append((start,count,digest))
                if 0<count<end-start+1:
                    offsets.add(start+count)
        def unchanged():
            if not ranges.is_file() or not data.is_file() or ranges.read_bytes()!=original:
                return False
            with data.open("rb") as f:
                for start,count,digest in saved:
                    f.seek(start)
                    if hashlib.sha256(f.read(count)).hexdigest()!=digest:return False
            return True
    else:
        original=manifest.read_bytes()
        parts={part: (part.stat().st_size,sha256_of_file(part)) for part in manifest.parent.glob(name+".part*") if part.is_file()}
        for line in original.decode("utf-8").splitlines():
            index,start,end=map(int,line.split())
            size=parts.get(manifest.parent/f"{name}.part{index}",(0,None))[0]
            if 0<size<end-start+1:offsets.add(start+size)
        def unchanged():
            return manifest.is_file() and manifest.read_bytes()==original and all(
                part.is_file() and (part.stat().st_size,sha256_of_file(part))==value for part,value in parts.items()
            )
    assert offsets, "fixture must pause with at least one partially saved range"
    return offsets,unchanged



def replacement_test(core):
    task = pause_partial(core, "expired")
    task_id = task["id"]
    Path(os.environ["FJ_REPLACEMENT_EXPIRED"]).touch()
    core.action("Resume", id=task_id)
    expired = core.wait_task("ERROR", timeout=20, task_id=task_id)
    core.check("the original URL has expired", "403" in (expired.get("error") or ""), expired)
    offsets,unchanged = saved_checkpoint(core,"expired.bin")

    kind = ENUMS["ChoiceDialogKind"].index("LINK_REPLACEMENT")
    changed = SERVER + "/file/8MB.bin?key=changed&base=16&v=2"
    invalid = SERVER + "/file/8MB.bin?key=invalid&status=404"
    core.debug("replaceTaskLink", {"id": task_id, "url": invalid})
    core.wait_for("invalid candidate was probed", lambda: server_stats("invalid").get("requests", 0) > 0, 10)
    core.pump(0.2)
    core.check("invalid candidate leaves the old URL and parts", core.task(task_id=task_id)["url"] == task["url"] and
               unchanged())

    core.debug("replaceTaskLink", {"id": task_id, "url": changed})
    core.wait_for("an explicit restart choice", lambda: any(c["kind"] == kind for c in core.rows("choices")), 10)
    core.action("ChoiceDismiss", kind=kind)
    core.wait_for("restart dismissed", lambda: not any(c["kind"] == kind for c in core.rows("choices")), 10)
    core.check("cancel preserves the old URL and parts", core.task(task_id=task_id)["url"] == task["url"] and
               unchanged())

    same_tag_other_origin = os.environ["FJ_REPLACEMENT_OTHER"] + "/file/8MB.bin?key=other&base=16"
    core.debug("replaceTaskLink", {"id": task_id, "url": same_tag_other_origin})
    core.wait_for("the same ETag on another origin still requires a restart",
                  lambda: any(c["kind"] == kind for c in core.rows("choices")), 10)
    core.action("ChoiceDismiss", kind=kind)
    core.wait_for("other-origin replacement dismissed", lambda: not any(c["kind"] == kind for c in core.rows("choices")), 10)

    no_length = SERVER + "/file/8MB.bin?key=no-length&chunked=1"
    core.debug("replaceTaskLink", {"id": task_id, "url": no_length})
    core.wait_for("a link with no Content-Length can restart",
                  lambda: any(c["kind"] == kind for c in core.rows("choices")), 10)
    core.action("ChoiceDismiss", kind=kind)
    core.wait_for("unknown-length replacement dismissed", lambda: not any(c["kind"] == kind for c in core.rows("choices")), 10)

    renewed = SERVER + "/file/8MB.bin?key=renewed"
    core.debug("replaceTaskLink", {"id": task_id, "url": renewed})
    done = core.wait_task("COMPLETED", timeout=40, task_id=task_id)
    core.check("the replacement keeps the task ID, name and destination", done["url"] == renewed and
               done["fileName"] == task["fileName"] and done["destinationPath"] == task["destinationPath"], done)
    path = os.path.join(done["destinationPath"], done["fileName"])
    core.check("valid pieces resumed at their saved offsets", any(
        int(value.split("=")[1].split("-")[0]) in offsets for value in server_stats("renewed").get("ranges", [])
    ), offsets)
    core.check("replacement file matches SHA-256", sha256_of_file(path) == server_sha256("8MB.bin"))

    other = pause_partial(core, "restart")
    core.debug("replaceTaskLink", {"id": other["id"], "url": changed})
    core.wait_for("restart required for changed content", lambda: any(c["kind"] == kind for c in core.rows("choices")), 10)
    core.action("ChoicePrimary", kind=kind)
    done = core.wait_task("COMPLETED", timeout=40, task_id=other["id"])
    path = os.path.join(done["destinationPath"], done["fileName"])
    core.check("confirmed restart downloads only the new content", sha256_of_file(path) == server_sha256("8MB.bin?base=16"))


def parallel_without_strong_etag(core, key, query):
    url = f"{SERVER}/file/8MB.bin?key={key}&throttle=384{query}"
    assert core.debug("addDirect", {"url": url, "fileName": f"{key}.bin"}) == "ok"
    task = core.wait_task("COMPLETED", timeout=60, url_part=f"key={key}")
    stats = server_stats(key)
    pieces = [value for value in stats.get("ranges", []) if value != "bytes=0-0"]
    core.check(f"{key}: downloaded in several ranged pieces", len(pieces) > 1, stats)
    path = os.path.join(task["destinationPath"], task["fileName"])
    core.check(f"{key}: the file matches SHA-256", sha256_of_file(path) == server_sha256("8MB.bin"))


def changed_while_downloading(core):
    url = f"{SERVER}/file/8MB.bin?key=flip&throttle=384&weaketag=1&flipat=4"
    assert core.debug("addDirect", {"url": url, "fileName": "flip.bin"}) == "ok"
    task = core.wait_task("ERROR", timeout=60, url_part="key=flip")
    core.check("a file changed during the download is refused", "changed" in (task.get("error") or ""), task)


def run_case(case):
    if case == "quick-close-restore":
        cache = Path(os.environ["FJ_CORE_WORK"]) / "quick-close" / "home" / "tasks_cache.json"
        saved = json.loads(cache.read_text(encoding="utf-8")) if cache.is_file() else []
        assert any(task["fileName"] == "quick-close.bin" and task["status"] == "PAUSED" for task in saved), saved
    core = Core("quick-close" if case.startswith("quick-close") else case,
                fresh=case != "quick-close-restore")
    try:
        if case == "quick-close-save":
            pause_partial(core, "quick-close")
        elif case == "quick-close-restore":
            task = core.wait_task("PAUSED", timeout=15, url_part="key=quick-close")
            core.check("the task is present and paused after immediate shutdown", True)
            verify_resumed_file(core, task["id"], server_sha256("8MB.bin"))
        elif case == "no-validator":
            task = pause_partial(core, "no-validator", "&noetag=1")
            Path(os.environ["FJ_RESUME_CHANGED"]).touch()
            verify_resumed_file(core, task["id"], server_sha256("8MB.bin?base=16"))
        elif case == "parallel":
            parallel_without_strong_etag(core, "bare", "&noetag=1")
            parallel_without_strong_etag(core, "weak", "&weaketag=1")
            changed_while_downloading(core)
        else:
            replacement_test(core)
    except CheckFailed as failure:
        core.check(str(failure), False)
    core.finish()


def run():
    fixture_path = Path(__file__).resolve().parents[2] / "tools" / "testserver" / "server.py"
    fixture = runpy.run_path(str(fixture_path))
    with tempfile.TemporaryDirectory(prefix="fetchjet-resume-") as work:
        version = Path(work) / "changed"
        expired = Path(work) / "expired"

        class Handler(fixture["Handler"]):
            def q(self, name, default=None):
                if name == "base" and "key=no-validator" in self.path and version.is_file():
                    return "16"
                if name == "status" and "key=expired&" in self.path and expired.is_file():
                    return "403"
                return super().q(name, default)

        server = fixture["make_server"](0)
        other = fixture["make_server"](0)
        server.RequestHandlerClass = Handler
        report_error = server.handle_error

        def handle_error(request, address):
            if not isinstance(sys.exc_info()[1], (BrokenPipeError, ConnectionResetError)):
                report_error(request, address)

        server.handle_error = handle_error
        threading.Thread(target=server.serve_forever, daemon=True).start()
        threading.Thread(target=other.serve_forever, daemon=True).start()
        env = dict(os.environ, FJ_CORE_WORK=work, FJ_TEST_SERVER=f"http://127.0.0.1:{server.server_port}",
                   FJ_RESUME_CHANGED=str(version), FJ_REPLACEMENT_EXPIRED=str(expired),
                   FJ_REPLACEMENT_OTHER=f"http://127.0.0.1:{other.server_port}")
        failures = []
        try:
            for case in ("quick-close-save", "quick-close-restore", "no-validator", "parallel", "replacement"):
                print(case, flush=True)
                result = subprocess.run([sys.executable, __file__, case], env=env, timeout=90)
                if result.returncode:
                    failures.append(case)
        finally:
            server.shutdown()
            server.server_close()
            other.shutdown()
            other.server_close()
    return bool(failures)


if __name__ == "__main__":
    if len(sys.argv) > 1:
        run_case(sys.argv[1])
    else:
        sys.exit(run())
