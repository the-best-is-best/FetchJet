"""Matched native Release HTTP measurements, with isolated local origins and exact output checks."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import socket
import statistics
import subprocess
import sys
import time

HERE = Path(__file__).resolve().parent
SERVER_SCRIPT = HERE.parent.parent / "tools" / "testserver" / "server.py"
CASES = {
    "fast": [("fast", "throttle=3000")],
    "cap": [("cap", "throttle=3000&maxconn=2&retryafter=2")],
    "slow": [("slow", "throttle=3000&slowreq=5:100")],
    "warm": [
        ("cold-cap", "throttle=3000&maxconn=2&retryafter=2"),
        ("warm-cap", "throttle=3000&maxconn=2&retryafter=2"),
        ("lifted-cap", "throttle=3000"),
    ],
    "long-warm": [
        ("cold-cap", "throttle=3000&maxconn=2&retryafter=2"),
        ("long-lift", "throttle=3000"),
    ],
}
FIXTURE = "24MB.bin"


def free_port():
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        return listener.getsockname()[1]


def worker(dll, case, out):
    port = free_port()
    origin = f"http://127.0.0.1:{port}"
    os.environ["FJ_TEST_SERVER"] = origin
    os.environ["FJ_TEST_RELEASE"] = "1"
    os.environ["FJ_CORE_WORK"] = str(out / "isolated-core")
    import corehost as host
    host.dll_path = lambda release=False: str(dll)

    with (out / "server.log").open("wb") as log:
        server = subprocess.Popen([sys.executable, "-u", str(SERVER_SCRIPT), "--port", str(port)],
                                  stdout=log, stderr=subprocess.STDOUT)
        core = None
        rows = []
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
                raise RuntimeError("fixture unavailable")
            core = host.Core("measurement", release=True, fresh=False)
            core.pump(.5)
            for label, query in CASES[case]:
                fixture = "96MB.bin" if label == "long-lift" else FIXTURE
                expected = host.server_sha256(fixture)
                url = f"{origin}/file/{fixture}?key={label}&{query}"
                name = f"{label}.bin"
                before = core.debug("memory")
                wall_start = time.perf_counter()
                cpu_start = time.process_time()
                assert core.debug("addDirect", {"url": url, "fileName": name}) == "ok"
                peak = dict(before)
                first_progress = None
                transitions = []
                next_memory = wall_start
                while True:
                    core.pump(.05)
                    now = time.perf_counter()
                    task = core.task(url_part="key=" + label)
                    if task:
                        status = task["status"]
                        if not transitions or transitions[-1][0] != status:
                            transitions.append([status, round(now - wall_start, 4)])
                        if first_progress is None and task.get("downloadedBytes", 0) > 0:
                            first_progress = now - wall_start
                        if status in ("COMPLETED", "ERROR"):
                            finish = now
                            cpu = time.process_time() - cpu_start
                            break
                    if now >= next_memory:
                        sample = core.debug("memory")
                        peak = {key: max(peak[key], sample[key]) for key in peak}
                        next_memory = now + .25
                    if now - wall_start > 120:
                        raise RuntimeError(f"{label} timed out: {task}")
                assert task["status"] == "COMPLETED", task
                dest = Path(task["destinationPath"]) / task["fileName"]
                assert host.sha256_of_file(str(dest)) == expected, task
                sample = core.debug("memory")
                peak = {key: max(peak[key], sample[key]) for key in peak}
                for _ in range(20):
                    stats = host.server_stats(label)
                    if stats["active"] == 0:
                        break
                    core.pump(.05)
                rows.append(dict(label=label, query=query, seconds=finish - wall_start,
                                 first_observed_progress_seconds=first_progress,
                                 process_cpu_seconds=cpu, memory_before=before, memory_peak=peak,
                                 file_bytes=dest.stat().st_size, sha256=expected,
                                 server=stats, transitions=transitions, port=port))
                print(f"{label}: {rows[-1]['seconds']:.3f}s, peak {stats['maxActive']}, requests {stats['requests']}", flush=True)
            assert core.crash_text() == ""
            (out / "result.json").write_text(json.dumps(rows, indent=2), encoding="utf-8")
        finally:
            if core is not None:
                core.shutdown()
            server.terminate()
            try:
                server.wait(timeout=5)
            except subprocess.TimeoutExpired:
                server.kill()
                server.wait()


def run(baseline, candidate, output, runs, cases):
    output.mkdir(parents=True, exist_ok=False)
    by_case = {}
    for i in range(runs):
        # Alternate build order to reduce ordering and thermal bias.
        builds = [("baseline", baseline), ("candidate", candidate)]
        if i % 2:
            builds.reverse()
        for case in cases:
            for build, dll in builds:
                out = output / f"{case}-{i + 1}-{build}"
                out.mkdir()
                with (out / "run.log").open("wb") as log:
                    rc = subprocess.run([sys.executable, "-u", str(Path(__file__).resolve()),
                                         "--worker", str(dll), case, str(out)],
                                        stdout=log, stderr=subprocess.STDOUT, timeout=420)
                if rc.returncode != 0:
                    raise RuntimeError(f"benchmark failure: {out}; exit={rc.returncode}")
                rows = json.loads((out / "result.json").read_text(encoding="utf-8"))
                for row in rows:
                    by_case.setdefault((case, row["label"], build), []).append(row)
                print(f"{case} run {i + 1} {build} complete", flush=True)
    summary = {}
    for (case, label, build), rows in by_case.items():
        summary.setdefault(case + "/" + label, {})[build] = {
            "times": [r["seconds"] for r in rows],
            "median_seconds": statistics.median(r["seconds"] for r in rows),
            "median_cpu_seconds": statistics.median(r["process_cpu_seconds"] for r in rows),
            "median_peak_working_set": statistics.median(r["memory_peak"]["workingSet"] for r in rows),
            "median_peak_private_bytes": statistics.median(r["memory_peak"]["privateBytes"] for r in rows),
            "peaks": [r["server"]["maxActive"] for r in rows],
            "statuses": [r["server"]["statuses"] for r in rows],
            "bytes": [r["server"]["bytes"] for r in rows],
            "sha256": rows[0]["sha256"],
        }
    # Energy was not measured. DLL sizes are not installer sizes.
    def artifact(path):
        return {"bytes": path.stat().st_size,
                "sha256": hashlib.sha256(path.read_bytes()).hexdigest()}
    (output / "summary.json").write_text(json.dumps({
        "baseline": artifact(baseline), "candidate": artifact(candidate), "cases": summary
    }, indent=2), encoding="utf-8")
    print(json.dumps(summary, indent=2))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--worker", nargs=3, metavar=("DLL", "CASE", "OUT"))
    parser.add_argument("--baseline", type=Path)
    parser.add_argument("--candidate", type=Path)
    parser.add_argument("--output", type=Path)
    parser.add_argument("--runs", type=int, default=3)
    parser.add_argument("--cases", nargs="+", choices=list(CASES), default=["fast", "cap", "slow", "warm"])
    args = parser.parse_args()
    if args.worker:
        dll, case, out = args.worker
        worker(Path(dll).resolve(), case, Path(out).resolve())
    elif args.baseline and args.candidate and args.output and args.runs >= 3:
        run(args.baseline.resolve(), args.candidate.resolve(), args.output.resolve(), args.runs, args.cases)
    else:
        parser.error("provide baseline, candidate, output and at least three runs")
