import os
import re
import socket
import subprocess
import struct
import sys
import time
from pathlib import Path

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from test_torrent import Seeder, TORRENT_DLL, SEED_EXE, find_file
from corehost import Core, sha256_of_file


def read_exact(sock, count):
    result = bytearray()
    while len(result) < count:
        packet = sock.recv(count - len(result))
        if not packet:
            raise EOFError("peer disconnected")
        result.extend(packet)
    return bytes(result)


def request_piece(port, info_hash, seconds=10, source_ip="127.0.0.1"):
    """Probe a local peer's data plane, not its reported status or upload rate."""
    # A missing source IP is a broken fixture, never evidence of zero upload.
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as probe:
        probe.bind((source_ip, 0))
    end = time.monotonic() + seconds
    try:
        with socket.create_connection(("127.0.0.1", port), timeout=2, source_address=(source_ip, 0)) as sock:
            sock.settimeout(2)
            sock.sendall(b"\x13BitTorrent protocol" + b"\x00" * 8
                         + info_hash + b"-FJ0001-" + os.urandom(12))
            reply = read_exact(sock, 68)
            if reply[0:20] != b"\x13BitTorrent protocol" or reply[28:48] != info_hash:
                return b""
            print(f"Peer {port} handshake accepted from {source_ip}", flush=True)
            sock.sendall(struct.pack("!IB", 1, 2))  # interested
            while time.monotonic() < end:
                sock.settimeout(max(0.05, end - time.monotonic()))
                size = struct.unpack("!I", read_exact(sock, 4))[0]
                if size == 0:
                    continue
                if size > 1024 * 1024:
                    raise AssertionError("unexpected oversized local peer message")
                body = read_exact(sock, size)
                if body[0] == 1:  # unchoke
                    sock.sendall(struct.pack("!IBIII", 13, 6, 0, 0, 16384))
                elif body[0] == 7 and len(body) > 9:  # actual piece data
                    assert struct.unpack("!II", body[1:9]) == (0, 0)
                    return body[9:]
    except (OSError, EOFError):
        pass
    return b""


def run():
    assert os.path.isfile(TORRENT_DLL) and os.path.isfile(SEED_EXE)
    work_name = "torrent-completed-no-upload-" + str(time.time_ns())
    core = Core(work_name, fresh=False)
    seeder = None
    try:
        core.pump(0.3)
        folder = Path(core.work) / "seed"
        folder.mkdir()
        seeder = Seeder("dir=" + str(folder), "out=" + str(folder / "fixture.torrent"),
                        "name=no-upload", "files=payload.bin:2097152", "piece=65536", "life=180")
        seed = seeder.ready()
        assert seed, seeder.lines[-8:]
        source = folder / "no-upload" / "payload.bin"
        expected_block = source.read_bytes()[:16384]
        info_hash = bytes.fromhex(seed["hash"])
        assert request_piece(int(seed["peer"]), info_hash) == expected_block, "positive-control seeder did not serve the expected piece"
        print("Positive control: source peer returned 16384 exact payload bytes", flush=True)

        core.action("SetUrl", text=seed["torrent"])
        core.action("ShowAddDialog", show=True)
        core.wait_for("torrent ready", lambda: (core.snapshot("add") or {}).get("primaryEnabled")
                      and bool(core.rows("addTorrentFiles")), 30)
        core.action("StartDownload")
        task = core.wait_task("COMPLETED", timeout=100, url_part="fixture.torrent")
        downloaded = find_file(core.downloads, "no-upload/payload.bin")
        assert downloaded and sha256_of_file(downloaded) == sha256_of_file(source), "completed file is not exact"

        def app_port():
            for line in reversed(seeder.lines):
                if line.startswith("ANNOUNCE ") and ("hash=" + seed["hash"]) in line:
                    match = re.search(r"\bport=(\d+)", line)
                    if match and int(match.group(1)) not in (0, int(seed["peer"])):
                        return int(match.group(1))
            return None

        port = core.wait_for("FetchJet tracker announcement with listening port", app_port, 20)
        assert port, seeder.lines[-8:]
        print(f"FetchJet listening on {port}, source peer on {seed['peer']}", flush=True)
        for attempt in range(3):
            payload = request_piece(port, info_hash, source_ip="127.0.0.1")
            assert not payload, f"completed FetchJet still serves piece payload ({len(payload)} bytes)"
            core.pump(0.4)
        assert request_piece(int(seed["peer"]), info_hash) == expected_block, "positive-control seeder stopped unexpectedly"
        assert core.task(task_id=task["id"])["status"] == "COMPLETED"
        print("Completed FetchJet: zero piece payload on three requests; file SHA-256 unchanged", flush=True)
        # Opening details and checking the completed file must not reactivate data sharing.
        core.action("RowClick", id=task["id"])
        core.wait_for("torrent details", lambda: (core.snapshot("torrentDetails") or {}).get("shown"), 15)
        core.action("TorrentRecheck")
        core.pump(4.0)
        core.wait_for("pieces checked", lambda: (core.snapshot("torrentDetails") or {}).get("piecesFraction", 0) >= 1.0, 45)
        assert not request_piece(port, info_hash, source_ip="127.0.0.1"), "recheck reactivated piece sharing"
        assert sha256_of_file(downloaded) == sha256_of_file(source)

        print("Check again: verification completed without serving payload", flush=True)

        # Reopening must use a fresh app process, not restart the singleton
        # core in the same Python process (fj_start rejects that lifecycle).
        core.shutdown()
        core = None
        before_reopen = len(seeder.lines)
        result = subprocess.run(
            [sys.executable, __file__, "--restore", work_name, task["id"],
             str(downloaded), sha256_of_file(source), str(port), seed["hash"]],
            check=False, timeout=65
        )
        assert result.returncode == 0, f"reopened app exited {result.returncode}"
        started_again = [line for line in seeder.lines[before_reopen:] if
                         line.startswith("ANNOUNCE ") and "event=started" in line
                         and seed["hash"] in line]
        assert not started_again, f"completed torrent reannounced as started after restart: {started_again}"
        print("Recheck and reopen: completed task stayed stopped, exact file retained", flush=True)
    finally:
        if core is not None:
            core.shutdown()
        if seeder:
            seeder.stop()


def verify_reopened(work_name, task_id, downloaded, expected_sha, port, info_hash):
    core = Core(work_name, fresh=False)
    try:
        restored = core.wait_task("COMPLETED", timeout=20, task_id=task_id)
        core.pump(5.0)
        assert restored["id"] == task_id and sha256_of_file(downloaded) == expected_sha
        assert not request_piece(int(port), bytes.fromhex(info_hash), source_ip="127.0.0.1")
        assert core.task(task_id=task_id)["status"] == "COMPLETED"
    finally:
        core.shutdown()


if __name__ == "__main__":
    if len(sys.argv) > 1 and sys.argv[1] == "--restore":
        verify_reopened(*sys.argv[2:])
    else:
        run()