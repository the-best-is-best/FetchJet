import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import socket
import subprocess
import sys
import time

HERE = Path(__file__).resolve().parent
SERVER_SCRIPT = HERE.parent.parent / "tools" / "testserver" / "server.py"
KEY = "native-crash-resume"
FILE = "8MB.bin"
NAME = "crash-resume.bin"


def setup(core_path, out, origin):
    os.environ["FJ_CORE_WORK"] = str(out / "isolated-core")
    os.environ["FJ_TEST_RELEASE"] = "1"
    os.environ["FJ_TEST_SERVER"] = origin
    os.environ["FETCHJET_NO_USAGE_PING"] = "1"
    dll_dir = os.add_dll_directory(str(core_path.parent)) if os.name == "nt" else None
    import corehost as host
    host.dll_path = lambda release=False: str(core_path)
    return host, dll_dir


def checkpoint(home):
    maps = list(home.rglob(NAME + ".ranges"))
    if len(maps) != 1:
        return []
    data = maps[0].with_suffix("")
    records = []
    for line in maps[0].read_text(encoding="utf-8").splitlines():
        start, end, count, digest = line.split()
        start, end, count = int(start), int(end), int(count)
        if count:
            with data.open("rb") as f:
                f.seek(start)
                assert hashlib.sha256(f.read(count)).hexdigest() == digest
            records.append((start, end, count, digest))
    return records


def child(core_path, out, origin):
    host, dll_dir = setup(core_path, out, origin)
    core = host.Core("crash", fresh=False, release=True)
    core.pump(.5)
    core.action("SettingPick", id="connections", index=1)
    core.pump(.4)
    url = f"{origin}/file/{FILE}?key={KEY}&throttle=384"
    assert core.debug("addDirect", {"url": url, "fileName": NAME}) == "ok"
    task = core.wait_task("DOWNLOADING", timeout=20, url_part=KEY)
    task_id = task["id"]
    core.wait_for("live partial checkpoint", lambda: sum(r[2] for r in checkpoint(Path(core.home))) >= 524288, 20)
    core.pump(1.0)
    task = core.task(task_id=task_id)
    records = checkpoint(Path(core.home))
    assert task["status"] == "DOWNLOADING" and records
    assert sum(r[2] for r in records) < 8388608
    (out / "before-exit.json").write_text(json.dumps({"task_id": task_id, "records": records}), encoding="utf-8")
    print("Abruptly exiting only the isolated fixture process", flush=True)
    os._exit(73)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--core", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--child", action="store_true")
    parser.add_argument("--origin")
    args = parser.parse_args()
    core_path = args.core.resolve(strict=True)
    out = args.out.resolve()
    if args.child:
        assert args.origin and out.is_dir()
        child(core_path, out, args.origin)
        return
    out.mkdir(parents=True, exist_ok=False)
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        port = listener.getsockname()[1]
    origin = f"http://127.0.0.1:{port}"
    host, dll_dir = setup(core_path, out, origin)
    core = None
    with (out / "server.log").open("wb") as log:
        server = subprocess.Popen([sys.executable, "-u", str(SERVER_SCRIPT), "--port", str(port)],
                                  stdout=log, stderr=subprocess.STDOUT)
        try:
            for _ in range(100):
                if server.poll() is not None:
                    raise RuntimeError("fixture server exited")
                try:
                    with socket.create_connection(("127.0.0.1", port), timeout=.1):
                        break
                except OSError:
                    time.sleep(.1)
            else:
                raise RuntimeError("fixture server unavailable")
            expected = host.server_sha256(FILE)
            with (out / "child.log").open("wb") as log:
                exit_code = subprocess.run(
                    [sys.executable, str(Path(__file__).resolve()), "--core", str(core_path),
                     "--out", str(out), "--child", "--origin", origin],
                    stdout=log, stderr=subprocess.STDOUT, timeout=50).returncode
            assert exit_code == 73, exit_code
            prior = json.loads((out / "before-exit.json").read_text(encoding="utf-8"))
            home = out / "isolated-core" / "crash" / "home"
            saved = checkpoint(home)
            assert saved and sum(r[2] for r in saved) >= 524288
            before = host.server_stats(KEY).get("ranges", [])
            core = host.Core("crash", fresh=False, release=True)
            task = core.wait_for("restored task", lambda: core.task(task_id=prior["task_id"]), 15)
            if task["status"] != "COMPLETED" and task["status"] != "DOWNLOADING":
                core.action("Resume", id=prior["task_id"])
            done = core.wait_task("COMPLETED", timeout=60, task_id=prior["task_id"])
            dest = Path(done["destinationPath"]) / done["fileName"]
            assert host.sha256_of_file(str(dest)) == expected
            requests = host.server_stats(KEY).get("ranges", [])[len(before):]
            starts = []
            for request in requests:
                match = re.fullmatch(r"bytes=(\d+)-\d*", request)
                assert match is not None, request
                if request != "bytes=0-0":
                    starts.append(int(match[1]))
            assert starts, requests
            assert all(not any(start <= offset < start + count for start, _, count, _ in saved)
                       for offset in starts), (saved, requests)
            result = {"core_sha256": host.sha256_of_file(str(core_path)), "child_exit": exit_code,
                      "verified_saved_bytes": sum(r[2] for r in saved),
                      "saved_ranges": saved, "resume_ranges": requests,
                      "archive_sha256": expected, "output_bytes": dest.stat().st_size}
            (out / "summary.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
            print(json.dumps(result, indent=2), flush=True)
        finally:
            if core:
                core.shutdown()
            server.terminate()
            try:
                server.wait(5)
            except subprocess.TimeoutExpired:
                server.kill()
                server.wait()
            if dll_dir:
                dll_dir.close()


if __name__ == "__main__":
    main()
