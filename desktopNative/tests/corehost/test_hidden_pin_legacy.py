"""Isolated synthetic 2.3 verifier migration on the actual desktop core."""
import json
import os
from pathlib import Path
import subprocess
import sys

os.environ["FETCHJET_NO_USAGE_PING"] = "1"
from corehost import Core
from test_hidden import open_hidden, type_pin, chrome_of

NAME = "hidden-pin-legacy"
OLD_HASH = "eb27703e32fbd7b0fe9a5965503cd1cc72eecf1da1265c50196110b0ea737f87"


def seed_old_lock(core):
    (Path(core.home) / "hidden.json").write_text(json.dumps({
        "lockType": "pin",
        "salt": "00112233445566778899aabbccddeeff",
        "hash": OLD_HASH
    }), encoding="utf-8")


def stored(core):
    return json.loads((Path(core.home) / "hidden.json").read_text(encoding="utf-8"))


def restart():
    core = Core(NAME, fresh=False)
    try:
        core.check("upgraded verifier persisted", stored(core).get("hashVersion") == 1)
        alert = open_hidden(core, "4321")
        core.check("legacy four-digit PIN still opens fresh process", alert is None and chrome_of(core)["hiddenOpen"])
    finally:
        core.finish()


def run():
    core = Core(NAME, before_start=seed_old_lock)
    try:
        core.check("legacy verifier loaded before authentication", stored(core).get("hash") == OLD_HASH)
        alert = open_hidden(core, "0000")
        core.check("wrong PIN refused and legacy verifier retained", alert is not None and stored(core).get("hash") == OLD_HASH)
        type_pin(core, "4321")
        core.check("legacy PIN unlocks and screen opens", chrome_of(core)["hiddenOpen"])
        value = stored(core)
        core.check("successful unlock persists new verifier only", value.get("hashVersion") == 1 and value.get("hash") != OLD_HASH)
    finally:
        core.shutdown()
    if core.failures:
        sys.exit(1)
    result = subprocess.run([sys.executable, __file__, "--restart"], check=False,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    print(result.stdout, flush=True)
    sys.exit(result.returncode)


if __name__ == "__main__":
    restart() if "--restart" in sys.argv else run()
