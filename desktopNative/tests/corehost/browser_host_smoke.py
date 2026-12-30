import argparse
import json
import os
import subprocess
import time
from pathlib import Path
from threading import Thread
from uuid import uuid4
from http.server import ThreadingHTTPServer

from test_browser_transfer import Fixture, payload


class BrowserSite(Fixture):
    def do_GET(self):
        if self.path == "/start":
            self.send_response(302)
            self.send_header("Location", "/file.bin")
            self.end_headers()
        else:
            super().do_GET()


def native_offer(binary, base):
    import socket
    parent, child = socket.socketpair()
    pid = os.posix_spawn(binary, [binary], os.environ,
                         file_actions=[(os.POSIX_SPAWN_DUP2, child.fileno(), 3)])
    child.close()
    try:
        with parent:
            parent.settimeout(25)
            parent.sendall(f"FJ1 {base}/start\n".encode())
            data = b""
            while len(data) <= 2100:
                chunk = parent.recv(2101)
                if not chunk:
                    break
                data += chunk
        for _ in range(50):
            done, status = os.waitpid(pid, os.WNOHANG)
            if done:
                pid = None
                assert os.waitstatus_to_exitcode(status) == 3
                break
            time.sleep(.1)
        assert not pid
        header = b"FJ1 READY tabs review\nFJ1 OFFER "
        assert data.startswith(header) and data.endswith(b"\n")
        url = data[len(header):-1].decode("ascii")
        assert url == base + "/file.bin"
        return url
    finally:
        if pid:
            os.kill(pid, 9)
            os.waitpid(pid, 0)


def run():
    parser = argparse.ArgumentParser()
    parser.add_argument("host", type=Path)
    parser.add_argument("--fixture", type=Path)
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[3] / "build" / ("browser-smoke-" + uuid4().hex)
    home = root / "home"
    folder = root / "files"
    home.mkdir(parents=True)
    folder.mkdir()
    with ThreadingHTTPServer(("127.0.0.1", 0), BrowserSite) as server:
        Thread(target=server.serve_forever, daemon=True).start()
        base = f"http://127.0.0.1:{server.server_port}"
        url = native_offer(str(args.fixture.resolve()), base) if args.fixture else base + "/file.bin"
        actions = [
            dict(type="SettingClick", id="browserToolUnavailable"),
            dict(type="ShowAddDialog", show=True),
            dict(type="SetUrl", text=url),
            dict(type="ShowAddDialog", show=False),
            dict(type="ShowAddDialog", show=True),
            dict(type="SetUrl", text=url),
            dict(type="StartDownload"),
        ]
        script = root / "actions.jsonl"
        script.write_text("".join(json.dumps(a)+"\n" for a in actions), encoding="utf8")
        cmd = [str(args.host.resolve()), "--debug", "--no-bridge", "--no-focus", "--no-auto-downloads",
               "--home", str(home), "--downloads", str(folder), "--script", str(script)]
        env = dict(os.environ, FETCHJET_NO_USAGE_PING="1")
        proc = subprocess.Popen(cmd, env=env, cwd=root)
        try:
            for _ in range(180):
                assert proc.poll() is None, proc.returncode
                file = folder / "file.bin"
                if file.exists() and file.read_bytes() == payload:
                    print("PASS native host script, cancel, retry, exact 32768 bytes", root.name)
                    return
                time.sleep(.2)
            raise TimeoutError(root)
        finally:
            if proc.poll() is None:
                proc.terminate()
                proc.wait(timeout=10)
            server.shutdown()


if __name__ == "__main__":
    run()
