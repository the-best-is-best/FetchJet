"""Create only a deterministic, uncompressed RAR5 storage-test fixture.

Format reference: https://www.rarlab.com/technote.htm
Validate the output with an independently installed 7-Zip (7z t) before use.
No production archiver or third-party archive contents are involved.
"""
import argparse
import random
import struct
import zlib
from pathlib import Path


def vint(value):
    result = bytearray()
    while value >= 128:
        result.append((value & 127) | 128)
        value >>= 7
    result.append(value)
    return bytes(result)


def header(fields):
    encoded = vint(len(fields)) + fields
    return struct.pack("<I", zlib.crc32(encoded)) + encoded


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("output", type=Path)
    parser.add_argument("--mib", type=int, choices=(3, 32, 64), default=32)
    args = parser.parse_args()
    payload = random.Random(2512).randbytes(args.mib * 1024 * 1024)
    name = b"fixture.bin"
    # Single-volume main, store-only file with CRC32, and final block.
    main_header = header(bytes((1, 0, 0)))
    file_fields = (bytes((2, 2)) + vint(len(payload)) + vint(4)
                   + vint(len(payload)) + vint(0o100644)
                   + struct.pack("<I", zlib.crc32(payload))
                   + vint(0) + vint(1) + vint(len(name)) + name)
    with args.output.open("xb") as out:
        out.write(b"Rar!\x1a\x07\x01\x00")
        out.write(main_header)
        out.write(header(file_fields))
        out.write(payload)
        out.write(header(bytes((5, 0, 0))))


if __name__ == "__main__":
    main()
