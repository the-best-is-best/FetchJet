# BR-3 · Windows browser tool acceptance remains open

The native desktop is a C++20 Slint host with a Kotlin/Native core. There is no Rust tool ABI in this checkout. Add → Open browser is the sole direct entry; the browser is not a Media tool. OnDemandLibrary accepts environment overrides, checks the compressed asset at install, and can rely on a marker or adjacent file for readiness. That model does not establish safe execution of a browser. The new integration never uses it. Existing media tools, pinned submodule, updater keys and Setup stay unchanged.

See [desktop 2.5 acceptance and Mac handoff](desktop-2.5-handoff.md) for the latest checks, private package scripts and outstanding signed-install gates. The offline provisioning steps below describe the earlier Windows plan.

## What can run now

The approved Windows package record is null. The direct Add action shows the localized verified-package-unavailable notice immediately, without a Settings detour. Add link and file import remain unchanged. There is no new runtime probe, executable search, installation, startup download or browser launch. The host CMake target includes the WebView2 integration on modern MSVC x64 and separate POSIX integration on Linux and macOS. No browser SDK, loader, helper target, tool binary or Chromium assets enter FetchJet. The native UI and integration code have a nonzero size cost.

## Future private activation

1. Build the separate tools project per browser/windows/README.md. Review the SDK, notices, imports, publisher and distribution terms. Produce both signatures on the final EXE through approved processes. Compare the two contract.h files. Verify the exact release inventory against trusted source. Never use dummy keys, environment overrides, unsigned test URLs or an enable flag that skips verification.
2. Only after separate approval, review the candidate literal BrowserRelease in BrowserPackage.kt for the exact compatible host version, ABI 1, tag, final bytes, SHA-256 and detached signature. Do not change existing update keys. The present source retains APP_VERSION and has no assigned pin. Use an isolated acceptance build. No action here publishes a tool, updates a gitlink or changes the released app.
3. The proposed first distribution is offline. The user explicitly chooses a separate approved package. Its installer or administrator must provision only the verified EXE under the Windows Program Files x64 known folder at FetchJetTools\Browser-v1\FetchJetBrowser.exe with administrator-only writes and no reparse points or adjacent files. No installer/download button is provided until a verified release and protected installer contract exist. A future release must ask Download Browser? before downloading and use the same signature/hash gates. Verify ACLs and the final file independently. Do not run FetchJet elevated. Missing files, bad size, digest or signature, a stale app/ABI, link, noncanonical path or unavailable offline chain validation must prevent launch. Updates require a fresh tag, reviewed pin, user opt-in and a protected replacement while closed.
4. In a compatible build, use Add → Open browser. The host verifies the installed package before opening the browser panel and re-verifies before process launch. Enter a public HTTPS address and choose Open. Only then may the host reverify and create the process. Close ends browsing. Exit closes and releases the browser session. Removal belongs to the separate tool distribution. Absence or incompatibility of [Evergreen](https://learn.microsoft.com/en-us/microsoft-edge/webview2/concepts/distribution) must never install anything or start a different browser.

## Boundary and remaining risk

The host locks both install directories and the EXE against deletion and replacement, checks the canonical path, size, SHA-256, current update-key signature and offline [Windows trust](https://learn.microsoft.com/en-us/windows/win32/api/wintrust/nf-wintrust-winverifytrust). Explicit application path, system working directory, restricted environment, [handle allow-list](https://learn.microsoft.com/en-us/windows/win32/api/processthreadsapi/nf-processthreadsapi-updateprocthreadattribute), suspended creation and a kill-on-close job precede execution. The command line carries only the protocol switch and mapping handle number. One unnamed 4,136-byte page-file-backed mapping carries the host HWND/PID, two bounded 2,048-byte ASCII URL slots, version, stop, ready and heartbeat. No socket, browser bridge, credentials, cookie store, headers or task API. Treat the trusted helper as user-level native code. There is no sandbox guarantee against a compromised same-user process.

The child creates a real WS_CHILD surface under the owning Slint HWND below a 104 logical pixel toolbar. Cross-process HWND parenting can couple input queues. Verify focus, rendering, scaling, deadlock recovery and teardown on Windows before approval. Startup is limited to 20 seconds, host heartbeat loss to 5 seconds and each foreground visit to 10 minutes. Host shutdown allows 250 ms before job close. Measure profile cleanup and child process termination on forced shutdown. The exclusive InPrivate profile uses LocalAppData\FetchJet\BrowserTool-v1. Files may remain. Cookie isolation, OS authentication, file pickers, proxy credentials, browser-managed traffic and effects of machine policy require Windows review. No private browsing assurance is made.

One lowercase ASCII DNS origin per launch. HTTPS GET only for filtered resources. No explicit ports, IP literals, credentials, redirects, scripts, host objects, web messaging, frames, popup, TLS exceptions, credential prompts, external drops, DevTools, autofill or camera/microphone grants. URL validation does not constrain DNS resolution. Use only controlled public fixtures. All native downloads are cancelled. Only an exact typed or user-initiated direct navigation with no query or fragment can yield one read-only URL after process exit. Ambiguous callback order can reject a legitimate attachment. Confirm Add to pass that URL alone to ShowAddDialog and SetUrl. The normal dialog may inspect metadata and use independent site rules and stored settings. Only its ordinary final confirmation may enqueue. Paths can be sensitive. Never log test URLs or use real accounts.

## Reproducible checks

From the app checkout with the independently patched tools checkout alongside it, run these Linux source and policy tests. Repeat both C++ commands with -fsanitize=address,undefined -no-pie instead of -O2. These tests do not load a GUI or exercise the Windows trust APIs.

~~~sh
python3 -B tests/browser/windows_tool.py ../fetchjet-tools
g++ -std=c++20 -Wall -Wextra -Werror -pedantic -O2 tests/browser/windows_tool.cpp -o /tmp/fj-host && /tmp/fj-host
g++ -std=c++20 -Wall -Wextra -Werror -pedantic -O2 ../fetchjet-tools/browser/windows/contract_test.cpp -o /tmp/fj-tool && /tmp/fj-tool
python3 -B ../fetchjet-tools/browser/windows/inventory_test.py .
~~~

Use a clean private Windows x64 tree with matching Slint package, existing cached Gradle/Kotlin dependencies, matching pinned localization source and the repository's regular native prerequisites. Run one command at a time in Git Bash from the app root. First test the unpinned source. The corehost fixture tests that configuration only. The loopback URLs exercise Add actions directly and never pass the browser origin policy.

~~~sh
bash desktopNative/tools/one-build.sh ./gradlew.bat --offline :desktopNativeCore:linkReleaseSharedMingwX64 -Pfetchjet.nativeDesktop=true
bash desktopNative/tools/one-build.sh cmake -S desktopNative -B desktopNative/build-browser-host -G "Visual Studio 18 2026" -A x64 -DFJ_CORE_KIND=releaseShared -DFJ_LEGACY=OFF -DSLINT_DIR="$SLINT_DIR"
bash desktopNative/tools/one-build.sh cmake --build desktopNative/build-browser-host --config Release
FJ_TEST_RELEASE=1 FJ_CORE_WORK="$(mktemp -d)" python desktopNative/tests/corehost/test_add_source.py
~~~

## Windows gates

- Use fresh home and downloads directories, disabled automatic downloads and clipboard monitoring, unused bridge port and synthetic HTTPS fixtures. Verify the unavailable row in all 15 locales, keyboard and RTL, no tool files, task or browser process at idle. Check modern unpinned, legacy and non-Windows builds. Compare host imports and exact staged file inventory against the baseline. Run no Setup.
- On an approved private signed build test missing, altered, truncated, wrong-key, expired/untrusted, redirected path and old-ABI files. Confirm no process creation. Verify signature and file checks on enable and again on launch after replacement. Check switch off, restart, no runtime, old/preview-only runtime, incompatible policies and genuine retry.
- Check child window ownership, UI clipping, focus return, tab order and close at 100%, 150%, 200% and monitor changes. During startup and use, interrupt with minimize, tray, another dialog, host exit, process crash, blocked UI and timeout. Require no stale view, offer, deadlock, hidden navigation or orphan process. Test immediate reopen and a fresh profile cookie marker.
- Verify controlled HTML and two distinct direct GET attachments, same-site and cross-site redirects, credentials, invalid TLS, frames, scripts, non-GET, file picker, integrated auth, denied permissions, private DNS resolution and custom schemes. Inspect fixture counts without secret logging. Block release on unexpected requests, exceptions or credential leakage. Validate DownloadStarting versus NavigationCompleted order. Check cancelled, stale, query-bearing, rapid repeat and changed URLs. Require no native save or enqueue, exact review, normal cancel, retry and exactly one final confirmed transfer. Verify file contents.
- Record signed tool bytes, host EXE/core and staged byte deltas, cold-start and first-page timing, verification latency, CPU, working set per process and residual profile growth at idle, while browsing and 30 seconds after each of ten closes. Keep the milestone open pending evidence. This scope excludes tab restoration, sign-in, media and cross-platform parity.
