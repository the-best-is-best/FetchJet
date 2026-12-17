# [AUDIT-2.4] FetchJet 2.4.0 — Calibrated Architecture, Concurrency & Security Audit

Audit date: 2026-12-16 (calibrated post-independent-review against current working tree on `release-2.4.0`, `HEAD` `d154ac5`).
[Execution decisions](#execution-decisions) · [Current numbered plan](../../ROADMAP-2.4.0.md#implementation-order) · [Independent response](codex-reply-2.4.0.md)

## Execution decisions

Updated 2026-12-17. Sections 1–4 retain the original evidence and competing recommendations. IDs identify findings, not current severity. Sections 5–8 supply acceptance scenarios for the numbered roadmap. Older line references describe the reviewed revision.

| Question | Decision for 2.4.0 |
| --- | --- |
| WT-1 to WT-3 | Verify local edits in phase 0. Keep strict HLS identity. Pending work outside the host queue can affect collapse detection. Require a measurement before tuning. Keep wall time for HTTP dates. These are checks, not three proven release blockers. |
| P0-1, P0-4 and C-1 | Establish writer ownership before recovery changes. Require exclusive cleanup, validated manifests and a complete final copy. Local HTTP writes use atomic replacement in HttpChunkWorkers.kt:113-115 and coverage checks in HttpChunkLayout.kt:249-272. Verify ChunkLayoutManifestTest and legacy recovery. PieceDownloader.kt:146,169,492-501 still writes directly and skips malformed rows. Do not infer safe byte placement from an invalid map. |
| P0-8 and P0-11 | Require synchronized iOS access and protected writes before release. Verify actual device behavior. Preserve readable tasks and ciphertext without a cache-wide exception. Include Referer and P1-17a with the backup tests. |
| P0-12a | The original broad gate and the narrower split/password ZIP proposal differ. Keep the conservative gate in step 3.8 until format-specific review justifies relaxing it. Live extraction limits remain independent. |
| P0-10b and P0-4b | Required subchecks for credentials and final file integrity. Preserve the original 39-row matrix. Do not add a second independent issue count. |
| C-2, C-3 and P1-14 | Defer scratch relocation. Use effort to order comparable risks only. Widen the mask before adding channel 33, otherwise guard the existing limit. |
| P1-8, P2-4 and P2-6 | Retain HLS cleanup in B1. Re-test capped responses against local range changes. Separate payload status and port checks from listener unification. |

### Historical sequence

The 2.3 handoff work targeted the reproduced double-start race in `extension/background.js`, `BridgeServer.kt`, `ExtensionBridgeServer.kt` and `ExternalDownloadBridge.kt`. Resume tests covered `HttpChunkDownloader.kt`, `HttpChunkLayout.kt` and `HttpChunkWorkers.kt`. Link recovery depended on verified byte identity and the paired decision contract.

The December 3 plan started with the automatic handoff contract (1A–1C), resume fixtures (2), pasted replacement (3A), recapture (3B) and tuning (4). It deferred Firefox to an extension release. Those decisions are background for regression tests. The active plan requires store verification in 8.5. The old source documents remain available as Git objects `d154ac5:ROADMAP-2.3.0.md` and `d154ac5:PLAN.md`. See [the earlier audit proposal](codex-reply-2.4.0.md#4-proposed-execution-order-for-240) for the previous six-phase sequence.

---

## 1. Severity Criteria & Scope Policy

- **P0 (Release Blocker):** Confirmed defect in a normal production path causing silent data corruption, permanent loss of downloaded bytes, deterministic infinite retry loops, memory-unsafety crashes (Kotlin/Native), or exploitable security/encryption contract failure.
- **P1 (Important):** Concurrency race requiring specific timing, measurable performance/tuning degradation, platform parity/lifecycle gap, or defense-in-depth security fix.
- **P2 (Improvement / Deferred):** Code deduplication, dead-target cleanup, unmeasured resource/polling tweaks, or architectural unification.

**Historical release policy (superseded by the numbered roadmap).** 2.4.0 includes **named queues, per-queue schedules and image capture**. Audit gates remain the **3 working-tree regressions (`WT-1..3`) + 7 calibrated P0 blockers** and targeted queue, platform and browser-extension P1 items.

---

## 2. Working-Tree Regressions Found in Uncommitted Local Changes (`WT-1..WT-3`)

> Historical proposals only. Apply [phase 0](../../ROADMAP-2.4.0.md#implementation-order) before changing HLS identity or timing.

1. **WT-1 (P0) · `HlsDownloader` signed-URL resume wipe (`HlsDownloader.kt:535-553`):** `hls.sha256.part` hashes verbatim `seg.url` (including query string). On signed CDNs (CloudFront/Cloudflare/Akamai), resuming or refreshing a link changes query signatures, triggering `previous != identity` (line 547) and deleting all downloaded `seg*.ts` files. *Fix:* Hash segment count + normalized path/range/init keys without volatile query tokens.
2. **WT-2 (P1) · `HostTransfers` freezes `ConnectionTuner` at HLS worker limit (`HostTransfers.kt:81`, `HlsDownloader.kt:668`):** `HlsDownloader` spawns at most `limit` (16) workers pulling from `pending`. Once `tuner.cap` reaches 16, `waiting` is empty even when hundreds of segments remain in `pending`, passing `remainingBytes = 0L` (< `FREEZE_BYTES`) and disabling collapse/probe-down detection. *Fix:* Pass remaining work hint from caller instead of `waiting.isEmpty()`.
3. **WT-3 (P2) · `HlsDownloader.nowMs()` uses wall-clock `nowEpochMs()` (`HlsDownloader.kt:592, 611, 762, 770`):** Backward NTP adjustments stall UI piece throttling (`now - lastPiecesMs < 250`) and skew `Speedometer`. *Fix:* Use `TimeSource.Monotonic`.

---

## 3. Calibrated Matrix of All 39 Audit Findings

| ID | Orig | Rev | Category | Current Location | Existing Coverage | Calibrated Action |
| --- | --- | --- | --- | --- | --- | --- |
| **P0-1** | P0 | **P0** | Confirmed Race | `HttpChunkDownloader.kt:75-108` | Untested | Hold per-`taskId` `Mutex` inside `executeDownload` (`try/finally`); **do not** use a 5 s join timeout that allows a second writer. Depends on `P0-4`. |
| **P0-2** | P0 | **P0** | Confirmed Defect | `PieceDownloader.kt:153-212` | Zero `PieceDownloader` tests | URL refresh is 1/60s, but workers retry failed pieces every ~500 ms with no backoff and no `STALL_FAIL_MS` (~16 req/s forever). Add stall cutoff, refresh cap, exponential backoff, and same-URL abort. |
| **P0-3** | P0 | **P1** | Potential Leak | `NetworkSettings.kt:327-337` | Untested | Downgraded: lock `HttpClient` creation per `revision` and close superseded clients. |
| **P0-4** | P0 | **P0** | Confirmed Data Loss | `HttpChunkWorkers.kt:259-263`, `HttpChunkFiles.kt:52-96`, `HttpChunkDownloader.kt:229-235` | Untested for cross-drive failure | Premature `deleteParts()` causes Resume to wipe `scratchDir` (no strong ETag) or re-download 100%. Add `ensureActive()` to `copyFileInBlocks`, write `.assembled` marker, and delete parts after `copyIntoPlace()`. |
| **P0-5** | P0 | **P1** | Potential Race | `HttpChunkWorkers.kt:111-136, 222-227` | Untested | **Merge with `P1-2`:** launch `tickerJob` inside scope, `cancelAndJoin()`, and flush `.chunks` once under `NonCancellable`. |
| **P0-6** | P0 | **P0** | Confirmed Corruption | `PieceDownloader.kt:324-336, 377-394` | `PieceContentRangeTest.kt` covers HTTP only | Rethrow `trim()` failures, use `FileHandle.resize(keep)`, and reuse `matchesPieceRange()` (which already accepts valid shorter 206 responses). |
| **P0-7** | P0 | **P1/P2** | Potential / Imp. | `TorrentDownloader.kt:75-160`, `TaskCache.kt:239-258`, `ExternalDownloadBridge.kt:49-100` | `TaskCacheTest.kt` (single-thread) | **Split:** lock + LRU `metadataCache` (`P1`); lock `sealedValues` against `AppBackup` (`P1`); buffer early `pendingBatches` (`P2`). |
| **P0-8** | P0 | **P0** | Confirmed K/N Race | `IosBackgroundHttpEngine.kt:77-225, 380`, `IosHybridHttpEngine.kt:52` | Untested (needs Mac/iOS) | Serial `delegateQueue` does not serialize against Kotlin `Dispatchers.IO` (`start`/`pause`/`cancel`/`enqueueTask`). Guard maps with `NSLock`. |
| **P0-9** | P0 | **P1** | Confirmed Lifecycle | `NativeApp.kt:283-297`, `Presenter.kt:78, 233` | `corehost.py` shuts down idle tasks only | Downgraded: stop active HTTP/Media jobs (bounded wait) and clear `DashboardViewModel` via `ViewModelStore.clear()` (`onCleared()` is `protected`). |
| **P0-10** | P0 | **P0** | Confirmed Security | `IosFetchJetLinks.kt:36-68`, `DashboardViewModel.kt:367-369` | `SiteCookieJarTest.kt` (unit only) | CRLF is mitigated downstream (`HttpChunkHeaders.kt:39`), but `SiteCookieJar` poisoning before confirmation is confirmed. Drop `cookie` on `fetchjet://download`; scope `fetchjet://add` cookies to the pending dialog task until user confirms (preserves Safari extension). |
| **P0-11** | P0 | **P0** | Confirmed Security | `Secrets.kt:24-32` | Happy-path only | Fail closed in `Secrets.protect()`; keep legacy plaintext reads in `reveal()` and preserve prior ciphertext on transient keystore failure. |
| **P0-12** | P0 | **P0/P1/P2** | Confirmed / Imp. | `ExternalArchiver.nativeDesktop.kt:13-26, 80-95`, `ArchiveExtractor.kt:260-280` | `ExternalListingCheckTest.kt`, `test_archives7z.py` | **Split:** refuse 7-Zip `< 25.00` (`P0`, CVE-2025-11001/11002); reject mid-path `:` (ADS) & reserved names in `isSafeEntryPath` (`P1`); `--` & `maxRatio` (`P2`). |
| **P0-13** | P0 | **P1/P2** | Confirmed / Imp. | `PathResolver.{android,ios,nativeDesktop}.kt` | `test_unsafe_names.py` (Desktop only) | **Split:** Android/iOS `"download_file"` fallback on `".."` -> `""` (`P1`); extension length cap & trailing dot trim (`P2`). |
| **P1-1** | P1 | **P1** | Confirmed Perf | `HttpChunkLayout.kt:159-172`, `HttpChunkWorkers.kt:149-155` | `ConnectionTunerTest.kt` (isolated) | On 4-piece resume (`tuner.cap = 4`, `connectionCap = MAX_VALUE`), workers 4..31 exit at `t = 0 ms`. Keep alive while splittable pieces exist. |
| **P1-2** | P1 | **P1** | Confirmed Race | `HttpChunkWorkers.kt:129-134`, `HttpChunkLayout.kt:202-212` | Untested | Merged with `P0-5`; clear `manifestDirty` only after disk write succeeds. |
| **P1-3** | P1 | **P1** | Confirmed Defect | `HttpChunkNameClaims.kt:17-38`, `HttpChunkDownloader.kt:222-235` | `test_samename.py` tests active tasks only | Include restored unfinished tasks in `heldByOther()`; preserve legacy scratch readability. |
| **P1-4** | P1 | **P1** | Confirmed Defect | `HttpIntegrity.kt:174-204` | `ArchiveCheckTest.kt` tests non-cancel errors | `.bak` remains unrestored on `CancellationException` while `.partN` is truncated. Restore under `NonCancellable`. |
| **P1-5** | P1 | **P1** | Potential Race | `QueueManagerRepository.kt:59-64, 257-263, 1228-1275` | `test_slots.py` (add-only) | Synchronize `getInstance()`, flush cache after `removeTask()`, and hold `pumpLock` for `pendingTasks` state transitions only (no engine `pause`/`cancel` inside lock). |
| **P1-6** | P1 | **P1** | Confirmed Defect | `PieceDownloader.kt:92, 188-206, 244-258` | Untested | Pass cleaned `hdrs`, make `url` volatile/atomic, add `ensureActive()` in assembly. |
| **P1-7** | P1 | **P1** | Confirmed Perf | `HlsDownloader.kt:424, 572, 683, 732` | `test_hls_pick.py` | Unchanged by local diff: use `Dispatchers.IO`, retry AES key fetch, inspect header bytes first in `removeDisguise()`. |
| **P1-8** | P1 | **P2** | Partially Addressed | `MediaStreamDownloader.kt:54-65, 332` | `HlsFallbackTest.kt` | Local diff throws HLS error directly; clean dead `lastHlsError` and return structured inspection state as `P2`. |
| **P1-9** | P1 | **P1** | Confirmed Defect | `TorrentDownloader.kt:220-231, 288-298, 584-593`, `TorrentStreamer.kt:63-68` | Untested for WebSeeds | Bounded join on `pause`/`cancel`; check `Content-Range` and pass actual written offset on HTTP 200 fallback. |
| **P1-10** | P1 | **P1** | Confirmed Race | `BridgeServer.kt:197, 331-424`, `ExtensionBridgeServer.kt:640` | `test_bridge.py` (no concurrent UI) | `DashboardViewModel` fields (`pendingExternal*`, `*Job`) are mutated on `HostMainDispatcher` by UI actions; Desktop bridge must dispatch via `Dispatchers.Main` + validate `audioUrl`. |
| **P1-11** | P1 | **P2** | Partially Addressed | `BridgePairing.kt:367-389`, `PairedDeviceStore.kt:52-66, 142-171` | `test_devices.py` | `SharedPairedDeviceStore` already locks `PairedDeviceStore`; add lock to `BridgePairing` and `.tmp` + `atomicMove` to both (`P2`). |
| **P1-12** | P1 | **P1** | Confirmed Android | `BrowserReadyService.kt:28-64`, `DownloadForegroundService.kt:81-94, 128-130` | Untested | Start bridge on independent service restart; pause & flush on FGS `onTimeout()`; set `isRunning` post-`startForeground()`. |
| **P1-13** | P1 | **P1** | Confirmed iOS | `IosBackgroundHttpEngine.kt:184-190, 305-371, 396-401`, `IosHybridHttpEngine.kt:126` | Untested (needs Mac/iPhone) | Source-confirmed: missing `flushTaskCache` before `completionHandler`, unbounded `pause`, missing `text/html`, `retargetFinal`, and `activeProxy().isOn`. |
| **P1-14** | P1 | **P2** | Preventive | `Presenter.kt:151-155`, `ChangeNotifier.kt:28`, `app.cpp:173-179` | Covered at 32 channels | Upgrade to 64-bit only if Named Queues adds channel #33; add startup `check(channels.size <= 32)` now. |
| **P1-15** | P1 | **P1** | Confirmed Security | `backup_rules.xml`, `data_extraction_rules.xml` | Untested | Exclude `settings/bridge.json`, `settings/devices.json`, and `settings/torrents/`. |
| **P1-16** | P1 | **P2** | Hardening | `InAppBrowser.android.kt:192-199, 310-317` | Untested | `FJLogin.typed()` only flips a boolean flag; downgrade defensive flags/token to `P2`. |
| **P1-17** | P1 | **P1/P2** | Confirmed / Imp. | `AppBackup.kt:83-97, 178`, `IosAutomationServer.kt`, `AutomationApi.kt` | `DashboardRecoveryBackupTest.kt` (no `hdrExtra`) | **Split:** clear `hdrExtra = ""` in `AppBackup` (`P1` — same-device restore otherwise unseals captured `Authorization` headers); token/POST hardening (`P2`). |
| **P1-18** | P1 | **P2** | Product UX | `app.cpp:464-473` | Untested | Product choice whether tray-hide pauses/closes `player` & `pdf`. |
| **P1-19** | P1 | **Deferred** | Improvement | `PathResolver.android.kt:22-30`, `build.yml:241-244` | Untested | Deferred post-2.4.0: FetchJet distributes direct APKs outside Google Play. |
| **P2-1** | P2 | **P2** | Confirmed | `HttpChunkDownloader.kt:62-64`, `MediaStreamDownloader.kt:101-105` | Unused in prod | Return reactive `Flow<DownloadTask?>` (`tasksState.map { it[taskId] }`) emitting `null` on removal. |
| **P2-2** | P2 | **P2** | Improvement | `HostLimits.kt`, `ConnectionTuner.kt`, `SiteCookieJar.kt`, `QueueManagerRepository.kt:346, 466, 627` | `HostLimitsTest.kt` | `unfinishedSeen` clears on completion (line 630) but leaks on `removeTask` (as does `checksumVerifyingIds`); switch volatile maps to `MutableStateFlow.update`. |
| **P2-3** | P2 | **P2** | Improvement | `HttpChunkDownloader.kt:366-370`, `PieceDownloader.kt:401-503` | Untested | `PartWriter` is not duplicated (`Layout` is); split atomic `fileCounter` (`P2`) from deferred layout consolidation. |
| **P2-4** | P2 | **P2** | Improvement | `HttpChunkWorkers.kt:170-182, 525-586` | `test_robust.py` | `downloadSingleStream` accepts shorter 206 at line 525 then fails length check at line 581; loop remaining ranges when capped. |
| **P2-5** | P2 | **P2** | Dead Target | `androidUi/build.gradle.kts:13-23`, `androidUi/src/iosMain/*` (11 files) | Verified against `build.yml`, `project.pbxproj`, `scripts/*` | Neither Xcode nor CI references `SharedUI`/`:androidUi`; remove target + 11 `iosMain` files together in an isolated cleanup PR. |
| **P2-6** | P2 | **P2** | Improvement | `ExtensionBridgeServer.kt:46, 147-155`, `HttpListener.kt:225-236` | `test_bridge.py` (Desktop) | Split explicit `413` reply + port alignment (`P2`) from deferred listener unification. |
| **P2-7** | P2 | **P2** | Improvement | `app.cpp:461`, `FJStore.swift`, `IosAppHost.kt:203-227` | Unmeasured | Use cheap `UIPasteboard.general.changeCount` in polling instead of foreground-only check so iPad Split View keeps working. |

---

## 4. 🟣 [CLAUDE] Third review (2026-12-16)

This review recorded differences from section 3 at the time. See [execution decisions](#execution-decisions) for the disposition.

### 🟣 Disagreements

| ID | Section 3 | 🟣 Claude | Why |
| --- | --- | --- | --- |
| **WT-1** | P0 | **P2** | Not a regression: before the local diff, HLS had no segment resume at all, so a changed URL falling back to a full restart equals old behavior. The proposed fix (strip query) is **unsafe**: some CDNs select rendition/quality through the query, so reused segments could mix renditions. Keep the strict identity; later add a guarded fallback (same count, durations, byte ranges, path without known signature params like `Signature`, `Policy`, `Key-Pair-Id`, `token`, `Expires`) plus a per-segment check (size > 0, TS sync byte `0x47` or fMP4 box). |
| **WT-2** | P1 | **P2** | `HostTransfers.kt:79` only feeds the tuner when every running transfer is HLS, and HLS never runs more workers than `limit`, so the tuner cannot raise anything past that point anyway. Only collapse/probe-down is lost. Cheap fix: let `HlsDownloader` pass its pending-byte estimate instead of `waiting.isEmpty()`. |
| **WT-3** | P2 | **P2, partial fix** | Use `TimeSource.Monotonic` for the speedometer and the 250 ms throttle, but **keep wall-clock** for `parseRetryAfterMs(..., nowMs())` (`HlsDownloader.kt:762`): an HTTP-date `Retry-After` needs the real date. |
| **P0-8** | P0 (heap corruption) | **P1-high, cheap fix** | Kotlin/Native's current memory model does not corrupt the GC heap on a data race. The real risk is an inconsistent `LinkedHashMap` that throws inside a delegate callback; an uncaught Kotlin exception there ends the app. Same `NSLock` fix, needs a Mac stress test to prove it. |
| **P0-11** | P0, throw on failure | **P1, do not throw** | Throwing from `Secrets.protect()` inside `TaskCache.encode` (written every second) can stop saving the whole task list, which is a worse data loss. Fail closed per field instead: keep the last ciphertext for an unchanged value (`sealedValues`), otherwise write `""` for that field, keep the value in memory, log once, and show one notice. Never throw from the persistence path. |
| **P0-12a** | P0, refuse 7-Zip < 25 for all | **P1, scoped** | CVE-2025-11001/11002 are in 7-Zip's **ZIP** handling. Internal code extracts normal ZIPs; 7-Zip only gets ZIP when it is split or has a password (`ArchiveExtractor.kt:212-220`). Block 7-Zip < 25 **only for ZIP-family archives**, and keep `.7z`/`.rar` working with a warning. Refusing all formats breaks many users with older 7-Zip installs for no proven gain. |
| **P1-17a** | P1 | **P2** | `hdrExtra` stays sealed in the backup and only opens on the same device and the same user. That is a policy mismatch with the test name, not a leak. Clear it for consistency. |
| **P0-1** | P0 | **P0 (cheap)** | Agree, but the simplest fix is enough: a `Mutex` around `start/pause/cancel` and `cancelAndJoin()` in `start()`, like `pause()` already does (`HttpChunkDownloader.kt:79` vs `91`). No per-task lock inside `executeDownload` needed. |
| **P0-4** | P0 (physical wipe) | **P0, corrected reason** | The no-strong-ETag wipe at `HttpChunkDownloader.kt:229-230` happens on **every** resume of such servers, not only after a failed copy, so it is not this bug. The real loss is the strong-ETag case: `.chunks` is gone, so a fully downloaded file is fetched again. Fix order still holds: copy first, then `deleteParts()`. |

### 🟣 Agreements

P0-2 (verified: `PieceDownloader.kt:200-212` has no backoff and no stall check on `ExpiredLinkException`), P0-6, P0-10, P1-1 (needs a regression test), and the queue-focused 2.4.0 scope.

### 🟣 Overlooked by all reviews

1. **C-1 (P1) · `.chunks` written non-atomically every 200 ms** (`HttpChunkWorkers.kt:91, 131`, also `PieceDownloader.kt:146, 169`), and `ChunkLayout.fromManifest` never checks that pieces cover `0..total-1` without gaps or overlap. A crash during the write leaves a truncated map. The final size check probably turns this into a failed task rather than a corrupt file, but that needs a test. Fix: `.tmp` + `atomicMove`, plus a coverage check that falls back to the legacy equal split.
2. **C-2 (improvement) · Avoid the cross-drive copy entirely.** Keep scratch parts on the destination volume (for example a hidden `.fetchjet` folder next to the target) so the final step is an atomic rename. This removes most of P0-4 and P0-9's copy window. It changes the scratch location, so keep legacy `task_<id>` folders readable.
3. **C-3 (process) · Classify by cost too.** A fix of fewer than 10 lines for a plausible corruption path (P0-1, P0-2, P1-15, C-1) goes in 2.4.0 even when its severity is debatable.

### 🟣 Final blockers proposed by Claude

P0-1, P0-2, P0-4, P0-6, P0-10, and C-1. P0-8, P0-11 and the scoped 7-Zip check (P0-12a) follow as P1-high in the same release.

## 5. Browser extension review

Reviewed 2026-12-17 on `release-2.4.0`, HEAD `d154ac5`.
The extension directory had no local Git changes. All three manifests
reported 3.9.0. These findings supplement the original 39-item matrix.
They do not establish authorship or completion.

Paths below are relative to `extension/` unless stated otherwise.
Chromium includes Chrome and Edge. Shared paths also apply to Firefox
and Safari where the action is available.

| ID | Priority | Current evidence and expected behavior | Regression acceptance |
| --- | --- | --- | --- |
| EXT-1 | P1-high | `content.js:794-815,1031-1034,1089-1092`, `background.js:2652-2659,2761-2772`. Ancestor links, tab URLs or tab-wide streams can replace the clicked video. Resolve only a target associated with that player. | Test adjacent A/B videos in reversed order, frames and an unresolved blob with an unrelated stream. Send B or explain failure with zero sends. Preserve explicit page actions. |
| EXT-2 | P1-high | `content.js:1194-1205`, `background.js:2373-2384`. The captured arrow loses its item and captured delivery forces direct mode. | Select the second captured quality and retain its URL, audio and review intent. Preserve normal direct clicks, HLS review and yt-dlp clip actions. |
| EXT-3 | P1-high | `background.js:2269-2280,2360-2366`, `content.js:1101-1108`. An eight-second pre-delivery key can return success after rejection. Quality retry can lose clip intent. | Reject, repair and retry within eight seconds. Verify a real resend. Check concurrent clicks, acceptance, lost replies and clip/review preservation without duplicate tasks. |
| EXT-4 | P1 | `popup.js:136-138,256-258`, `background.js:1348-1350,1634-1652,2518-2520,2587-2598`. Bulk dispatch rebuilds a broader list than the popup. | Two files plus HLS, DASH and fragments must send exactly two files. Check streams-only, context menu, Canva and separate audio. |
| EXT-5 | P1-high | `background.js:627-635,844-850`, app `BridgeServer.kt:367-385`, `ExtensionBridgeServer.kt:454-549`. Legacy fallback ignores individual results and batch reporting uses requested counts. | Test legacy 404 fallback, mixed acceptance, all rejected, 401, ambiguous timeout and a modern partial acceptance. Report actual outcomes and retry only known failures. |
| EXT-6 | P1 | `popup.js:65-71,89-93,272-289`. Manual input clears before confirmation. Rejected messaging can leave controls busy. A resolved negative reply already restores the item button. | Exercise click and Enter, negative replies and rejected promises. Keep input on failure, restore controls and retry successfully. |
| EXT-7 | P1 | `options.js:71-80`, `popup.js:184-192`, `background.js:76-80,2783-2784,2850`. A resolved error can show Saved and the cache changes before persistence. | Fail storage writes. Verify no false success, consistent previous settings after reopen and successful retry, including site preferences. |

### Platform and verification boundaries

- Chromium and Firefox declare browser download capture, context menus
  and commands. Test page, link, image, media, selection, course,
  playlist, bulk and capture-toggle actions where supported.
- Safari hides unsupported controls (`platform.safari.js:1-10`).
  Test macOS separately. On iOS preserve explicit page opening and
  distinguish URL-scheme launch from confirmed app acceptance.
- Existing automatic capture uses recorded handoff decisions
  (`background.js:575-624,953-994`). Preserve late/lost-response
  protection when repairing manual item retries.
- `arrow.sim.js`, `capture.sim.js` and `direct.sim.js` passed locally.
  `test/arrow.bg.js:55` currently accepts sender-tab fallback. Separate
  explicit page fallback from unresolved video targeting.
- Source review and simulations do not establish live Facebook behavior,
  real browser/app interoperability or store publication. Keep those
  checks open until recorded against the distributed build.

Execution and store acceptance live in
[ROADMAP-2.4.0.md](../../ROADMAP-2.4.0.md#release-verification).

## 6. Image capture acceptance

These are pending feature tests for the [2.4.0 image batches](../../ROADMAP-2.4.0.md#image-capture-in-240). They do not change the 39 findings or the P0 count. Engine support alone is not a verified result.

### IMG-1 · Discovery and resource use

- [ ] Start with defaults. Scroll through lazy-loaded images, repeated thumbnails, originals, icons and small assets. Record filter thresholds and confirm one eligible entry per image. Check that distinct photos remain distinct and no automatic download starts.
- [ ] Record the cache limit and peak memory during sustained scrolling in multiple tabs. Verify eviction, navigation, tab closure and no cross-tab results. Disable image discovery, restart and verify it stays off while video capture still works.

### IMG-2 · Exact selection and recovery

- [ ] Place two photos side by side and reverse their load order. Click the second arrow and verify its source in FetchJet. If the target cannot be identified, explain why and send nothing. Check existing right-click behavior and supported keyboard actions.
- [ ] Preview a mixed page. Test one, several, all and cancelled selections. Verify exact URLs and accepted counts, no video or stream leakage in either direction, and preserved selection after failure. Retry confirmed rejections without duplicating accepted or uncertain requests.

### IMG-3 · Album completeness and engine choice

- [ ] Use a known 20-photo post showing four images beside an unrelated post. Verify all 20 in order, filenames, best available resolution per photo, no duplicates or neighbors, and download only the confirmed subset.
- [ ] Compare engines on identical posts and sign-in conditions. Record site, platform, engine version, expected and returned counts, dimensions, order, filenames, elapsed time and failures. Exclude wrong targets. Prefer completeness and quality, then speed. Verify actual downloads and stability on each affected platform. Record any coverage gaps before retiring a plugin.
- [ ] Verify gallery-dl runs first for supported posts and albums, including sites without benchmarks. Check direct images through FetchJet HTTP and video/audio through yt-dlp. Test unsupported sites, forced extraction failures and incomplete albums with the legacy picture plugin where available. Never claim completeness when unknown. Warn and show only same-post discoveries or a clear empty result if recovery fails.
- [ ] Review X, Pinterest, Instagram and TikTok picture plugins individually. Keep any plugin providing unique coverage. Before removing one, repeat the full album, failure and recovery tests with it disabled on every dependent site and platform. Record parity evidence and a rollback path. Defer removal wherever parity remains unverified.
- [ ] Keep sign-in data scoped to its origin on each platform. Check signed-out and authorized signed-in cases without logging credentials. Document packaging, update ownership and recovery for each engine.

### IMG-4 · Platform and release evidence

- [ ] Prioritize Facebook, Instagram, X, Pinterest, TikTok photos and Reddit without restricting other supported sites. Record verified, partial, blocked or untested outcomes per site and platform. Recheck the historical Reddit block. Repeat the Windows comparison on Galaxy A56 and verify actual downloads on Windows and Android.
- [ ] Check Chrome, Edge, Firefox and Safari where supported, including desktop pairing and Safari URL handoff on a real iPhone. Verify macOS and Linux desktop behavior. Distinguish opening the app from actual acceptance. Record unsupported actions and pending device checks.
- [ ] Follow [EXT-Release](../../ROADMAP-2.4.0.md#release-verification) for Firefox and Edge. On each updated store install, verify discovery settings, arrow targeting, gallery selection, album fallback and retry after restart.

## 7. Android reliability

Pending acceptance checks for [2.4.0](../../ROADMAP-2.4.0.md#release-verification). The Ezoo Android source comparison at `abb1f22` informs these tests. It provides no runtime measurements or new P0 classifications.

- [ ] **Media tool updates.** Exercise the normal yt-dlp and gallery-dl update paths separately from app updates. Verify the expected digest before activation. Reject missing or mismatched verification data, truncated downloads and broken candidates. Interrupt installation, restart offline and confirm the previous working or bundled version still runs. Retry a valid update and verify extraction.
- [ ] **Wi-Fi only.** With the preference off, preserve existing behavior. With it on, start an active task, manually pause another and schedule a third. Switch to mobile data, add a task and restart Android's download service. Verify no payload transfer over mobile data. Return to Wi-Fi and recheck manual pauses, queue capacity and schedule windows before resuming. Repeat after app restart, cancellation and disabling the preference. Never duplicate tasks or restart a manually paused download.
- [ ] **HTTP and HLS.** Interrupt and resume a known file and a segmented stream. Change the ETag, return 200 to a range request, inject 429/503 with Retry-After and change HLS rendition. Check retry limits, retained bytes and final hashes against fixtures. Reject mixed content. Record retries and retransferred bytes.
- [ ] **Performance and size.** Compare matched Release builds on the same ARM64 phone, Android version, network, workload, screen brightness and test duration. Record builds and included ABIs. Separate APK size, installed size and first-run data. Run three times and report median and range for time to first byte, throughput, CPU, PSS and energy. Separate cold, warm and screen-off runs. Record unavailable measurements as pending.
- [ ] **Browser baseline.** Before 2.5.0 changes, record successful captures, click-to-task time, duplicates and memory on identical pages with one and five tabs where supported. Mark unsupported cases explicitly.

## 8. Instinct review

Instinct private report, *What to fix in FetchJet first*, 2026-12-17, release-2.4.0 at `d154ac5`. Source review against the working tree, including local HTTP and HLS edits. No runtime reproduction claimed. This supplement preserves the original 39 findings and the historical seven-row grouping. [Execution order](../../ROADMAP-2.4.0.md#audit-24-code-and-security-audit-backlog-calibrated-2026-12-16).

### Five primary findings

1. **NET-1 · Defaults confirmed.** `FjtEngine.kt:320-327,376-377`, `Libtorrent4jBackend.kt:63-78,156-158` and `iosApp/FJTorrent/FJTorrent.mm:222-229,511-512` configure wildcard listeners, mapping and discovery. A successful router mapping is unverified. Check fresh and upgraded settings, magnet metadata and torrent files on desktop, Android and a real iPhone. Verify no mapping request or local announcement when disabled, removal on switch-off, persistence and HTTP proxy restrictions. Explain that listening, discovery, seeding and router mapping differ.
2. **P0-10b · Scope mismatch confirmed.** `SiteCookieJar.kt:24-57,80-95` groups sibling hosts. `DashboardViewModel.kt:1387-1389` and `HttpPageFetcher.kt:34-53` consume remembered headers. `extension/background.js:430-444` flattens cookies, losing scope metadata. Separate display grouping from credential keys. Never broaden an opaque header. Require trusted Domain, host-only, path, secure and expiry data before any broader reuse. Extend `SiteCookieJarTest.kt:19-33` with sibling tenants, aliases, ports, redirects and HTTPS downgrade. Verify same-origin login, explicit request headers, recapture and Safari confirmation still work.
3. **P0-11 follow-up · Plain Referer confirmed.** `TaskCache.kt:117-120,186-188,252-258` bypasses sealing for Referer and User-Agent. `AppBackup.kt:87-90` already strips Referer on export. Test a synthetic signed Referer through save, restart, legacy migration and export. No plaintext marker may remain after successful migration. Preserve prior protected values on failure and notify the user. Assess User-Agent minimization independently.
4. **P0-4b · Missing guard confirmed, short final file unverified.** `HttpIntegrity.kt:118-142` breaks with bytes outstanding. The second call is in `HttpChunkWorkers.kt:260` at HEAD and line 283 locally. Only the initial assembly has a size guard at local lines 272-276. See also `HttpIntegrity.kt:98-112` and local workers lines 286-305. Inject a one-byte deficit and zero read during both joins, including damaged archives without a digest. Test with a digest, cancellation and successful retry. Never publish short output or remove recoverable parts on failure. Exercise P1-4 backup restoration separately.
5. **PRIV-1 · No in-app choice found.** `DashboardViewModel.kt:249` starts `UsagePing.kt:45-68` with install ID, version and platform. Successful days are recorded, failed sends can retry. Check the saved preference before scheduling and sending. With a mock endpoint, verify no requests after opt-out, restart or a prior failure. Verify re-enabling, daily suppression, `FETCHJET_NO_USAGE_PING=1` and existing platform exclusions. Align README and store disclosures with observed behavior.

### Six additional findings

| Tracking | Source assessment | Acceptance |
| --- | --- | --- |
| PIN-1 | `HiddenStore.kt:77-82,208,228-232` accepts 4–6 digits and uses 20,000 SHA-256 rounds. No cracking time verified. | Document what the lock protects separately from file encryption. Evaluate a versioned salted password KDF on target devices. Preserve legacy unlock and reset, migrate after authentication and test interruption without lockout. |
| P1-7 | The claimed empty result is contradicted by `HlsDownloader.kt:167-172` in the working tree and the equivalent HEAD guard. It throws or returns one media variant before callers at 263 and 392. | Test rendition-only, malformed, valid single and multi-variant playlists. Require a clear error or valid selection. Only open a crash defect if reproduced. |
| P0-12 follow-up | `ArchiveExtractor.kt:260-300` checks listings before external extraction and inspects actual output afterwards. | Test 7z, RAR and external ZIP in isolation. Enforce live limits, prevent path escapes during writes, abort and clean staging on overflow or cancellation. Retain listing and final checks. |
| P2-6 | `BridgeServer.kt:31,69,154`, `HttpListener.kt:191,225-236` and `ExtensionBridgeServer.kt:47,148` can represent overflow as null. Endpoint behavior varies. | Test below, at and above 4 MiB plus supported chunked input. Reject overflow with 413 before dispatch. Distinguish malformed, empty and timed-out bodies. |
| P0-13b | `PathResolver.jvm.kt:90-95`, Android 79-82, iOS 154-157 and native desktop 111-114 cap the stem separately. A long suffix can exceed a component limit. A late dot alone does not prove overflow. | Test long suffixes, multibyte names, reserved names and collision suffixes against platform limits. Keep normal extensions and existing task paths. |
| P0-11 | `Secrets.kt:24-36` returns plaintext on protection failure. Already tracked in sections 3 and 4. | Simulate unavailable key storage. Require a visible warning, no new plaintext, retained ciphertext and successful retry. Do not discard the whole task list for one failed field. |

### Structural review

- **Scheduler.** Extract membership, ordering, global and per-queue limits and start/stop windows from `QueueManagerRepository.kt:183-359`. Inject a clock and keep engine calls out. Test paused queues crossing a boundary, overlapping windows, restart, migration, manual pauses and capacity. Keep `DashboardViewModel` focused on presentation.
- **Engine contracts.** Exercise HTTP, FTP and torrent with shared scenarios and engine-specific expectations. Include FTP name claims at `FtpTransfer.kt:69,488`, torrent piece verification and HTTP digest mismatch. Record unsupported checks explicitly.
- **Shared rules.** Inventory actual implementations first. Move common filename validation, proxy decisions and error handling into tested shared logic where equivalent. Keep platform filesystem and key storage operations native.
- **Localization.** Evaluate one typed key catalog and generated providers. Check all 15 current providers, placeholders, RTL and missing keys at build time before replacing handwritten code.
- **Documentation.** `PLAN.md.partial` is tracked at HEAD and already deleted in the local working tree. Confirm any unique material is retained before finalizing that deletion. No cleanup performed by this review.
