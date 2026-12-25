"""Actual native startup and delivery of the highest bit in the existing bridge ABI."""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from corehost import Core, CheckFailed, CHANNELS


def run():
    core = Core("channel-mask-31")
    try:
        core.pump(0.7)
        core.check("last channel is ID31", CHANNELS["moreRows"] == 31)
        core.check("More is closed initially", not core.rows("moreRows"))
        core.changed = 0
        core.action("OpenSettings")
        core.wait_for("More rows published", lambda: len(core.rows("moreRows")) > 6, 15)
        core.pump(0.3)
        core.check("highest UInt bit delivered", bool(core.changed & (1 << 31)), hex(core.changed))
        core.check("chrome notification also delivered", bool(core.changed & (1 << CHANNELS["chrome"])), hex(core.changed))
    except CheckFailed as failure:
        core.check(str(failure), False)
        print(core.log_text()[-2000:])
    core.finish()


if __name__ == "__main__":
    run()