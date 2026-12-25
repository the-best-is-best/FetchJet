import argparse
import hashlib
import io
import json
from pathlib import Path
import struct
import subprocess
import zipfile


def loadable_elf(data):
    if not data.startswith(b"\x7fELF"):
        return None
    cls, endian = data[4], {1: "<", 2: ">"}.get(data[5])
    if cls not in (1, 2) or endian is None:
        raise ValueError("Invalid ELF class or byte order")
    elf_type, machine = struct.unpack_from(endian + "HH", data, 16)
    if elf_type not in (2, 3):
        return None
    if cls == 2:
        offset = struct.unpack_from(endian + "Q", data, 32)[0]
        entry_size, count = struct.unpack_from(endian + "HH", data, 54)
        fmt = endian + "IIQQQQQQ"
    else:
        offset = struct.unpack_from(endian + "I", data, 28)[0]
        entry_size, count = struct.unpack_from(endian + "HH", data, 42)
        fmt = endian + "IIIIIIII"
    if entry_size < struct.calcsize(fmt) or offset + entry_size * count > len(data):
        raise ValueError("Invalid ELF program header table")
    loads = []
    for i in range(count):
        v = struct.unpack_from(fmt, data, offset + i * entry_size)
        if v[0] == 1:
            file_offset, address, alignment = (v[2], v[3], v[7]) if cls == 2 else (v[1], v[2], v[7])
            loads.append((file_offset, address, alignment))
    if not loads:
        raise ValueError("Loadable ELF has no LOAD segments")
    return {"elfClass": cls, "machine": machine, "loadAlignments": [x[2] for x in loads],
            "valid16K": all(a >= 16384 and (o - v) % 16384 == 0 for o, v, a in loads)}


def inspect(apk, zipalign, log_dir):
    align = subprocess.run([str(zipalign), "-v", "-c", "-P", "16", "4", str(apk)], capture_output=True, text=True)
    (log_dir / f"{apk.stem}-zipalign.log").write_text(align.stdout + align.stderr, encoding="utf-8")
    direct, nested = [], []
    with zipfile.ZipFile(apk) as z:
        for name in z.namelist():
            if not name.startswith("lib/") or name.endswith("/"):
                continue
            data = z.read(name)
            entry = loadable_elf(data)
            if entry:
                direct.append({"member": name, "sha256": hashlib.sha256(data).hexdigest(), **entry})
            elif name.endswith("libpythonslim.zip.so"):
                with zipfile.ZipFile(io.BytesIO(data)) as runtime:
                    for member in runtime.namelist():
                        if member.endswith("/"):
                            continue
                        value = runtime.read(member)
                        entry = loadable_elf(value)
                        if entry:
                            nested.append({"member": member, "sha256": hashlib.sha256(value).hexdigest(), **entry})
    abi_machines = {"arm64-v8a": 183, "x86_64": 62}
    abis = {x["member"].split("/")[1] for x in direct}
    if len(abis) != 1 or next(iter(abis)) not in abi_machines:
        raise ValueError(f"Expected exactly one 64-bit APK ABI: {abis}")
    abi = next(iter(abis))
    relevant = direct + nested
    bad = [x for x in relevant if x["elfClass"] != 2 or x["machine"] != abi_machines[abi] or not x["valid16K"]]
    print(f"{apk.name}: zipalign={align.returncode}; {len(direct)} direct, {len(nested)} nested ELF; {len(bad)} invalid")
    return {"abi": abi, "apk": apk.name, "size": apk.stat().st_size,
            "sha256": hashlib.sha256(apk.read_bytes()).hexdigest(), "zipalignExit": align.returncode,
            "apkElf": direct, "nestedPythonElf": nested, "invalid": bad,
            "passed": bool(direct) and align.returncode == 0 and not bad}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--zipalign", required=True, type=Path)
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("apk", nargs="+", type=Path)
    args = parser.parse_args()
    args.out.parent.mkdir(parents=True, exist_ok=True)
    report = [inspect(p, args.zipalign, args.out.parent) for p in args.apk]
    args.out.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    raise SystemExit(0 if all(x["passed"] for x in report) else 1)


if __name__ == "__main__":
    main()
