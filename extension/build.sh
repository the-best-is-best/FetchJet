#!/usr/bin/env bash
# Packages the extension for Chrome/Edge (zip) and Firefox (xpi = zip with the Firefox manifest).
set -euo pipefail
cd "$(dirname "$0")"
VERSION=$(sed -n 's/.*"version": *"\([^"]*\)".*/\1/p' manifest.json | head -1)
OUT=../build/extension
rm -rf "$OUT"; mkdir -p "$OUT/chrome" "$OUT/firefox"
FILES="background.js i18n _locales yt-core.js content.js guard.js popup.html popup.js options.html options.js icon16.png icon48.png icon128.png"
cp -R $FILES manifest.json platform.js "$OUT/chrome/"
cp -R $FILES "$OUT/firefox/"; cp manifest.firefox.json "$OUT/firefox/manifest.json"; cp platform.firefox.js "$OUT/firefox/platform.js"
( cd "$OUT/chrome"  && zip -q -r "../fetchjet-chrome-$VERSION.zip" . )
# Store build (Edge Add-ons / Chrome Web Store): same files without "key" - the stores give
# the extension their own ID and refuse a manifest that pins one.
mkdir -p "$OUT/store"; cp -R $FILES platform.js "$OUT/store/"
grep -v '"key":' manifest.json > "$OUT/store/manifest.json"
( cd "$OUT/store" && zip -q -r "../fetchjet-store-$VERSION.zip" . )
( cd "$OUT/firefox" && zip -q -r "../fetchjet-firefox-$VERSION.xpi" . )
echo "Built:"; ls -1 "$OUT"/*.zip "$OUT"/*.xpi
echo
echo "Firefox: an unsigned .xpi only installs on Developer Edition / Nightly with"
echo "xpinstall.signatures.required=false, or temporarily via about:debugging."
echo "For normal Firefox, sign it: npx web-ext sign --channel unlisted --source-dir $OUT/firefox"
