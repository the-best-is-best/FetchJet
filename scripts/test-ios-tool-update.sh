#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p build/ios-tool-update-proof
swiftc iosApp/iosApp/VerifiedMediaTool.swift scripts/tests/ios_tool_update/main.swift -o build/ios-tool-update-proof/test
work=$(mktemp -d "$PWD/build/ios-tool-update-proof/run.XXXXXX")
build/ios-tool-update-proof/test "$work"
