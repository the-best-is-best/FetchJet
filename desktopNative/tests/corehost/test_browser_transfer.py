from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from threading import Thread
from uuid import uuid4

from corehost import Core

payload = bytes(range(256)) * 128


class Fixture(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_HEAD(self):
        if self.path != "/file.bin":
            self.send_error(404)
            return False
        self.send_response(200)
        self.send_header("Content-Type", "application/octet-stream")
        self.send_header("Content-Length", str(len(payload)))
        self.send_header("Content-Disposition", "attachment; filename=file.bin")
        self.end_headers()
        return True

    def do_GET(self):
        if self.do_HEAD():
            self.wfile.write(payload)


def run():
    with ThreadingHTTPServer(("127.0.0.1", 0), Fixture) as server:
        Thread(target=server.serve_forever, daemon=True).start()
        url = f"http://127.0.0.1:{server.server_port}/file.bin"
        c = Core("browser-" + uuid4().hex, fresh=False)
        try:
            c.pump(.6)
            for attempt in range(2):
                c.action("ShowAddDialog", show=True)
                c.action("SetUrl", text=url)
                c.wait_for("review", lambda: c.snapshot("add").get("url") == url, 8)
                assert not c.tasks()
                if not attempt:
                    c.action("ShowAddDialog", show=False)
                    c.wait_for("dismiss", lambda: not c.snapshot("add").get("url"), 8)
            c.pump(.6)
            c.action("StartDownload")
            task = c.wait_task("COMPLETED", timeout=30, url_part="/file.bin")
            dest = Path(task["destinationPath"], task["fileName"]).resolve()
            assert dest.is_relative_to(Path(c.downloads).resolve())
            assert dest.read_bytes() == payload and len(c.tasks()) == 1
            print("PASS Add review, cancel, retry, confirmed 32768-byte transfer")
        finally:
            c.shutdown()
            server.shutdown()


if __name__ == "__main__":
    run()
