import functools
import http.server
import os
import re
import shutil
import subprocess
import sys
import threading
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
            super().do_GET()

    made = http.server.ThreadingHTTPServer(("127.0.0.1", 0), functools.partial(Handler, directory=folder))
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
        ext = {"X-FetchJet": "1", "Origin": ORIGIN, "User-Agent": EDGE, "X-FetchJet-Ext": "3.8.0", "X-FetchJet-Pairing": "1"}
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

        answer = request(core, "POST", "/add", paired,
                         dict(body, variant=base + "/v360.m3u8", review=True, fileName="reviewed.mp4"), timeout=60)
        core.check("the arrow beside a quality is accepted", answer.status == 200, (answer.status, answer.body))
        core.pump(6)
        dialog = core.snapshot("add")
        chosen = [q for q in core.rows("addQualities") if q.get("selected")]
        core.check("it opens the Add dialog and downloads nothing yet",
                   dialog.get("visible") and not core.rows("tasks"), (dialog.get("visible"), core.rows("tasks")))
        core.check("with the asked quality chosen", len(chosen) == 1 and "360" in str(chosen[0]), core.rows("addQualities"))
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
        answer = request(core, "POST", "/add", paired,
                         dict(body, variant=base + "/v360.m3u8", direct=True, fileName="picked.mp4"), timeout=60)
        core.check("the lower quality is accepted", answer.status == 200, (answer.status, answer.body))
        task = core.wait_task(["COMPLETED", "ERROR"], timeout=90, url_part="v360")
        core.check("it downloads", task["status"] == "COMPLETED", task)
        paths = [p for p, _ in seen]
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
        reset_url = base + "/reset.m3u8"
        answer = request(core, "POST", "/add", paired,
                         dict(body, url=reset_url, variant=reset_url, direct=True, fileName="reset.mp4"), timeout=60)
        core.check("the discontinuous playlist is accepted", answer.status == 200, (answer.status, answer.body))
        reset = core.wait_task(["COMPLETED", "ERROR"], timeout=90, file_name="reset.mp4")
        core.check("the discontinuous playlist downloads", reset["status"] == "COMPLETED", reset)
        reset_file = os.path.join(reset["destinationPath"], reset["fileName"])
        decoded = subprocess.run([FFMPEG, "-hide_banner", "-i", reset_file, "-f", "null", "-"],
                                 capture_output=True, text=True)
        duration = re.search(r"Duration: 00:00:(\d+\.\d+)", decoded.stderr)
        core.check("both timeline periods and sound decode",
                   decoded.returncode == 0 and duration and 1.8 <= float(duration.group(1)) <= 2.4
                   and "Audio: aac" in decoded.stderr, decoded.stderr[-1000:])
    except CheckFailed as failure:
        core.check(str(failure), False)
        print(core.log_text()[-2000:])
    finally:
        server.shutdown()
        core.finish()


if __name__ == "__main__":
    run()
