#!/bin/bash
# Usage: scripts/test-ios-ffmpeg-bridge.sh <booted simulator UDID>
# Runs the real production Swift/C adapter and pinned iOS FFmpeg, not a mock.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SIM="${1:?Provide a booted simulator UDID}"
ARTIFACT="$ROOT/build/ios-ffmpeg-bridge-test"
mkdir -p "$ARTIFACT"
RUN=$(mktemp -d "$ARTIFACT/run.XXXXXX")
bash "$ROOT/scripts/ios-prepare-ffmpeg.sh"
SDK=$(xcrun --sdk iphonesimulator --show-sdk-path)
SRC="$ROOT/iosApp/iosApp"
LIB="$ROOT/iosApp/Frameworks/MunimFFmpeg.xcframework/ios-arm64_x86_64-simulator/libmunimffmpeg.a"
xcrun --sdk iphonesimulator clang -target arm64-apple-ios15.1-simulator -isysroot "$SDK" -c "$SRC/MunimLog.c" -o "$RUN/MunimLog.o"
xcrun swiftc -target arm64-apple-ios15.1-simulator -sdk "$SDK" -import-objc-header "$SRC/MunimBridge.h" \
  "$SRC/EmbeddedFFmpeg.swift" "$ROOT/scripts/tests/ios_ffmpeg_bridge/main.swift" "$RUN/MunimLog.o" "$LIB" \
  -framework AudioToolbox -framework VideoToolbox -framework CoreMedia -framework AVFoundation -framework CoreVideo \
  -framework Security -framework CoreText -framework CoreGraphics -framework Foundation -framework Metal \
  -lz -lbz2 -liconv -lc++ -o "$RUN/bridge-probe"
xcrun simctl spawn "$SIM" "$RUN/bridge-probe" "$RUN" | tee "$RUN/result.log"
