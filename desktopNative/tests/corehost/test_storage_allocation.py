import argparse
import ctypes
import hashlib
import io
import json
import os
from pathlib import Path
import random
import re
import sys
import threading
import time
import zipfile
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


def allocated_bytes(path):
    if os.name != "nt":
        return path.stat().st_blocks * 512
    from ctypes import wintypes
    class StandardInfo(ctypes.Structure):
        _fields_ = [("AllocationSize", ctypes.c_longlong), ("EndOfFile", ctypes.c_longlong),
                    ("NumberOfLinks", wintypes.DWORD), ("DeletePending", ctypes.c_ubyte),
                    ("Directory", ctypes.c_ubyte)]
    kernel = ctypes.WinDLL("kernel32", use_last_error=True)
    op = kernel.CreateFileW
    op.argtypes = [wintypes.LPCWSTR, wintypes.DWORD, wintypes.DWORD, wintypes.LPVOID,
                   wintypes.DWORD, wintypes.DWORD, wintypes.HANDLE]
    op.restype = wintypes.HANDLE
    query = kernel.GetFileInformationByHandleEx
    query.argtypes = [wintypes.HANDLE, ctypes.c_int, wintypes.LPVOID, wintypes.DWORD]
    query.restype = wintypes.BOOL
    close = kernel.CloseHandle
    close.argtypes = [wintypes.HANDLE]
    close.restype = wintypes.BOOL
    handle = op(str(path), 0x80, 7, None, 3, 0x80, None)
    if handle == ctypes.c_void_p(-1).value:
        code = ctypes.get_last_error()
        if code in (2, 3):
            raise FileNotFoundError(path)
        raise ctypes.WinError(code)
    try:
        result = StandardInfo()
        if not query(handle, 1, ctypes.byref(result), ctypes.sizeof(result)):
            raise ctypes.WinError(ctypes.get_last_error())
        return result.AllocationSize
    finally:
        close(handle)


class Sampler:
    def __init__(self, root, downloads):
        self.root = Path(root)
        self.downloads = Path(downloads)
        self.stop = threading.Event()
        self.rows = []
        self.error = None
        self.races = 0
        self.scratch_seen = False

    def sample(self):
        scratch = 0
        destination = 0
        for base, _, files in os.walk(self.root, followlinks=False):
            for name in files:
                path = Path(base) / name
                relative = path.relative_to(self.root)
                is_scratch = any(part.startswith("task_") for part in relative.parts[:-1])
                is_destination = self.downloads in path.parents and not is_scratch
                if not (is_scratch or is_destination):
                    continue
                if path.is_symlink():
                    raise RuntimeError("Unexpected symlink inside isolated fixture")
                try:
                    size = allocated_bytes(path)
                except FileNotFoundError:
                    self.races += 1
                    continue
                if is_scratch:
                    scratch += size
                    self.scratch_seen = True
                else:
                    destination += size
        self.rows.append((time.monotonic(), scratch, destination))

    def run(self):
        try:
            while not self.stop.is_set():
                self.sample()
                self.stop.wait(.01)
            self.sample()
        except BaseException as error:
            self.error = error


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--core", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--connections", type=int, choices=(1, 4), required=True)
    parser.add_argument("--fixture-archive", type=Path, help="Previously validated local ZIP, RAR or 7z fixture")
    parser.add_argument("--mib", type=int, choices=(3, 32, 64), default=32)
    parser.add_argument("--expect-insufficient-space", action="store_true")
    args = parser.parse_args()
    core_path = args.core.resolve(strict=True)
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=False)
    os.environ["FJ_CORE_WORK"] = str(out / "isolated-core")
    os.environ["FJ_TEST_RELEASE"] = "1"
    os.environ["FETCHJET_NO_USAGE_PING"] = "1"
    dll_dir = os.add_dll_directory(str(core_path.parent)) if os.name == "nt" else None
    import corehost as host
    host.dll_path = lambda release=False: str(core_path)

    if args.fixture_archive:
        archive_path = args.fixture_archive.resolve(strict=True)
        suffix = archive_path.suffix.lower()
        assert suffix in (".zip", ".rar", ".7z"), suffix
        assert 0 < archive_path.stat().st_size <= 128 * 1024 * 1024, "Fixture must be <= 128 MiB"
        body = archive_path.read_bytes()
    else:
        suffix = ".zip"
        mem = io.BytesIO()
        with zipfile.ZipFile(mem, "w", compression=zipfile.ZIP_STORED) as archive:
            entry = zipfile.ZipInfo("fixture.bin", (2020, 1, 1, 0, 0, 0))
            entry.compress_type = zipfile.ZIP_STORED
            entry.create_system = 3
            entry.external_attr = 0o100644 << 16
            archive.writestr(entry, random.Random(2512).randbytes(args.mib * 1024 * 1024))
        body = mem.getvalue()
        with zipfile.ZipFile(io.BytesIO(body)) as archive:
            assert archive.testzip() is None
    filename = "fixture" + suffix
    content_type = {".zip": "application/zip", ".rar": "application/vnd.rar",
                    ".7z": "application/x-7z-compressed"}[suffix]
    digest = hashlib.sha256(body).hexdigest()
    requests = []
    current = 0
    peak_requests = 0
    active_ranges = 0
    peak_ranges = 0
    lock = threading.Lock()

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def head(self, start, end, ranged):
            self.send_response(206 if ranged else 200)
            self.send_header("Content-Length", str(end - start + 1))
            self.send_header("Content-Type", content_type)
            self.send_header("Accept-Ranges", "bytes")
            self.send_header("ETag", '"storage-fixture-1"')
            if ranged:
                self.send_header("Content-Range", f"bytes {start}-{end}/{len(body)}")
            self.end_headers()

        def do_HEAD(self):
            self.head(0, len(body) - 1, False)

        def do_GET(self):
            nonlocal current, peak_requests, active_ranges, peak_ranges
            range_header = self.headers.get("Range")
            if range_header:
                match = re.fullmatch(r"bytes=(\d+)-(\d*)", range_header)
                if match is None:
                    self.send_error(416)
                    return
                start, end = int(match[1]), int(match[2] or len(body) - 1)
                end = min(end, len(body) - 1)
                if not 0 <= start <= end:
                    self.send_error(416)
                    return
            else:
                start, end = 0, len(body) - 1
            substantial = end - start + 1 > 65536
            with lock:
                requests.append((start, end, bool(range_header)))
                if substantial:
                    current += 1
                    peak_requests = max(peak_requests, current)
                    if range_header:
                        active_ranges += 1
                        peak_ranges = max(peak_ranges, active_ranges)
            try:
                self.head(start, end, bool(range_header))
                for pos in range(start, end + 1, 65536):
                    self.wfile.write(body[pos:min(pos + 65536, end + 1)])
                    time.sleep(.004)
            except (BrokenPipeError, ConnectionResetError):
                pass
            finally:
                if substantial:
                    with lock:
                        current -= 1
                        if range_header:
                            active_ranges -= 1

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    core = None
    sampler = None
    worker = None
    try:
        core = host.Core("storage", fresh=False, release=True)
        core.pump(.5)
        core.action("SettingPick", id="connections", index={1: 1, 4: 2}[args.connections])
        core.pump(.4)
        sampler = Sampler(core.work, core.downloads)
        worker = threading.Thread(target=sampler.run, daemon=True)
        worker.start()
        url = f"http://127.0.0.1:{server.server_port}/{filename}"
        assert core.debug("addDirect", {"url": url, "fileName": filename}) == "ok"
        deadline = time.monotonic() + 90
        max_connections = 0
        while time.monotonic() < deadline:
            core.pump(.025)
            task = core.task(url_part=url)
            if task:
                max_connections = max(max_connections, int(task.get("connections", 0)))
                if task["status"] in ("COMPLETED", "ERROR"):
                    break
        else:
            raise TimeoutError("download did not finish")
        core.pump(.1)
        sampler.stop.set()
        worker.join()
        if sampler.error:
            raise sampler.error
        if args.expect_insufficient_space:
            saved = Path(task["destinationPath"]) / task["fileName"]
            error = task.get("error", "")
            summary = {
                "core_sha256": host.sha256_of_file(str(core_path)),
                "archive_format": suffix[1:], "archive_bytes": len(body), "archive_sha256": digest,
                "status": task["status"], "error": error,
                "downloaded_bytes": task.get("downloadedBytes", 0),
                "output_exists": saved.exists(), "requests": requests,
                "samples": len(sampler.rows),
                "peak_concurrent_allocated": max(row[1] + row[2] for row in sampler.rows),
            }
            (out / "summary.json").write_text(json.dumps(summary, indent=2) + "\n", encoding="utf-8")
            print(json.dumps(summary, indent=2), flush=True)
            assert task["status"] == "ERROR", task
            assert "needs" in error.lower() and "available" in error.lower(), error
            assert int(task.get("downloadedBytes", 0)) == 0 and not saved.exists(), summary
            return
        assert task["status"] == "COMPLETED", task
        saved = Path(task["destinationPath"]) / task["fileName"]
        assert saved.is_file() and saved.stat().st_size == len(body)
        assert host.sha256_of_file(str(saved)) == digest
        assert sampler.scratch_seen, "No scratch data seen in isolated work directory"
        connections_match = max_connections == args.connections and (
            peak_ranges <= 1 if args.connections == 1 else peak_ranges > 1)
        peak = max(sampler.rows, key=lambda row: row[1] + row[2])
        result = {
            "core_sha256": host.sha256_of_file(str(core_path)), "platform": sys.platform,
            "archive_format": suffix[1:], "archive_bytes": len(body), "archive_sha256": digest, "connections_setting": args.connections,
            "observed_max_task_connections": max_connections, "peak_parallel_body_requests": peak_requests,
            "peak_parallel_substantial_ranges": peak_ranges, "observed_connections_match": connections_match,
            "samples": len(sampler.rows), "stat_races": sampler.races,
            "peak_scratch_allocated": max(row[1] for row in sampler.rows),
            "peak_destination_allocated": max(row[2] for row in sampler.rows),
            "peak_concurrent_allocated": peak[1] + peak[2],
            "peak_concurrent_ratio": (peak[1] + peak[2]) / len(body),
            "target_ratio": 1.05, "within_sampled_target": peak[1] + peak[2] <= len(body) * 1.05,
            "final_allocated_bytes": allocated_bytes(saved), "request_count": len(requests),
            "scope": "private task scratch and destination files, excludes tool/cache setup and extraction; sampling can miss peaks"
        }
        (out / "summary.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
        (out / "samples.json").write_text(json.dumps(sampler.rows), encoding="utf-8")
        (out / "requests.json").write_text(json.dumps(requests), encoding="utf-8")
        print(json.dumps(result, indent=2), flush=True)
        assert connections_match, (max_connections, peak_ranges, requests)
        if not result["within_sampled_target"]:
            raise AssertionError("Sampled storage allocation exceeded target")
    finally:
        if sampler:
            sampler.stop.set()
        if worker:
            worker.join()
        if core:
            core.shutdown()
        server.shutdown()
        server.server_close()
        thread.join()
        if dll_dir:
            dll_dir.close()


if __name__ == "__main__":
    main()
