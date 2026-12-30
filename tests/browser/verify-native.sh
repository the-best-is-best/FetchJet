#!/bin/sh
set -eu
cd "$(dirname "$0")/../.."
: "${SLINT_DIR:?Set the existing local Slint C++ SDK root}"
tools="$(cd "$1" && pwd)"
case "$(uname -s):$(uname -m)" in
  Darwin:arm64)
    platform=macosArm64
    task=linkDebugSharedMacosArm64
    host=FetchJet.app/Contents/MacOS/FetchJet
    core=libfjcore.dylib
    ;;
  Linux:x86_64)
    platform=linuxX64
    task=linkDebugSharedLinuxX64
    host=FetchJet
    core=libfjcore.so
    ;;
  *) exit 2 ;;
esac
output="$PWD/build/browser-$(uname -s | tr A-Z a-z)"
mkdir -p "$output"
FJ_CORE_WORK="$(mktemp -d "$output/check-XXXXXXXX")"
export FJ_CORE_WORK
export FETCHJET_NO_USAGE_PING=1
cmp desktopNative/host/win/browser/contract.h "$tools/browser/windows/contract.h"
sh "$tools/browser/posix/build.sh"
python3 -B "$tools/browser/posix/test.py"
sh gradlew --offline --no-daemon --max-workers=2 --project-cache-dir "$output/gradle" \
    -Pfetchjet.nativeDesktop=true ":desktopNativeCore:$task"
cmake -S desktopNative -B "$output" -DSLINT_DIR="$SLINT_DIR" -DFJ_CORE_KIND=debugShared
cmake --build "$output" --parallel 2
source="desktopNative/core/build/bin/$platform/debugShared/$core"
dest="$(dirname "$output/$host")/$core"
if [ "$platform" = linuxX64 ]; then
    cmake -E copy_if_different "$source" "$dest"
    cmp "$source" "$dest"
else
    codesign --verify --deep --strict "$output/FetchJet.app"
    test "$(dwarfdump --uuid "$source" | cut -d' ' -f2)" = "$(dwarfdump --uuid "$dest" | cut -d' ' -f2)"
fi
python3 -B desktopNative/tests/corehost/test_add_source.py
python3 -B desktopNative/tests/corehost/test_browser_transfer.py
python3 -B desktopNative/tests/corehost/browser_host_smoke.py "$output/$host" \
    --fixture "$tools/browser/posix/build/fixture"
