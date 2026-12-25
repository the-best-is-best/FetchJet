"""Exercise the real native Settings presentation using only isolated homes."""
import argparse
import os
from pathlib import Path
import subprocess
import sys


def check_phase(core_path, out, phase):
    os.environ["FJ_CORE_WORK"] = str(out / "isolated-core")
    os.environ["FJ_TEST_RELEASE"] = "1"
    os.environ["FETCHJET_NO_USAGE_PING"] = "1"
    dll_dir = os.add_dll_directory(str(core_path.parent)) if os.name == "nt" else None
    import corehost as host
    host.dll_path = lambda release=False: str(core_path)
    expected = phase != "clean"

    def setup(core):
        home = Path(core.home)
        marker = home / "task_protection_warning"
        if phase == "first":
            marker.write_text("1", encoding="utf-8")
        if phase == "restart":
            assert marker.read_text(encoding="utf-8") == "1"
        if phase != "restart":
            (home / "settings.properties").write_text("language=en\n", encoding="utf-8")

    core = host.Core("warning" if expected else "clean", fresh=False, release=True, before_start=setup)
    try:
        core.pump(.6)
        core.action("OpenSettings")
        sections = core.wait_for("Settings navigation", lambda: (core.snapshot("settingsNav") or {}).get("sections"))
        title = "Secure storage unavailable"
        tone = host.ENUMS["ToneCode"].index("ERROR")
        if expected:
            assert sections[0].get("hint") == title, sections[0].get("hint")
            assert sections[0].get("hintTone") == tone
        else:
            assert sections[0].get("hint") != title
        core.action("SetSettingsSection", index=0)
        rows = core.wait_for("General Settings rows", lambda: core.rows("settingsRows"))
        found = [row for row in rows if "Some download links or sign-in details could not be protected" in row.get("title", "")]
        assert bool(found) == expected, "Warning row missing or incorrectly shown"
        if expected:
            assert found[0].get("tone") == tone
        print(f"{phase}: Settings warning visibility verified", flush=True)
    finally:
        core.shutdown()
        if dll_dir:
            dll_dir.close()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--core", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--phase", choices=("first", "restart", "clean"))
    args = parser.parse_args()
    core = args.core.resolve(strict=True)
    out = args.out.resolve()
    if args.phase:
        assert out.is_dir()
        check_phase(core, out, args.phase)
        return
    out.mkdir(parents=True, exist_ok=False)
    for phase in ("first", "restart", "clean"):
        subprocess.run([sys.executable, str(Path(__file__).resolve()), "--core", str(core),
                        "--out", str(out), "--phase", phase], timeout=60, check=True)


if __name__ == "__main__":
    main()
