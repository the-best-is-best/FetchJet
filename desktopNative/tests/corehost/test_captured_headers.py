import http.server
import os
import sys
import threading

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import test_bridge
from corehost import Core, install_fake_ytdlp
from test_bridge import ORIGIN, EDGE, ALERT, request

SIZE = 4 * 1024 * 1024
DATA = bytes(range(256)) * (SIZE // 256)
SEEN = []


def server(name, redirect_to=None):
    class Handler(http.server.BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, *_):
            pass

        def do_GET(self):
            SEEN.append((name, self.path.split("?")[0], {k.lower(): v for k, v in self.headers.items()}))
            if self.path.startswith("/moved") and redirect_to:
                self.send_response(302)
                self.send_header("Location", redirect_to() + "/away.bin")
                self.send_header("Content-Length", "0")
                return self.end_headers()
            if name == "login" and (self.headers.get("Authorization") != "Basic c2VjcmV0" or self.headers.get("X-Site-Token") != "tk-77"):
                self.send_response(401)
                self.send_header("Content-Length", "0")
                return self.end_headers()
            start, end = 0, SIZE - 1
            wanted = self.headers.get("Range", "")
            if wanted.startswith("bytes="):
                first, _, last = wanted[6:].partition("-")
                start, end = int(first or 0), int(last) if last else SIZE - 1
                self.send_response(206)
                self.send_header("Content-Range", "bytes %d-%d/%d" % (start, end, SIZE))
            else:
                self.send_response(200)
            self.send_header("Accept-Ranges", "bytes")
            self.send_header("Content-Type", "application/octet-stream")
            self.send_header("Content-Length", str(end - start + 1))
            self.end_headers()
            try:
                self.wfile.write(DATA[start:end + 1])
            except OSError:
                pass

    made = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    threading.Thread(target=made.serve_forever, daemon=True).start()
    return made, "http://127.0.0.1:%d" % made.server_address[1]


def run():
    other, other_url = server("other")
    login, login_url = server("login", redirect_to=lambda: other_url)
    core = Core("captured-headers", before_start=install_fake_ytdlp, config={"bridge": True, "bridgePort": test_bridge.PORT})
    try:
        core.pump(1.5)
        ext = {"X-FetchJet": "1", "Origin": ORIGIN, "User-Agent": EDGE, "X-FetchJet-Ext": "3.8.0", "X-FetchJet-Pairing": "1"}

        answered = []

        def allow():
            if core.rows("alerts") and not answered:
                answered.append(True)
                core.action("AlertDismiss", kind=ALERT["BRIDGE_PAIRING"], fromScrim=False)

        answer = request(core, "POST", "/pair", ext, {}, timeout=30, while_waiting=allow)
        token = (answer.json() or {}).get("token", "")
        core.check("paired", answer.status == 200 and len(token) >= 32, (answer.status, answer.body[:80]))
        paired = dict(ext, **{"X-FetchJet-Token": token})
        headers = {"Authorization": "Basic c2VjcmV0", "X-Site-Token": "tk-77", "Host": "evil.test", "Range": "bytes=0-1"}

        print("without the headers")
        request(core, "POST", "/add", paired, {"url": login_url + "/file.bin?n=1", "direct": True, "fileName": "no.bin"})
        task = core.wait_task(["COMPLETED", "ERROR"], timeout=40, url_part="n=1")
        core.check("the server refuses the download", task["status"] == "ERROR" and "401" in task.get("error", ""), task)

        print("with the headers")
        SEEN.clear()
        request(core, "POST", "/add", paired, {"url": login_url + "/file.bin?n=2", "direct": True, "fileName": "yes.bin", "headers": headers})
        task = core.wait_task(["COMPLETED", "ERROR"], timeout=60, url_part="n=2")
        core.check("the file is downloaded", task["status"] == "COMPLETED", task)
        mine = [h for name, _, h in SEEN if name == "login"]
        core.check("every request carried them", len(mine) >= 2 and all(h.get("x-site-token") == "tk-77" for h in mine), len(mine))
        core.check("a header outside the list was not taken", all(h.get("host") != "evil.test" and h.get("range") != "bytes=0-1" for h in mine))
        core.check("the scope never leaves the app", all("x-fetchjet-header-scope" not in h for h in mine))

        print("redirect to another server")
        SEEN.clear()
        request(core, "POST", "/add", paired, {"url": login_url + "/moved.bin?n=3", "direct": True, "fileName": "moved.bin", "headers": headers})
        task = core.wait_task(["COMPLETED", "ERROR"], timeout=60, url_part="n=3")
        away = [h for name, _, h in SEEN if name == "other"]
        core.check("the other server got requests", len(away) >= 1, (task, SEEN[:3]))
        core.check("and none of the logins", all("authorization" not in h and "x-site-token" not in h and
                   "x-fetchjet-header-scope" not in h for h in away), away[:2])

        print("saved")
        core.pump(2.0)
        saved = ""
        for folder, _, files in os.walk(core.home):
            for name in files:
                if name == "tasks_cache.json":
                    saved = open(os.path.join(folder, name), encoding="utf-8").read()
        core.check("the headers are saved sealed", "hdrExtra\":\"fjenc1:" in saved and "tk-77" not in saved and "c2VjcmV0" not in saved,
                   (len(saved), "tk-77" in saved))
    finally:
        other.shutdown()
        login.shutdown()
        core.finish()


if __name__ == "__main__":
    run()
