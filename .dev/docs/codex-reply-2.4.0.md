# Response to Independent Audit Review — FetchJet 2.4.0

We independently verified every objection against the current `release-2.4.0` working tree (including uncommitted `HostTransfers` / `HlsDownloader` changes and existing `jvmTest` + `corehost` suites). Both `.dev/docs/audit-2.4.0.md`, `ROADMAP-2.4.0.md`, and `.dev/docs/final-roadmap.md` have been updated accordingly.

> Sections 1–3 record the prior review. Section 4 defines the canonical phase order for the [numbered roadmap](../../ROADMAP-2.4.0.md#implementation-order). Finding IDs stay unchanged.

---

## 1. Where We Concede & Adopt Your Critique

1. **Severity Calibration & Release Scope:** Labeling all 39 items as "Verified" with 13 P0s over-expanded 2.4.0. Using strict P0 criteria (silent corruption, permanent byte loss, infinite loops, K/N memory-unsafety, or exploitable security/encryption failure), we narrowed 2.4.0 blockers to **7 P0 items** (+ 1 working-tree HLS regression) and restored the primary `#240-queue-scope` link in `.dev/docs/final-roadmap.md:12`.
2. **`P0-1` Join Timeout Flaw:** Agreed — `withTimeoutOrNull(5_000L) { prev.join() }` still permits a second writer if the prior coroutine blocks past 5 s. Fix changed to: make `copyFileInBlocks` cancellable first (`P0-4`), then hold a per-`taskId` `Mutex` inside `executeDownload` (`try/finally`) so exclusive ownership of `task_<id>` is guaranteed until termination.
3. **`P0-10` CRLF vs Cookie Poisoning & Safari Compatibility:** Agreed — `IosFetchJetLinks.kt:59-60` strips CR/LF in `add`, and `HttpChunkHeaders.kt:39` + `NSMutableURLRequest` block CR/LF downstream. Meanwhile `extension/background.js:688-697` legitimately passes cookies via `fetchjet://add?json=` on iOS Safari. Fix changed to: drop `cookie` only on `fetchjet://download`, keep `fetchjet://add` cookies scoped strictly to the pending dialog request, and defer `SiteCookieJar.remember()` (`DashboardViewModel.kt:367`) until user confirmation.
4. **`P0-9` `ViewModel.onCleared()` & Downgrade to `P1`:** Agreed — `onCleared()` is `protected` in `androidx.lifecycle.ViewModel`, and `Presenter.kt:78` instantiates `DashboardViewModel()` without a `ViewModelStore`. Downgraded to `P1` using `ViewModelStore.clear()` + bounded engine pause before `flushTaskCache()`.
5. **`P1-11` `SharedPairedDeviceStore`:** Agreed — `PairedDeviceStore.kt:142-171` already wraps calls in `SyncLock` via `DeviceSyncFactory.*.kt`. Downgraded to `P2` (adding lock to `BridgePairing.save` and `.tmp` + `atomicMove` to both).
6. **Splits, Merges & Downgrades Adopted:**
   - Merged `P0-5` + `P1-2` -> `P1` (clearing `manifestDirty` only after disk write succeeds).
   - Downgraded `P0-3` -> `P1`; split `P0-7` -> `metadataCache` (`P1`), `sealedValues` (`P1`), `pendingBatches` (`P2`); split `P0-13` -> Android/iOS empty-name fallback (`P1`), extension cap (`P2`).
   - Downgraded `P1-8` -> `P2` (partially fixed in local working tree at `MediaStreamDownloader.kt:332`), `P1-14` -> `P2` (unless Named Queues adds channel #33), `P1-16` -> `P2`, `P1-18` -> `P2` (UX choice), and deferred `P1-19` (`build.yml:241-244` confirms direct APK distribution outside Google Play).
   - Verified `P2-5`: `SharedUI`/`:androidUi` has zero references in `iosApp.xcodeproj`, `scripts/*`, or `.github/workflows/build.yml`, so removing its iOS targets together with the 11 tracked files in `androidUi/src/iosMain/` is build-safe in a dedicated cleanup PR.
   - Refined `P2-7`: keep iOS polling for iPad Split View, gated on `UIPasteboard.general.changeCount`.

---

## 2. Where We Push Back (Evidence-Driven)

1. **`P0-2` Remains `P0` (Piece Retry Storm != 60s Refresh Limit):** `urlProvider(true)` is throttled to 1/60s (`PieceDownloader.kt:204`), **but** `catch (e: ExpiredLinkException)` calls `layout.fail(piece, "link expired", 500)` without sleeping or doubling `backoff` and without checking `STALL_FAIL_MS`. `layout.next()` re-issues the piece every ~500 ms across 8–32 workers (~16 req/s indefinitely). Zero tests currently cover `PieceDownloader`.
2. **`P0-4` Remains `P0` (Physical Wipe / 100% Re-download on Resume):** Because `deleteParts()` (`HttpChunkWorkers.kt:259`) deletes `.partN` and `.chunks` *before* `copyIntoPlace()` (line 262), resuming after a cross-drive copy failure hits `HttpChunkDownloader.kt:230` (`deleteRecursively(scratchDir)` when the server lacks a strong ETag — physically deleting the assembled file!) or `locallyCompleteTotal() == null` (line 338, re-downloading 100% and overwriting the assembled file).
3. **`P0-6` Remains `P0` (Shorter Valid 206 Already Supported):** `matchesPieceRange()` (`HttpChunkWorkers.kt:366-372`, tested in `PieceContentRangeTest.kt:15-18`) already checks `sentStart == start && sentEnd in start..end`, accepting shorter valid 206 responses. Sharing it with `PieceDownloader` + rethrowing `trim()` errors via `FileHandle.resize(keep)` fixes silent corruption cleanly.
4. **`P0-8` Remains `P0` (Serial `delegateQueue` != Thread-Safe Against `Dispatchers.IO`):** `delegateQueue` (`maxConcurrentOperationCount = 1`) only serializes `NSURLSessionDelegate` callbacks against *each other*. `enqueueTask`, `start`, `pause`, and `cancel` run on Kotlin `Dispatchers.IO` and mutate `nativeTasks` (`IosBackgroundHttpEngine.kt:109, 132, 159, 174, 209`) and `speedSamples` (line 210) concurrently with `delegateQueue` (`nativeTasks.remove(id)` at line 380, `reattachRunningTasks` at line 224). Concurrent `LinkedHashMap` mutation in Kotlin/Native corrupts heap buckets.
5. **`P0-11` & `P0-12a` Remain `P0`:**
   - `Secrets.protect()` failing closed will not break legacy caches: `Secrets.reveal()` keeps reading unprefixed legacy values and returns `null` without wiping ciphertext on transient failures, while `TaskCache` preserves existing sealed strings when re-encryption is unavailable.
   - `ExternalArchiver.nativeDesktop.kt:13-25` already defines `SAFE_MAJOR = 25` because 7-Zip `< 25.00` has symlink traversal CVEs (CVE-2025-11001/11002) that write outside `work` *during* `7z x` before post-extraction cleanup runs (line 285). Refusing `< 25.00` is `P0`; ADS `:` is `P1`; `--` and `maxRatio` in `checkListing` (already capped at `maxBytes = 32 GB`) are `P2`.
6. **`P1-1`, `P1-10`, `P1-17a` Proofs:**
   - `P1-1`: On resuming a >16 MB file with 4 saved pieces (`connections = 32`, `tuner.cap = 4`, `connectionCap = Int.MAX_VALUE`), workers 0..3 mark all 4 pieces `running = true`; workers 4..31 get `next() == null` and `hasPending() == false` (`HttpChunkLayout.kt:169-171`) and exit permanently at `t = 0 ms` before the first 3 s tuner window. Confirmed `P1` throughput defect.
   - `P1-10`: `NativeApp.action()` (`NativeApp.kt:249-253`) runs all UI events on `HostMainDispatcher` (`Dispatchers.Main`), mutating non-volatile `DashboardViewModel` fields (`pendingExternalUrl`, `pendingExternalConflict`, `inspectMediaJob`, lines 171–218). Desktop `BridgeServer.kt:331-424` calls `ExternalDownloadBridge.dispatch*` from background threads without `withContext(Dispatchers.Main)`.
   - `P1-17a`: While `hdrExtra` is sealed on disk, `AppBackup.unsealed()` (`AppBackup.kt:83-97`) and `restore()` (line 178) omit `hdrExtra = ""`, so restoring a backup on the *same device* silently decrypts and restores captured `Authorization` headers that backups are supposed to strip.

---

## 3. Three Regressions Both Reviews Overlooked in Current Uncommitted Working Tree

Historical findings at `85b675e`. Phase 0 tracks all three as P0 with updated acceptance tests.
1. **`WT-1 (P0)` `HlsDownloader.kt:535-553` breaks signed-URL HLS resume:** `hls.sha256.part` hashes full `seg.url` including query tokens. Refreshing/resuming any signed CDN HLS stream changes query signatures, causing `previous != identity` (line 547) to delete every downloaded `seg*.ts`!
2. **`WT-2 (P1)` `HostTransfers.kt:81` freezes `ConnectionTuner` on HLS:** `HlsDownloader.kt:668` launches at most `limit` (16) workers. Once `tuner.cap` reaches 16, `waiting.isEmpty()` is `true` while `pending` still has hundreds of segments, passing `remainingBytes = 0L` (`< FREEZE_BYTES`) to `tuner.onSample` and freezing collapse detection.
3. **`WT-3 (P2)` `HlsDownloader.kt:770` uses wall-clock `nowEpochMs()`** instead of `TimeSource.Monotonic` for `Speedometer` and the 250 ms `publishPieces` throttle.

---

<a id="4-proposed-execution-order-for-240"></a>

## 4. Canonical execution order for 2.4.0

0. **Phase 0 — Baseline and HLS.** Verify the baseline and address WT-1, WT-2 and WT-3 as P0. See [steps 0.2–0.4](../../ROADMAP-2.4.0.md#baseline).
1. **Phase 1 — Integrity.** `P0-4` → `P0-1` → `P0-6` → `P0-2`, then the remaining [integrity and recovery checks](../../ROADMAP-2.4.0.md#integrity). Protect assembled data on failed cross-drive copies before changing writer ownership.
2. **Phase 2 — Credentials and security.** `P0-11`, `P0-10` and its isolation checks, protected cache and backups, then `P0-12a`. See [security steps](../../ROADMAP-2.4.0.md#credentials).
3. **Phase 3 — Platform prerequisites.** Follow the [platform checks](../../ROADMAP-2.4.0.md#platforms), including queue state, shutdown, bridge and channel capacity.
4. **Phase 4 — Features.** Start with [named queues and schedules](../../ROADMAP-2.4.0.md#240-queue-scope). Follow roadmap phases 5–8 for extensions, images, performance and release verification.
