import os
import sys
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from threading import Thread

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from corehost import Core

BODY = bytes((i * 31 + i // 256) % 256 for i in range(128 * 1024))
SEGMENT = 8192


def run():
    offsets = {mode: [] for mode in ("valid", "bad", "unverified")}
    calls = {mode: 0 for mode in offsets}

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def do_GET(self):
            mode = self.path.strip("/")
            call = calls[mode]
            calls[mode] += 1
            if call == 0:
                self.send_response(200)
                self.send_header("Content-Length", str(len(BODY)))
                self.send_header("Accept-Ranges", "bytes")
                if mode != "unverified":
                    self.send_header("ETag", '"stable"')
                self.end_headers()
                try:
                    self.wfile.write(BODY)
                except (BrokenPipeError, ConnectionResetError):
                    pass
                return
            value = self.headers.get("Range", "bytes=0-")
            start = int(value.removeprefix("bytes=").split("-")[0])
            offsets[mode].append(start)
            end = min(start + SEGMENT - 1, len(BODY) - 1)
            if mode == "bad" and start > 0:
                data = BODY[start:start + SEGMENT // 2]
            else:
                data = BODY[start:end + 1]
            self.send_response(206)
            if mode != "unverified":
                self.send_header("ETag", '"stable"')
            self.send_header("Content-Range", f"bytes {start}-{end}/{len(BODY)}")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            try:
                self.wfile.write(data)
            except (BrokenPipeError, ConnectionResetError):
                pass

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    thread = Thread(target=server.serve_forever, daemon=True)
    thread.start()
    core = Core("capped-range-" + str(time.time_ns()), fresh=False)
    try:
        core.pump(0.5)
        for mode in offsets:
            name = mode + ".bin"
            url = f"http://127.0.0.1:{server.server_port}/{mode}"
            assert core.debug("addDirect", {"url": url, "fileName": name}) == "ok"
            task = core.wait_task(["ERROR", "COMPLETED"], timeout=75, url_part=url)
            dest = Path(task["destinationPath"]) / task["fileName"]
            if mode == "valid":
                assert task["status"] == "COMPLETED", task
                assert dest.read_bytes() == BODY
                assert offsets[mode] == list(range(0, len(BODY), SEGMENT)), offsets[mode]
                print("16 capped responses: exact consecutive bytes published", flush=True)
            elif mode == "bad":
                assert task["status"] == "ERROR" and not dest.exists(), task
                assert offsets[mode] == [0] + [SEGMENT] * 6, offsets[mode]
                print("Permanently short response: same offset retried, no file published", flush=True)
            else:
                assert task["status"] == "ERROR" and not dest.exists(), task
                assert offsets[mode] == [0], offsets[mode]
                print("No strong validator: capped response cannot continue", flush=True)
    finally:
        core.shutdown()
        server.shutdown()
        server.server_close()
        thread.join()


if __name__ == "__main__":
    run()
