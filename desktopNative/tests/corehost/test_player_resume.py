import glob
import json
import os
import subprocess
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from corehost import Core, CheckFailed, window_runner, PLAYER_EXE, PLAYER_LIBMPV, install_libmpv
from test_hidden import add_and_wait
from test_player_subtitles import make_media, run_app, sound_states, task_path, wait

PORT = int(os.environ.get("FJ_PLAYER_RESUME_PORT", "18271"))
BASE = "http://127.0.0.1:%d" % PORT


def positions(core):
    for path in glob.glob(os.path.join(core.home, "**", "player_progress_positions.json"), recursive=True):
        return {key: int(value) for key, value in json.load(open(path, encoding="utf-8")).items()}
    return {}


def probe_positions(log):
    found = []
    command = ""
    for line in log.splitlines():
        if not line.startswith("  "):
            command = line
        elif line.strip().startswith("sound ") and command.startswith("probe "):
            print("    " + command)
            found.append(command)
    return found


def at(command):
    for part in command.split(" "):
        if part.startswith("position=") or part.startswith("pos="):
            return float(part.split("=", 1)[1].split("/")[0])
    return -1.0


def window_part(core, ids):
    movie, plain = ids["movie.mp4"], ids["plain.mp4"]
    play = [{"type": "RowQuickAction", "id": movie}, *wait(8)]
    probe = [{"player": "probe"}]

    print("stop at 20 s, close the player, open the video again")
    log = run_app(core, "resume-close", play + [{"player": "pause"}, {"player": "seek", "value": 20.0}, *wait(4),
                                                {"player": "close"}, *wait(4)] + play + [{"player": "pause"}, *wait(2)] + probe + [*wait(30)], "")
    kept = positions(core).get(movie, 0)
    core.check("the position is on disk, at or after 20 s", 20000 <= kept <= 30000, positions(core))
    found = probe_positions(log)
    core.check("opened again: it continues from there", len(found) == 1 and 20.0 <= at(found[0]) <= 30.0, found)

    print("the program is killed while playing, then started again")
    run_app(core, "resume-kill", play + [{"player": "seek", "value": 12.0}, *wait(60)], "", capture_after=500 * 22)
    killed = positions(core).get(movie, 0)
    core.check("killed while playing: the last seconds are on disk", 13000 <= killed <= 36000, positions(core))
    log = run_app(core, "resume-after-kill", play + [{"player": "pause"}, *wait(2)] + probe + [*wait(30)], "")
    found = probe_positions(log)
    core.check("after the kill it continues from there", len(found) == 1 and at(found[0]) >= killed / 1000.0 - 0.5, [killed, found])

    print("each video keeps its own place; a video that reaches its end starts over")
    run_app(core, "resume-end", play + [{"player": "pause"}, {"player": "seek", "value": 30.0}, *wait(4), {"player": "pause"}, *wait(34)], "")
    core.check("the finished video has no saved place", movie not in positions(core), positions(core))
    log = run_app(core, "resume-from-start", play + [{"player": "pause"}, *wait(2)] + probe + [*wait(30)], "")
    found = probe_positions(log)
    core.check("it opens from the start", len(found) == 1 and 0.0 <= at(found[0]) < 12.0, found)
    core.check("the short video saved nothing", plain not in positions(core), positions(core))


def run():
    missing = [p for p in [PLAYER_EXE, *window_runner(), PLAYER_LIBMPV] if not os.path.isfile(p)]
    if missing:
        print("SKIP, missing: " + ", ".join(missing))
        return
    core = Core("player_resume")
    media = os.path.join(core.work, "site")
    make_media(media)
    server = subprocess.Popen([sys.executable, "-m", "http.server", str(PORT), "--bind", "127.0.0.1", "--directory", media],
                              stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    time.sleep(1.5)
    try:
        core.pump(0.5)
        install_libmpv(core.home, PLAYER_LIBMPV)
        tasks = {name: add_and_wait(core, BASE + "/" + name, name) for name in ["movie.mp4", "plain.mp4"]}
        core.check("the media is downloaded", all(t and t["status"] == "COMPLETED" for t in tasks.values()), [t and t["status"] for t in tasks.values()])
        ids = {name: t["id"] for name, t in tasks.items()}
        core.pump(3.0)
    except CheckFailed as failure:
        print("FAILED: " + str(failure))
        server.terminate()
        core.finish()
        return
    finally:
        server.terminate()
    core.shutdown()
    try:
        window_part(core, ids)
    except CheckFailed as failure:
        print("FAILED: " + str(failure))
    print("%d checks, %d failed" % (core.checks, len(core.failures)))
    sys.stdout.flush()
    os._exit(1 if core.failures else 0)


if __name__ == "__main__":
    run()
