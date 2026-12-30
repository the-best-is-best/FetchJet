# Desktop Browser 2.5 private acceptance

Status on 2026-12-31 is HOLD. The existing app branch is review/cloud-r1-f7e775fa at ce861fb and the tools branch is feat/windows-browser-helper-v2 at 4069c1f. Both include pre-existing uncommitted work. Preserve both worktrees. The app still reports 2.4.0. The package test version 2.5.0 is local only.

## Entry and release gate

Use Add (+) → Open browser. The shared localized notice is used while no matching package is approved. There is no startup transfer. The existing SettingClick event transports the missing-tool notification without navigating to Settings. A verified installation opens the address panel. The user selects a link for review, then confirms in the normal Add dialog. The helper must never start an app download by itself.

BrowserPackage.kt has three empty records. A private candidate must match the actual host version, ABI, platform, release tag, sizes, exact SHA-256 digests, and one publisher SPKI from the existing public release key list. Detached signatures for both digests are checked before an offer. The installer is checked during staging, after moving and before revealing its folder. A successful download only reveals a verified installer for the owner to run through the OS. Never elevate FetchJet. A subsequent Add checks the installed executable again. There are no authorized signed packages in this handoff.

Review the final OS publisher separately. For Windows use browser/windows/review-release.ps1 with the approved certificate fingerprint and the signed helper and MSI. For Linux and macOS use browser/posix/inventory.py with the app root, immutable tag, signed executable and installer, each with its matching .sig. Independently inspect the installer and exact installed bytes, macOS Developer ID, team, notarization, package scripts, permissions and path. The inventory is a review candidate. Never use a fixture digest, unsigned local package or unsigned metadata to activate a host.

## Windows x64

Use the current app root in PowerShell 7 with the existing VS 2026, local Slint C++ SDK, WebView2 SDK, WiX 3.14, Python and OpenSSL on the process PATH. The SDK below is the existing local package. Verify its provenance before release work.

~~~powershell
$tools = (Resolve-Path ../../FetchJet-tools).Path
$win = Join-Path $tools browser/windows
$b = Join-Path $win build-phase1/runtime-harness-r1
& "$win/verify-local.ps1" -App "$PWD" -Sdk "$win/build-phase1/sdk-Microsoft.Web.WebView2-1.0.2903.40" -Build $b
python -B tests/browser/windows_tool.py $tools
.\gradlew.bat --offline --max-workers=2 :desktopNativeCore:linkDebugSharedMingwX64 '-Pfetchjet.nativeDesktop=true'
$env:_CL_='/MP2'
cmake -S desktopNative -B build/browser-host -G "Visual Studio 18 2026" -A x64 -DFJ_CORE_KIND=debugShared -DFJ_LEGACY=OFF -DFJ_TORRENT_DLL=
cmake --build build/browser-host --config Release --parallel 2
cmake -E copy_if_different desktopNative/core/build/bin/mingwX64/debugShared/fjcore.dll build/browser-host/Release/fjcore.dll
$env:FJ_CORE_WORK=Join-Path $PWD ("build/browser-local-"+[guid]::NewGuid())
python -B desktopNative/tests/corehost/test_add_source.py
python -B desktopNative/tests/corehost/test_browser_transfer.py
python -B desktopNative/tests/corehost/browser_host_smoke.py build/browser-host/Release/FetchJet.exe
& "$win/package-local.ps1" -Browser "$b/Release/FetchJetBrowser.exe" -Version 2.5.0
~~~

The original WebView2 run had 66/70. The notification can arrive after NavigationCompleted. Waiting for DownloadStarting yielded 70/70 four times. The additional exact one-shot ABI 1 check yielded 71/71. The separate surface test uses an inherited mapping, job, parent window, WebView2 controllers and intercepted responses. It passed tab creation, switching, close and one-shot review with stage 6 and exit 3. Policy checks passed including ASCII 15, v2 contract 464 and adapter 153. The actual compiled host and debug core downloaded and matched 32768 bytes from loopback after cancel and retry. These are separate tests. WiX built and unpacked an unsigned private MSI with one identical executable under ProgramFiles64Folder/FetchJetTools/Browser-v1. No installation was attempted.

## Linux x64 and canonical Apple Silicon Mac

Run from the matching app tree in a graphical session. Set TOOLS to the existing matching tools root and SLINT_DIR to the installed native Slint C++ SDK. Use the existing offline Gradle dependencies and localization submodule. The aggregate script uses two build workers, fresh test homes and a bridge-disabled host.

~~~sh
sh tests/browser/verify-native.sh "$TOOLS"
~~~

The aggregate script passed on WSLg with a fresh test home after the publisher check was added. The final host run wrote the matching file under build/browser-smoke-508faa4847b14f58b35c37b2169426fd/files. The corresponding Windows run used build/browser-smoke-0de2051ce35540dca34fe20cabccef7f/files.

On Ubuntu WSLg the SDK was $HOME/fetchjet-native/slint. The builds and individual checks ran with WebKitGTK 2.52.6, GTK 3.24.52 and the offline Kotlin/Native toolchain. Software graphics worked despite Mesa device warnings. The helper test exercises production rejection of invalid frames, loopback and oversize, and a separate loopback-only binary for tab switching, redirect, attachment and parent disconnect. The host smoke test validates the returned URL against the exact fixture address and forwards it through the host script interface. It checks the file bytes. This does not exercise protected installation, production spawn or a physical click on (+). Both Windows and Linux core tests checked 15 localized notices, no settings navigation, file picker cancellation, Add review, retry and transfer.

~~~sh
python3 -B "$TOOLS/browser/posix/package-linux.py" 2.5.0
~~~

The unsigned private DEB passed payload comparison and root-owned 0755 mode checks under /opt/fetchjet/browser-v1. Test dependency resolution separately on supported distributions.

No approved connected Mac or canonical Mac filesystem was exposed. No Mac branch was changed. Use the existing canonical Mac checkout only, after the owner has reconciled the listed app and helper sources there. Require Xcode command line tools, the local macOS Slint SDK and a logged-in desktop session. Run the aggregate script above on arm64, then run the private inspection build below.

~~~sh
sh "$TOOLS/browser/posix/package-mac.sh" 2.5.0
~~~

Record OS, architectures, SDK versions, actual checkout IDs, native build output, WKWebView redirect and review, tab state, parent loss, live host transfer digest, and the package payload. Verify the fixed /Library/FetchJetTools/Browser-v1/FetchJetBrowser.app/Contents/MacOS/FetchJetBrowser path. The Mac sources and commands remain unverified. The local package script does not produce a signed distribution.

## Required before acceptance on each OS

Use an isolated OS test profile with approved signed artifacts and metadata. Exercise the real (+) control with the helper absent. Confirm no transfer before consent. Cancel mid-transfer, retry, reject incorrect signer, size, digest, platform, host and ABI, and verify failed or cancelled work cannot be launched. Verify protected directories, ACLs, symlink and reparse rejection, no writable adjacent executable dependencies, upgrade while closed and uninstall in a disposable installation. Do not use production data.

Launch from (+), test back, forward, reload, switch and close tabs, runtime failure and parent shutdown. On a controlled HTTPS origin select an attachment, verify helper cancellation, confirm or cancel the one-shot review and compare the completed FetchJet download byte for byte. Verify off-origin and stale offers fail. Record actual installed hashes and screenshots without user data. No public release is approved.
