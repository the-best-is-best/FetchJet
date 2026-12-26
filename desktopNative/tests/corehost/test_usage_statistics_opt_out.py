"""Local profile only: no real usage ping or real user settings."""
import os
from pathlib import Path
import subprocess
import sys

os.environ["FETCHJET_NO_USAGE_PING"] = "1"
from corehost import Core
from test_settings import nav, row, open_page

NAME = "usage-statistics-opt-out"


def open_general(core):
    core.action("OpenSettings")
    core.pump(0.5)
    titles = [s.get("title") for s in nav(core).get("sections", [])]
    open_page(core, titles.index(core.strings()["sectionGeneral"]))


def is_enabled(core):
    value = row(core, "usageStatistics")
    assert value.get("id") == "usageStatistics", value
    return value.get("checked", False)


def verify_restart():
    core = Core(NAME, fresh=False)
    try:
        open_general(core)
        core.check("opt-out restored after restart", not is_enabled(core))
        core.check("test exclusion did not create an installation ID",
                   not list(Path(core.home).rglob("usage.properties")))
        if not core.failures:
            print("FRESH PROCESS: usage statistics disabled", flush=True)
    finally:
        core.finish()


def failed_save():
    def block_temp_file(core):
        (Path(core.home) / "usage-statistics-enabled.tmp").mkdir()
    core = Core(NAME + "-failed-save", before_start=block_temp_file)
    try:
        open_general(core)
        core.check("fresh profile initially enabled", is_enabled(core))
        core.action("SettingToggle", id="usageStatistics", on=False)
        core.pump(0.5)
        core.check("disabled in this session even if save fails", not is_enabled(core))
        item = row(core, "usageStatistics")
        core.check("persistence failure visible", "Could not save" in str(item), item)
        core.check("no false claim of a persisted file", not (Path(core.home) / "usage-statistics-enabled").exists())
        if not core.failures:
            print("FAILED SAVE: disabled now and visible warning", flush=True)
    finally:
        core.finish()


def run():
    core = Core(NAME)
    try:
        open_general(core)
        core.check("existing default enabled", is_enabled(core))
        core.action("SettingToggle", id="usageStatistics", on=False)
        core.pump(0.5)
        core.check("switch now unchecked", not is_enabled(core))
        files = list(Path(core.home).rglob("usage-statistics-enabled"))
        core.check("persisted opt-out exact", len(files) == 1 and files[0].read_text().strip() == "false")
    finally:
        core.shutdown()
    result = subprocess.run([sys.executable, __file__, "--restart"], check=False,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    print(result.stdout, flush=True)
    assert "FRESH PROCESS: usage statistics disabled" in result.stdout, result.stdout
    failed = subprocess.run([sys.executable, __file__, "--save-failure"], check=False,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    print(failed.stdout, flush=True)
    assert "FAILED SAVE: disabled now and visible warning" in failed.stdout, failed.stdout
    sys.exit(1 if core.failures or result.returncode or failed.returncode else 0)


if __name__ == "__main__":
    if "--restart" in sys.argv:
        verify_restart()
    elif "--save-failure" in sys.argv:
        failed_save()
    else:
        run()
