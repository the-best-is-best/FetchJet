# FetchJet agent instructions

For feature, verification, or roadmap work, see [HANDOFF.md](HANDOFF.md) for the current state and a short prompt for new chats.

## Scope for local models

For a named-file request, read only the file the user requested. For implementation that needs another file, ask for its exact path before reading it. Never scan the whole repository, recursively list files, or fetch external URLs. Use local fixtures and cached dependencies for verification. Report any check that needs network access, an unavailable file, or another platform.

For roadmap work, request or use [ROADMAP-2.4.0.md](ROADMAP-2.4.0.md) and work on one numbered step per task. The links here are a reference index. Open additional documents, including the [archive](docs/ARCHIVE.md), only when explicitly requested.

## Owner and coding rules

- Reply briefly in Egyptian Arabic. Address Michelle in masculine forms.
- Stay within the requested change. If the owner says not to edit, do not edit. Do not add code comments unless asked.
- Verify assumptions against the code or a local test. Report the checks run and the checks still pending. Show the changed files for owner testing.
- Never commit, push, reset, or switch branches on your own. Commit only after the owner approves. The owner runs GitHub Actions releases and authorizes extension-store uploads.
- Update affected iOS code even from Windows. List the Kotlin/Swift changes that need Mac verification and identify checks that need a real iPhone.
- Reuse existing logic and translations. Preserve compatibility with existing tasks, settings, and partial downloads. Test the normal entry point and the affected retry or recovery path.

## Architecture

| Path | Responsibility |
| --- | --- |
| sharedLogic/ | KMP download engines, task persistence, media extraction, queue, and updates. Keep platform APIs in their target source sets. |
| desktopNativeCore/ · desktopNative/ | Kotlin/Native core and the production desktop C++ host, Slint UI, installers, and corehost tests. |
| androidApp/ · androidUi/ | Android app and local bridge, with Compose UI. |
| iosApp/ | SwiftUI with SharedLogic, Swift/Python media bridges, and FJTorrent. Follow iosApp/SWIFTUI.md for UI work. Keep each NS_SWIFT_NAME declaration on one line. |
| extension/ | Shared browser scripts with Chromium, Firefox, and Safari manifests. |

- Keep HTTP range checks and retry logic in the shared engine. Reuse saved bytes only when identity and validator checks establish that the bytes still belong to the resource. Keep legacy task caches and manifests readable.
- Desktop and Android use a paired loopback bridge on port 28450. Keep retries idempotent and credentials scoped to the proper origin. Never log tokens or cookies. Safari on iOS opens the app through its URL scheme.
- Keep platform media runtimes in their platform layers. Android updates yt-dlp as data and bundles native executables. iOS uses embedded Python and WebKit.
- For extension strings, update every language in extension/i18n/ and preserve placeholders and RTL. Keep the extension versions in AppVersion.kt and all three manifests aligned. For an iOS release, change MARKETING_VERSION and keep CURRENT_PROJECT_VERSION at 1.

## Build and verify

Windows commands from the repository root. Use Gradle --offline for local-only sessions.

~~~powershell
.\gradlew.bat :desktopNativeCore:linkReleaseSharedMingwX64 -Pfetchjet.nativeDesktop=true
.\desktopNative\packaging\build-release.cmd
.\gradlew.bat :androidApp:assembleDebug
.\gradlew.bat :sharedLogic:jvmTest
.\extension\build.ps1
python scripts/extension-i18n/check.py
~~~

- Windows desktop requires Visual Studio and CMake. Use matching core and host builds. See desktopNative/README.md for Linux/macOS and corehost commands.
- On Mac, run scripts/ios-dev-build.command all, or open iosApp/iosApp.xcodeproj in Xcode. Build :sharedLogic:compileKotlinIosSimulatorArm64 for the shared simulator target.
- Gradle requires the packages/kmp-localization submodule. If missing in a local-only session, report it as a setup blocker.
- Not supported on the Xcode 27 iOS simulator: pasting into the app a link copied outside it (the paste permission prompt does not appear and the read is refused), typing into the simulator from the Mac keyboard, and background-engine (background NSURLSession) download checks. Do not attempt these checks, change code for them, or list them as open.
- Manual validation is in TESTING.md. For temporary diagnostics use FETCHJET_VERBOSE_LOGS=true. Desktop logs are at ~/.fetch_jet/logs/app.log.
