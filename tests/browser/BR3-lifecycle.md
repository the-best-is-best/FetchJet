# BR-3 · Mobile browser lifecycle

## Portable checks

Run the JVM tests in an isolated workspace with the pinned localization submodule.

```sh
bash gradlew :sharedLogic:jvmTest -Pfetchjet.nativeDesktop=true --no-configuration-cache --tests '*BrowserTabsTest' --tests '*BrowserSiteAccessTest' --tests '*BrowserSettingsTest'
```

The ten-tab regression enters via BrowserRequests and exercises the real BrowserTabs store. It detects file replacement by resetting the session modification time before each identical checkpoint, including detach. The failure test blocks the temporary path, removes the obstacle and retries without scrolling again. These tests cannot measure native memory or prove renderer disposal.

## Pending on the same Galaxy A56

Compare the prior site-permissions build with the candidate and retain a separate 2.4.0 baseline. Use matched ARM64 Release builds with a disposable profile. Record hashes, OS and system WebView versions, thermal state, brightness, power mode and network. Use identical durations and three runs per build. Report median and range. Keep debugger and inspection overhead out of timing runs.

1. Serve a trusted local HTTPS fixture with fixed long pages at safe paths, two linked pages per tab, a user-started video, a timer heartbeat, a test cookie and a throttled file of known hash. Use synthetic data only. Count requests per page ID without logging URLs, cookies or media. Use the same fixture and actions for all runs.
2. Start cold outside Browser. Record launch to first usable frame and 30 seconds idle. Check for unexpected WebViews or renderer starts. Measure tap to usable page from More and Add Download separately. Repeat ten open and close cycles, sampling immediately and 30 seconds after each close. Check for accumulating Activities, Views, WebViews, timer traffic and capture indicators.
3. Measure one, five and ten tabs at rest and while switching. Visit both pages and scroll each tab to a distinct marker. Check back, forward, selected tab, scroll, cookie and history. Count unexpected requests from inactive tabs and automatic reloads. Close the browser, reopen with restoration on and off, and repeat after process loss. Sensitive pages and file actions must never replay.
4. Background for 60 seconds, lock and resume. Include a pending scan, fullscreen video, a popup and a granted synthetic stream in separate runs. Record CPU, heartbeat and media indicators during idle. Check for stale reviews, automatic sending and lost scroll. Exercise renderer loss and explicit Retry. After granting access, verify revocation and repeat [page permissions](BR5-permissions.md) and [private checks](BR6.md).
5. Confirm one throttled transfer, close Browser and verify uninterrupted progress, one task, correct final hash and no duplicate handoff. Record capture success, tap-to-task latency, failures and crashes. Keep transfer CPU separate from idle browser CPU.

Use [Android WebView memory guidance](https://developer.android.com/develop/ui/views/layout/webapps/manage-webview-memory). Sample host and identified renderer processes separately with Perfetto and `adb shell dumpsys meminfo -a PACKAGE_OR_PID`. Record PSS, anonymous RSS, swap, native heap, live object counts and CPU time per interval. Track process turnover. Investigate persistent growth across cycles even when the Java heap is stable. Resident libraries may outlive a destroyed view.

## Pending on iPhone

Repeat independently on the same physical iPhone with matched builds, iOS version and fixture. Use Instruments for allocations, retained WKWebViews, footprint and CPU, including WebContent processes where observable. Count renderer constructions on a normal switch, after using page permissions, at dismissal and on explicit retry. Confirm no capture survives dismissal and the normal session stays isolated from the private data store. Record unavailable metrics separately.
