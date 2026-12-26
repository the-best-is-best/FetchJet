"""Native end-to-end ZIP path-safety acceptance on synthetic loopback data."""
import functools
import hashlib
import http.server
import os
from pathlib import Path
import sys
import threading
import time
import zipfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from corehost import Core


def run():
    core = Core("archive-unsafe-paths-" + str(time.time_ns()), fresh=False)
    server = None
    try:
        core.pump(0.3)
        site = Path(core.work) / "site"
        site.mkdir()
        archive = site / "unsafe.zip"
        expected = {"safe.txt": b"unchanged original bytes", "folder/good.bin": b"\0\x01\x02safe"}
        unsafe = [
            "safe.txt:stream", "CON.txt", "folder/LPT1 .txt", "COM\u00b9.bin",
            "folder/NUL.dat", "trailing. ", "folder/also:ads", "../escaped.txt",
        ]
        with zipfile.ZipFile(archive, "w", compression=zipfile.ZIP_STORED) as z:
            for name, data in expected.items():
                z.writestr(name, data)
            for name in unsafe:
                z.writestr(name, b"synthetic unsafe entry")
        digest = hashlib.sha256(archive.read_bytes()).hexdigest()

        class Handler(http.server.SimpleHTTPRequestHandler):
            def log_message(self, *_): pass

        server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), functools.partial(Handler, directory=str(site)))
        threading.Thread(target=server.serve_forever, daemon=True).start()
        url = f"http://127.0.0.1:{server.server_address[1]}/unsafe.zip"
        assert core.debug("addDirect", {"url": url, "fileName": "unsafe.zip"}) == "ok"
        task = core.wait_task("COMPLETED", timeout=45, file_name="unsafe.zip")
        downloaded = Path(core.downloads) / "unsafe.zip"
        assert hashlib.sha256(downloaded.read_bytes()).hexdigest() == digest
        core.action("RowExtract", id=task["id"])
        out = Path(core.downloads) / "unsafe"
        core.wait_for("two safe files extracted", lambda: all((out / name).is_file() for name in expected), 40)
        core.pump(1.0)
        actual = {str(p.relative_to(out)).replace(os.sep, "/") for p in out.rglob("*") if p.is_file()}
        assert actual == set(expected), f"unexpected archive output {actual}"
        assert all((out / name).read_bytes() == value for name, value in expected.items())
        # ADS are not visible in directory listing on Windows; explicitly inspect
        # only the synthetic stream on the verified child file.
        assert not os.path.exists(str(out / "safe.txt") + ":stream"), "ADS entry was written"
        assert not (Path(core.downloads) / "escaped.txt").exists(), "traversal outside extraction folder"
        assert not (Path(core.work) / "escaped.txt").exists()
        assert hashlib.sha256(downloaded.read_bytes()).hexdigest() == digest
        print("ZIP path safety: 2 valid files byte exact; 8 unsafe entries not written; input retained", flush=True)
    finally:
        if server:
            server.shutdown()
            server.server_close()
        core.shutdown()


if __name__ == "__main__":
    run()
