"""A portable host must refuse an untrusted update before changing its files.

A successful signed update requires an authentic release fixture; an unsigned
locally generated ZIP must never be treated as a positive installation test.
"""
import hashlib
import os
import pathlib
import shutil
import subprocess
import sys
import tempfile
import time
import zipfile

HERE = pathlib.Path(__file__).resolve().parent
NATIVE = HERE.parent.parent
BUILD = pathlib.Path(os.environ.get("FJ_HOST_DIR", str(NATIVE / "build" / "Release")))


def sha(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def run():
    if not (BUILD / "FetchJet.exe").is_file():
        raise SystemExit("build the Windows host first")
    work_env = os.environ.get("FJ_HOST_WORK")
    if work_env:
        work = pathlib.Path(work_env)
        work.mkdir(parents=True, exist_ok=False)
    else:
        work = pathlib.Path(tempfile.mkdtemp(prefix="fj-portable-security-"))
    app = work / "app"
    shutil.copytree(BUILD, app)
    exe = app / "FetchJet.exe"
    (app / "FetchJet.portable").write_text("portable\n")
    data = app / "data"
    data.mkdir(exist_ok=True)
    keep = data / "keep.txt"
    keep.write_text("test user data\n")
    downloads = work / "fetchjet-update"
    downloads.mkdir()
    archive = downloads / "FetchJet-9.9.9-windows-portable.zip"
    with zipfile.ZipFile(archive, "w") as z:
        z.writestr("FetchJet.exe", b"inert fixture, never an executable")
        z.writestr("FetchJet.portable", "portable\n")
    (downloads / (archive.name + ".sig")).write_text("not-a-valid-signature")
    original_exe, original_archive = sha(exe), sha(archive)
    env = dict(os.environ, FJ_TEST_INSTALL_UPDATE=str(archive), FETCHJET_NO_USAGE_PING="1")
    env.pop("FETCHJET_HOME", None)
    log_path = work / "host.log"
    with log_path.open("w", encoding="utf-8") as output:
        proc = subprocess.Popen([str(exe), "--debug", "--no-bridge", "--no-auto-downloads", "--no-focus"],
                                cwd=app, env=env, stdout=output, stderr=subprocess.STDOUT,
                                creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        try:
            app_log = data / ".fetch_jet" / "logs" / "app.log"
            deadline = time.monotonic() + 25
            observed = ""
            while time.monotonic() < deadline and proc.poll() is None:
                observed = log_path.read_text(encoding="utf-8", errors="replace")
                if app_log.is_file():
                    observed += app_log.read_text(encoding="utf-8", errors="replace")
                if "the update failed" in observed.lower() and "signature" in observed.lower():
                    break
                time.sleep(.2)
            assert "the update failed" in observed.lower() and "signature" in observed.lower(), observed[-500:]
            assert proc.poll() is None, "portable application should stay open"
            assert sha(exe) == original_exe
            assert sha(archive) == original_archive
            assert keep.read_text() == "test user data\n"
            assert not list(app.rglob("*.fjold"))
            print("unsigned portable update is refused; executable, archive and user data unchanged")
        finally:
            # Only stop this isolated test process, after the rejection has been observed.
            if proc.poll() is None:
                proc.terminate()
                proc.wait(timeout=10)


if __name__ == "__main__":
    run()
