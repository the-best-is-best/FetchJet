import functools
import http.server
import json
import os
import re
import shutil
import subprocess
import sys
import threading
import time
import urllib.parse

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import test_bridge
from corehost import Core, CheckFailed, install_fake_ytdlp
from test_bridge import ORIGIN, EDGE, ALERT, request

FFMPEG = os.path.join(os.path.expanduser("~"), ".fetch_jet", "tools", "ffmpeg.exe" if os.name == "nt" else "ffmpeg")


def make_stream(folder):
    os.makedirs(folder, exist_ok=True)

    def run(*args):
        subprocess.run([FFMPEG, "-y", "-loglevel", "error", *args], check=True, cwd=folder)

    hls = ["-f", "hls", "-hls_time", "2", "-hls_playlist_type", "vod"]
    run("-f", "lavfi", "-i", "testsrc=size=160x90:rate=5:duration=227", "-c:v", "libx264",
        "-pix_fmt", "yuv420p", "-g", "5", "-sc_threshold", "0", "-f", "hls", "-hls_time", "1",
        "-hls_playlist_type", "vod", "-hls_segment_filename", "part_%d.ts", "long.m3u8")
    shutil.copyfile(os.path.join(folder, "long.m3u8"), os.path.join(folder, "tail.m3u8"))
    for name, size in (("v720", "1280x720"), ("v360", "640x360")):
        run("-f", "lavfi", "-i", "testsrc=size=%s:rate=25:duration=6" % size, "-c:v", "libx264", "-pix_fmt", "yuv420p", "-an",
            *hls, "-hls_segment_filename", name + "_%d.ts", name + ".m3u8")
    picture = bytes.fromhex("89504e470d0a1a0a0000000d49484452000000010000000108060000001f15c489"
                            "0000000d4944415478da63fcffff3f030005fe02fea72d9a090000000049454e44ae426082")[:70]
    picture += bytes(70 - len(picture))
    for name in os.listdir(folder):
        if name.startswith("v360_"):
            with open(os.path.join(folder, name), "rb") as part:
                video = part.read()
            with open(os.path.join(folder, name), "wb") as part:
                part.write(picture + video)
    run("-f", "lavfi", "-i", "sine=duration=6", "-c:a", "aac", *hls, "-hls_segment_filename", "snd_%d.ts", "snd.m3u8")
    with open(os.path.join(folder, "master.m3u8"), "w", newline="\n") as f:
        f.write('#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="x",DEFAULT=YES,URI="snd.m3u8"\n'
                '#EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720,AUDIO="a"\nv720.m3u8\n'
                '#EXT-X-STREAM-INF:BANDWIDTH=700000,RESOLUTION=640x360,AUDIO="a"\nv360.m3u8\n')
    for name in ("reset-a.ts", "reset-b.ts"):
        run("-f", "lavfi", "-i", "testsrc=size=160x90:rate=25:duration=1",
            "-f", "lavfi", "-i", "sine=duration=1", "-c:v", "libx264", "-pix_fmt", "yuv420p",
            "-c:a", "aac", "-f", "mpegts", name)
    with open(os.path.join(folder, "reset.m3u8"), "w", newline="\n") as f:
        f.write("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:1\n"
                "#EXTINF:1,\nreset-a.ts\n#EXT-X-DISCONTINUITY\n"
                "#EXTINF:1,\nreset-b.ts\n#EXT-X-ENDLIST\n")


def serve(folder, seen, token="tk-77"):
    class Handler(http.server.SimpleHTTPRequestHandler):
        def log_message(self, *_):
            pass

        def do_GET(self):
            seen.append((self.path, self.headers.get("X-Site-Token")))
            if token and self.headers.get("X-Site-Token") != token:
                self.send_response(401)
                self.send_header("Content-Length", "0")
                return self.end_headers()
            if self.path in self.server.tail:
                self.server.tail.remove(self.path)
                if self.path == "/part_226.ts":
                    self.send_response(200)
                    self.send_header("Content-Length", "4096")
                    self.end_headers()
                    self.wfile.write(b"x")
                    time.sleep(22)
                    return
                self.send_response(503)
                self.send_header("Content-Length", "0")
                return self.end_headers()
            if self.path == self.server.busy_path:
                self.server.attempts.append(time.monotonic())
                if len(self.server.attempts) <= self.server.failures:
                    self.send_response(503)
                    self.send_header("Retry-After", "1" if self.headers.get("Range") else "2")
                    self.send_header("Content-Length", "0")
                    return self.end_headers()
            if self.server.busy_path == "/part_4.ts" and self.path.startswith("/part_"):
                time.sleep(0.08)
            super().do_GET()

    class StreamServer(http.server.ThreadingHTTPServer):
        request_queue_size = 64

    made = StreamServer(("127.0.0.1", 0), functools.partial(Handler, directory=folder))
    made.busy_path = None
    made.tail = set()
    made.failures = 0
    made.attempts = []
    threading.Thread(target=made.serve_forever, daemon=True).start()
    return made, "http://127.0.0.1:%d" % made.server_address[1]


def run():
    if not os.path.isfile(FFMPEG):
        raise SystemExit("ffmpeg not found: " + FFMPEG)
    seen = []

    def prepare(core):
        install_fake_ytdlp(core)
        tools = os.path.join(core.home, "tools")
        os.makedirs(tools, exist_ok=True)
        shutil.copy2(FFMPEG, tools)

    core = Core("hls-pick", before_start=prepare, config={"bridge": True, "bridgePort": test_bridge.PORT})
    stream = os.path.join(core.work, "stream")
    make_stream(stream)
    server, base = serve(stream, seen)
    try:
        core.pump(1.5)
        ext = {"X-FetchJet": "1", "Origin": ORIGIN, "User-Agent": EDGE, "X-FetchJet-Ext": "3.9.0", "X-FetchJet-Pairing": "1"}
        answered = []

        def allow():
            if core.rows("alerts") and not answered:
                answered.append(True)
                core.action("AlertDismiss", kind=ALERT["BRIDGE_PAIRING"], fromScrim=False)

        answer = request(core, "POST", "/pair", ext, {}, timeout=30, while_waiting=allow)
        token = (answer.json() or {}).get("token", "")
        core.check("paired", answer.status == 200 and len(token) >= 32, answer.status)
        paired = dict(ext, **{"X-FetchJet-Token": token})
        core.check("the app says it takes a picked playlist quality",
                   (request(core, "GET", "/config", paired).json() or {}).get("hlsPick") is True)
        plain, plain_base = serve(stream, [], token=None)
        listed = request(core, "GET", "/inspect?url=" + urllib.parse.quote(plain_base + "/master.m3u8", safe=""),
                         dict(paired, **{"X-FetchJet-Referer": plain_base + "/page.html"}), timeout=60)
        sizes = {q.get("directUrl"): q.get("size", 0) for q in (listed.json() or [])}
        core.check("inspect gives the size of each quality by its own link",
                   sizes.get(plain_base + "/v720.m3u8", 0) > sizes.get(plain_base + "/v360.m3u8", 0) > 0, sizes)
        plain.shutdown()
        body = {"url": base + "/master.m3u8", "formatId": "fjhls", "headers": {"X-Site-Token": "tk-77"}}
        answer = request(core, "POST", "/add", paired, dict(body, variant=base + "/gone.m3u8"), timeout=60)
        core.check("a quality that is not there is refused, not replaced", answer.status == 409, (answer.status, answer.body))

        server.busy_path = "/v360_0.ts"
        server.failures = 2
        answer = request(core, "POST", "/add", paired,
                         dict(body, variant=base + "/v360.m3u8", review=True, fileName="reviewed.mp4"), timeout=60)
        core.check("the arrow beside a quality is accepted", answer.status == 200, (answer.status, answer.body))
        core.pump(6)
        dialog = core.snapshot("add")
        chosen = [q for q in core.rows("addQualities") if q.get("selected")]
        core.check("it opens the Add dialog and downloads nothing yet",
                   dialog.get("visible") and not core.rows("tasks"), (dialog.get("visible"), core.rows("tasks")))
        core.check("with the asked quality chosen", len(chosen) == 1 and "360" in str(chosen[0]), core.rows("addQualities"))
        core.check("a failed size measurement retries once", len(server.attempts) == 2, server.attempts)
        core.action("ToggleQuality", index=chosen[0]["index"], selected=False)
        core.pump(0.5)
        core.action("ToggleQuality", index=chosen[0]["index"], selected=True)
        core.wait_for("a fresh measurement after reselection", lambda: len(server.attempts) >= 3, 10)
        core.wait_for("the estimated size changes to the measured size",
                      lambda: any(q.get("selected") and q["index"] == chosen[0]["index"]
                                  and q.get("line") != chosen[0].get("line") for q in core.rows("addQualities")), 10)
        core.check("reselecting the quality measures it once", len(server.attempts) == 3, server.attempts)
        server.busy_path = None
        server.attempts = []
        core.check("with clipping off and Start enabled",
                   not (core.snapshot("addMedia") or {}).get("clipEnabled", False) and dialog.get("primaryEnabled"), core.snapshot("addMedia"))
        seen.clear()
        core.action("StartDownload")
        task = core.wait_task(["COMPLETED", "ERROR"], timeout=90, file_name="reviewed.mp4")
        core.check("Start in the dialog downloads it", task["status"] == "COMPLETED", task)
        paths = [p for p, _ in seen]
        core.check("again only the 360p parts",
                   any(p.startswith("/v360_") for p in paths) and not any(p.startswith("/v720_") for p in paths), paths)

        seen.clear()
        server.busy_path = "/snd_0.ts"
        server.failures = 2
        answer = request(core, "POST", "/add", paired,
                         dict(body, variant=base + "/v360.m3u8", direct=True, fileName="picked.mp4"), timeout=60)
        core.check("the lower quality is accepted", answer.status == 200, (answer.status, answer.body))
        task = core.wait_task(["COMPLETED", "ERROR"], timeout=90, file_name="picked.mp4")
        core.check("it downloads", task["status"] == "COMPLETED", task)
        paths = [p for p, _ in seen]
        times = server.attempts
        core.check("503 retries respect Retry-After", len(times) == 3 and
                   all(b - a >= 1.95 for a, b in zip(times, times[1:])), times)
        other = [p for p in paths if p.endswith(".ts") and p != server.busy_path]
        core.check("completed video and audio parts are fetched once",
                   len(other) == len(set(other)) and "/snd_1.ts" in other, paths)
        server.busy_path = None
        core.check("only the 360p parts and the sound were fetched",
                   any(p.startswith("/v360_") for p in paths) and any(p.startswith("/snd_") for p in paths) and
                   not any(p.startswith("/v720_") for p in paths), paths)
        answer = request(core, "POST", "/add", paired,
                         dict(body, variant=base + "/v720.m3u8", review=True), timeout=60)
        core.pump(6)
        core.action("SetFileName", name="Ep. 3")
        core.pump(0.5)
        core.action("StartDownload")
        named = core.wait_task(["COMPLETED", "ERROR"], timeout=90, file_name="Ep. 3.mp4")
        core.check("a name typed without a format is saved as .mp4", named["status"] == "COMPLETED", named)
        answer = request(core, "POST", "/add", paired,
                         dict(body, variant=base + "/v360.m3u8", direct=True, fileName="bare name"), timeout=60)
        bare = core.wait_task(["COMPLETED", "ERROR"], timeout=90, file_name="bare name.mp4")
        core.check("so is one that comes from outside the dialog", bare["status"] == "COMPLETED", bare)
        done = os.path.join(task["destinationPath"], task["fileName"])
        info = subprocess.run([FFMPEG, "-hide_banner", "-i", done], capture_output=True, text=True).stderr
        core.check("the file is 640x360 with sound", "640x360" in info and "Audio: aac" in info, (done, info[-400:]))
        seen.clear()
        server.busy_path = "/part_4.ts"
        server.attempts = []
        server.failures = 1
        long_url = base + "/long.m3u8"
        answer = request(core, "POST", "/add", paired,
                         dict(body, url=long_url, variant=long_url, direct=True, fileName="long.mp4"), timeout=60)
        core.check("227 segments accepted", answer.status == 200, answer.status)
        limits = []

        def observe_download():
            task = core.task(file_name="long.mp4")
            if not task:
                return None
            if task["status"] == "DOWNLOADING" and task.get("connections", 0) > 0:
                limits.append(task["connections"])
            return task if task["status"] == "COMPLETED" else None

        long_task = core.wait_for("long playlist download", observe_download, 90)
        core.check("parallelism recovers after the server is healthy",
                   limits and max(limits[limits.index(min(limits)):]) > min(limits), list(dict.fromkeys(limits)))
        paths = [p for p, _ in seen if p.endswith(".ts")]
        core.check("only segment 5 of 227 was retried",
                   sorted(paths) == sorted(["/part_%d.ts" % i for i in range(227)] + [server.busy_path]), paths)
        movie = os.path.join(long_task["destinationPath"], long_task["fileName"])
        decoded = subprocess.run([FFMPEG, "-v", "error", "-xerror", "-i", movie, "-progress", "pipe:1",
                                  "-f", "null", "-"], capture_output=True, text=True)
        core.check("all 1135 frames decode", decoded.returncode == 0 and "frame=1135" in decoded.stdout,
                   (decoded.stdout[-400:], decoded.stderr[-400:]))
        seen.clear()
        server.busy_path = None
        tail = ["/part_%d.ts" % i for i in range(220, 227)]
        server.tail = set(tail)
        tail_url = base + "/tail.m3u8"
        answer = request(core, "POST", "/add", paired,
                         dict(body, url=tail_url, variant=tail_url, direct=True, fileName="tail.mp4"), timeout=60)
        core.check("tail recovery accepted", answer.status == 200, answer.status)
        recovered = core.wait_task("COMPLETED", timeout=90, file_name="tail.mp4")
        paths = [p for p, _ in seen if p.endswith(".ts")]
        core.check("six 503s and one stalled response retry only the last seven segments",
                   sorted(paths) == sorted(["/part_%d.ts" % i for i in range(227)] + tail), paths)
        recovered_movie = os.path.join(recovered["destinationPath"], recovered["fileName"])
        with open(movie, "rb") as original, open(recovered_movie, "rb") as result:
            core.check("tail recovery produces the same MP4", original.read() == result.read())
        reset_url = base + "/reset.m3u8"
        seen.clear()
        server.attempts = []
        server.busy_path = "/reset-a.ts"
        server.failures = 6
        answer = request(core, "POST", "/add", paired,
                         dict(body, url=reset_url, variant=reset_url, direct=True, fileName="reset.mp4"), timeout=60)
        core.check("the discontinuous playlist is accepted", answer.status == 200, (answer.status, answer.body))
        error = core.wait_task("ERROR", timeout=90, file_name="reset.mp4")
        core.check("exhausted retries preserve the other segment",
                   len(server.attempts) == 6 and error["downloadedBytes"] == os.path.getsize(os.path.join(stream, "reset-b.ts")),
                   (server.attempts, error))
        core.action("Resume", id=error["id"])
        reset = core.wait_task("COMPLETED", timeout=60, task_id=error["id"])
        paths = [p for p, _ in seen if p.endswith(".ts")]
        core.check("resume requests only the missing segment",
                   paths.count("/reset-a.ts") == 7 and paths.count("/reset-b.ts") == 1, paths)
        core.check("the discontinuous playlist downloads", reset["status"] == "COMPLETED", reset)
        reset_file = os.path.join(reset["destinationPath"], reset["fileName"])
        decoded = subprocess.run([FFMPEG, "-hide_banner", "-i", reset_file, "-f", "null", "-"],
                                 capture_output=True, text=True)
        duration = re.search(r"Duration: 00:00:(\d+\.\d+)", decoded.stderr)
        core.check("both timeline periods and sound decode",
                   decoded.returncode == 0 and duration and 1.8 <= float(duration.group(1)) <= 2.4
                   and "Audio: aac" in decoded.stderr, decoded.stderr[-1000:])

        fake_folder = os.path.join(core.home, "tools", "yt-dlp-dir")
        for name in ("format-18.json", "format-bestvideo.json", "format-best.json"):
            with open(os.path.join(fake_folder, name), "w", encoding="utf-8") as fixture:
                json.dump({"protocol": "m3u8_native", "url": reset_url, "height": 360,
                           "http_headers": body["headers"]}, fixture)
        seen.clear()
        server.attempts = []
        server.busy_path = "/reset-b.ts"
        server.failures = 6
        page = "https://www.youtube.com/watch?v=fakevideo01"
        answer = request(core, "POST", "/add", paired,
                         {"url": page, "formatId": "18", "fileName": "resolved.mp4", "direct": True}, timeout=60)
        core.check("a page resolved to HLS is accepted", answer.status == 200, answer.status)
        failed = core.wait_task("ERROR", timeout=90, file_name="resolved.mp4")
        core.check("a resolved stream keeps its progress instead of restarting through yt-dlp",
                   len(server.attempts) == 6 and failed["downloadedBytes"] > 0, failed)
        core.action("Resume", id=failed["id"])
        core.wait_task("COMPLETED", timeout=60, task_id=failed["id"])
        paths = [p for p, _ in seen if p.endswith(".ts")]
        core.check("resolved stream resumes only the missing part",
                   paths.count("/reset-a.ts") == 1 and paths.count("/reset-b.ts") == 7, paths)
    except CheckFailed as failure:
        core.check(str(failure), False)
        print(core.log_text()[-2000:])
    finally:
        server.shutdown()
        core.finish()


if __name__ == "__main__":
    run()
