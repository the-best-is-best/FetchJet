#!/bin/bash
# Fetch only the pinned, verified XCFramework slices. No third-party install script is executed.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
FW="$ROOT/iosApp/Frameworks"
CACHE="$ROOT/build/munim-ffmpeg-v0.11.0.tar.gz"
TARGET="$FW/MunimFFmpeg.xcframework"
ARCHIVE_SHA=4a39eb16b72f1b56378ca9cc741ddeddec3ee324e864a35ee4a46d0037359dab
URL=https://github.com/munimtechnologies/munim-ffmpeg/releases/download/v0.11.0/munim-ffmpeg-binaries.tar.gz
mkdir -p "$FW" "$ROOT/build"
verify_file() { [ -f "$1" ] && [ ! -L "$1" ] && [ "$(shasum -a 256 "$1" | awk '{print $1}')" = "$2" ]; }
verify_xcframework() {
  verify_file "$1/Info.plist" 8a25e4d0831d99a1960ed45239b040191e231c632ef2cd2c44bcea1817c424ff &&
  verify_file "$1/ios-arm64/libmunimffmpeg.a" 677a487da4a888011f5f61c44230f910a725e1b86fa1c4694ed1e0e5d83fac0b &&
  verify_file "$1/ios-arm64_x86_64-simulator/libmunimffmpeg.a" 19db7ddef2bbfe47be4f7c52928346b66b4bf59059194c85080c29da07c39511
}
if verify_xcframework "$TARGET"; then echo 'note: pinned Munim FFmpeg 9.1 verified'; exit 0; fi
if ! verify_file "$CACHE" "$ARCHIVE_SHA"; then
  TMP_DOWNLOAD=$(mktemp "$ROOT/build/munim-ffmpeg-download.XXXXXX")
  trap 'rm -f -- "$TMP_DOWNLOAD"' EXIT
  curl -fL --retry 2 --connect-timeout 15 -o "$TMP_DOWNLOAD" "$URL"
  verify_file "$TMP_DOWNLOAD" "$ARCHIVE_SHA" || { echo 'error: FFmpeg archive checksum mismatch'; exit 1; }
  mv -f -- "$TMP_DOWNLOAD" "$CACHE"
  trap - EXIT
fi
STAGE=$(mktemp -d "$FW/.munim-ffmpeg.XXXXXX")
trap 'rm -rf -- "$STAGE"' EXIT
python3 - "$CACHE" "$STAGE/MunimFFmpeg.xcframework" <<'PY'
import pathlib, sys, tarfile, shutil
archive, target = sys.argv[1], pathlib.Path(sys.argv[2])
paths = ('Info.plist', 'ios-arm64/libmunimffmpeg.a', 'ios-arm64_x86_64-simulator/libmunimffmpeg.a')
with tarfile.open(archive, 'r:gz') as source:
    for name in paths:
        member = source.getmember('ios/MunimFFmpeg.xcframework/' + name)
        if not member.isfile() or not 0 < member.size < 200 * 1024 * 1024:
            raise ValueError('Unexpected FFmpeg archive member: ' + name)
        dest = target / name
        dest.parent.mkdir(parents=True, exist_ok=True)
        with source.extractfile(member) as inp, dest.open('xb') as out:
            shutil.copyfileobj(inp, out)
PY
verify_xcframework "$STAGE/MunimFFmpeg.xcframework" || { echo 'error: FFmpeg library slice checksum mismatch'; exit 1; }
# Preserve an invalid prior cache as a backup rather than replacing it before validation.
if [ -e "$TARGET" ] || [ -L "$TARGET" ]; then mv -- "$TARGET" "$STAGE/previous"; fi
if ! mv -- "$STAGE/MunimFFmpeg.xcframework" "$TARGET"; then
  if [ -e "$STAGE/previous" ] || [ -L "$STAGE/previous" ]; then mv -- "$STAGE/previous" "$TARGET"; fi
  exit 1
fi
echo 'note: pinned Munim FFmpeg 9.1 installed and verified'
