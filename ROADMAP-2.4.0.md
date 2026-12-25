# FetchJet 2.4.0 work list and download reliability plan

Updated 2026-12-25. **Release HOLD.** Keep each checkbox open until its normal and recovery paths have evidence. Record build, platform, result and remaining gaps beside the step.

[Release index](.dev/docs/final-roadmap.md#ترتيب-الإصدارات) · [Audit and tests](.dev/docs/audit-2.4.0.md) · [Next release](ROADMAP-2.5.0.md)

<a id="audit-24-code-and-security-audit-backlog-calibrated-2026-12-16"></a>

## Implementation order

### Acceptance update, 25 December (release remains HOLD)

- Windows: final native build and actual local media/name checks passed 31/31 + 4/4. JVM regression suite: 111 passed, 1 skipped, 0 failed (112 total). Update/archive guard checks passed; real signed release installation remains unverified.
- Android: verified public FFmpeg 7.1.1 build 5 (SHA-256 412f584315499eb1d21a10e9e63c1226443f128cdc07be16b9739fd9bf614c4a), source revision 14791a43. Actual ARM64 test device passed 13/13 library checks. User accepted debug app's MP4 Clip Only 05:55-06:05, full WebM and local cut; progress/size/ETA regression tests passed 7/7. No app release published.
- macOS: baseline dd3f7bb native media/name checks passed 35/35. iOS baseline simulator unit tests passed 8/8 and Xcode Debug build launched on repaired iPhone 17e simulator. Real video and final revision acceptance are still pending; no physical iPhone test.
- Linux: baseline native media/name checks passed 35/35, but existing pinned FFmpeg static binary reproduces a standalone HLS segfault. Alternative FFmpeg candidate is being evaluated; 5 of 105 JVM cases still fail with that candidate (1 skipped). Linux full media acceptance is incomplete.
- Remaining iOS UI/background changes are not part of this verified push. Re-run platform acceptance on the updated branch before release.

#### iOS first-frame compatibility, 25 December

- Actual iPhone 17e simulator app failed at 0% on Earth in 4K MP4 Clip Only. The app log recorded FFmpeg exit 1.
- Reproduced with the actual embedded iOS FFmpeg N-110285-ga3f49168dc (April 2023), using a standalone simulator harness linked to its exact static libraries. Both framehash and framecrc commands rejected the named demux time-base option. Legacy -1 passed both and preserved the 1/90000 video and 1/48000 audio timebases in a synthetic MP4. Frame hashing and validation remain enabled; no forced re-encoding and no change to non-iOS command arguments.
- Platform-specific time-base selection and iOS/JVM regression tests added; Windows affected regression run: 79 passed, 1 skipped, 0 failed (80 total). iOS Kotlin test, rebuilt app, and real-video retry remain pending. Embedded library has not been upgraded. Release remains HOLD.

#### Cross-version FFmpeg 9.1 acceptance, 25 December

- Linux's original pinned static FFmpeg reproduced an HLS crash and 14 failing regression cases. Tested maintained BtbN 9.1 (n9.1-58-gdc3fa0e87b-20261224), the dated 24 December release: Linux archive SHA-256 7c59de2095ab24bf6fd90eff355dc238874a50b12b899e103cf43af90472df35; Windows archive SHA-256 2fc2b6114495baaf4f86d880f180122998ba0cb6befbc96fd85c88bf400bd76d. Standalone HLS remux succeeded with 54,973 bytes.
- Added four failing-before-fix regression controls: exact MP4 decoded end despite edit-list phase, 1ms quantized Matroska timing with missing-frame rejection, Opus header/decoded pre-skip consistency and natural warning, and sample-exact WAV trimming (original 16/24-bit PCM sample bytes preserved). Lossless container test compares stream content/codec metadata, omitting only the container-specific report timebase. Existing incomplete-frame and inconsistent-timing rejections remain in place.
- Linux 9.1 isolated full targeted suite: 109 passed, 1 skipped, 0 failures (110 total). Windows isolated suites with original FFmpeg 6.1.1 and candidate 9.1: each 112 passed, 1 skipped, 0 failures (113 total). Installed FFmpeg and existing pins remain unchanged. The verified candidate is not yet shipped; native app/installer acceptance and supply-chain review remain necessary.
- iOS 9.1 candidate proved direct native C linking and synthetic codec tests on simulator; application integration deferred at user direction, original support retained. macOS candidate download unavailable; full final platform acceptance remains open. Release remains HOLD.

#### iOS embedded FFmpeg 9.1 and desktop follow-up, 25 December

- The owner resumed iOS acceptance. Pinned Munim FFmpeg v0.11.0 (upstream FFmpeg 9.1): archive SHA-256 `4a39eb16b72f1b56378ca9cc741ddeddec3ee324e864a35ee4a46d0037359dab`; both simulator/device slices and Info.plist are individually verified by the build script. Xcode Debug simulator build linked the actual new static library; obsolete FFmpeg-iOS-Lame/Support dependencies removed. No physical iPhone or signed IPA acceptance yet.
- The in-process bridge now distinguishes FFmpeg stdout from logs, preserves `ffprobe` JSON/version, and restores log callbacks following `ffprobe`. The actual simulator first-minute 4K clip downloaded 113,637,566 bytes with AV1 3840×2160 and AAC; retained first-frame SHA-256 matched the source probe exactly, but the checker incorrectly reported missing frames. Reproduced the library's persistent `-y`/`-n` conflict in one process; the no-overwrite wrapper uses a private sibling staging directory and atomic hard-link publication. Existing destinations are never replaced. The previous data remains retained; no artificial status edits.
- Exact repeated command test on the retained clip passed after the fix, with matching source first-frame hash. Reusable production Swift/C bridge test: 8 passed including no-overwrite; iOS Kotlin demux timebase test: 1 passed. Xcode Debug simulator rebuild succeeded. Real app Clip Only Earth MP4 4K 00:00–00:10: COMPLETED, 11,672,085 bytes, AV1 300 frames at 3840×2160, AAC, video 10.010 s, audio 10.0078 s, natural timing difference 8 ms. The 108 MiB prior task remains saved.
- Subsequent 1080p MP4 05:00–06:00 simulator test, same Earth source: initial boundary probe returned no video after a prior `-copyts` command. Reproduced the persistent `copy_ts` and `start_at_zero` FFmpeg globals, reset both before each native command, and passed 9/9 bridge tests and Xcode build. Retrying the same task now downloaded 17,951,231 bytes. Independent FFmpeg 9.1 inspection proved all 1,798 required H.264 frames are present, followed by one out-of-range video packet; AAC timestamps are continuous. Local isolated copy-only remux with input `-advanced_editlist 0`, `-copyts`, output `-avoid_negative_ts disabled`, and strict video PTS cutoff removed only that packet. Original and candidate packet payloads, exact timestamps (including first video PTS 992/30000), codec extradata and every audio packet match; decoded candidate has 1,798 contiguous frames and 2,585 contiguous audio frames. Original retained file unchanged. Integrated a guarded copy-only repair for nonzero MP4 clips up to ten minutes: exactly one out-of-range terminal packet only, exact SHA-256 packet and codec-header comparison, all audio unchanged, complete phase-aware frame continuity, original source digest/publish identity, separate private output, and fail-closed on missing/interior packets. macOS isolated 9.1 JVM affected suites: 71 passed, 1 skipped; final targeted five passed (new and existing phase checks, actual silent MP4 copy-only/missing rejection, packet proof, publication identity). Xcode simulator build succeeded and installed preserving all three existing files; native iOS linked FFmpeg independently repaired the exact retained 1080p clip to byte-for-byte identical output as desktop candidate (SHA-256 `d9a7411beb4704a2e7c4916f3537afe004bb02a48c851d5394d8511c80d2d157`), with 1,850 video packets including preroll and all 2,585 audio packets exact. Actual installed iOS simulator app: Check saved clip completed the exact 1080p 05:00–06:00 task at 100% in original quality, 2 ms natural timing difference, no new transfer. Published file 17,937,282 bytes and SHA-256 matches the independent candidate above; H.264 1920×1080 video 60.026333 s, AAC 60.002177 s; earlier 113,637,566-byte retained file and 4K 10-second completed file preserved. Windows exact de82ed72 focused regressions 5/5 (phase 2, publication 1, tail 2), no failure/skip. Source commit pushed and remote verified. Physical iPhone, signed package, dependency/license and final release gates remain HOLD.
- Desktop final b510a93 native checks: Windows/macOS/Linux 35/35 each; Linux and Windows candidate JVM suite 112 passed, 1 skipped each. macOS signed ETV 9.1-3 candidate was verified locally; 110 passed, 1 skipped and 2 range-order assertions failed only in deliberately gapped-source cases; downloader correctly stopped early with no audio or published file. Strengthened the source-byte bound and retained genuine gap rejections; targeted recheck 5/5. Candidate desktop pins are not deployed. Full exact rerun and packaged updater acceptance remain open.
- Release HOLD: review static FFmpeg dependency licensing and LGPL relink/source obligations, verify clean signed package and physical iPhone, and complete actual nonzero-range and final platform acceptance before publication. No app release authorized.

### Consolidated execution and acceptance, 24 December

Local evidence in `E:\tbib\FetchJet-audit\FetchJet-2.4.0-round{1,3}-2026-12-24.md` supplements the IDs below. Each row extends those steps once. Use this sequence for the repair batches before feature work.

| Order and priority | Existing work and scope | Required normal and recovery evidence |
| --- | --- | --- |
| 1 · P0 | 0.1 then 1.1–1.2, 1.9–1.10, 1.11, 7.4 · shared HTTP, FTP publication, desktop adapters | Preserve old targets, unrelated probes and scratch. Rename only locally, verify cancellable destination copy and recover repair/publish journals after kill. Single stream and chunks retry local placement without GET. Reject short reads, conflicting ranges and stale writers. |
| 2 · P0 | 8.7 Windows installer and portable, 2.7, 3.8–3.9 | Recheck the pinned-key signature at use, including delayed launch, both path separators and owner-only staging. Reject changed files and untrusted folders. Exercise supported archives, rejected tool versions, path, link and live quota failures. |
| 3 · P0 | 0.2–0.4, 7.1 · shared HLS | Resolve implicit byte offsets before clipping, require exact 206 coverage and body length. Test changed credentials vs rendition/key changes, missing identity and already joined tracks, retry and clock jumps. WT-2 freeze is a performance risk pending traces. |
| 4 · P0 | 1.3–1.8, 1.11 · direct and media streams | Verify legacy and sync imports, bounded refresh, missing maps, interrupted splits and writes. Measure allocated bytes per actual volume including concurrent reservations, FAT32, quota, Android cache eviction/SD, Linux disk vs tmpfs. Target ≤1.05× for eligible new direct jobs. Budget extraction and media separately. |
| 5 · P0 | 2.1–2.6, 3.1, 3.10, 3.14 | Fail protected writes per field, never memoize failed encryption, test concurrent export and recovery, consent and origin, Android backup, signed tool rollback. Real iPhone callback races, restored/hidden paths, empty names and publication failure. |
| 6 · P1 | 3.2–3.7, 3.11–3.13, 3.15–3.17, 4.1–4.8 | Test global, playlist, folder and hidden actions, limits 1/2/3/unlimited, delayed starts, manual pauses, future tasks and restart. Trace actual tool overlap and iOS callback ownership. Check known/unknown/resumed sizes, expired links, clip/merge and fallback transitions. |
| 7 · P1/P2 | 5–8, B1–B5 | Run delivery/retry and image gates, device sync, platform lifecycle, matched performance baselines and final artifact/SBOM checks below. |

Windows 2.3.0 Resume All is owner-observed. Before these edits the queue source matched local master, origin/master and 772f95b. The audit models are simulations. See the fresh local evidence below. Verify the actual button, timing, peak allocation and independent tool overlap on installed builds. Cross-volume moves may succeed without a staged fallback, Linux temp storage depends on its mount, and a download-site checksum alone cannot authenticate a tool. Do not infer a universal 2.5× peak, an empty HLS variant crash or always-serial Windows yt-dlp.

#### Follow-up acceptance · 25 December, release HOLD

- Pushed `0c2738a` and `dd3f7bb` to release-2.4.0. The owner's live Earth MP4 Clip Only 05:00–06:00 completed with a 2 ms natural timing notice. The owner also completed WebM Full Video, then cut; partial WebM is blocked before transfer. The source-reference frame match remains a separate claim. Native Windows direct ZIP test observed 32.0001 MiB payload, 33.5156 MiB peak volume decrease, 32.0156 MiB after completion, 2,974 bytes of named-file metadata overhead, same file ID and SHA. The earlier 10 GiB archive run also retained the file ID and showed 10.009811 GiB peak, not a second full copy. ZIP aggregate-space preflight is tested before writing; Native Extract shows required, available and deficit. Stream formats without declared total size do not inherit that guarantee.
- Remaining local update/archive changes: 7 JVM update cases and 5 Mingw Native unit cases passed (0 failures). Native Windows core-host tests refused unsigned/malformed installer and wrong folder (9 checks), and isolated Portable host refused an invalid signature while preserving its executable, archive and data. A real trusted-signature installation/restart is not yet verified; do not use the release private key in a test. The installed 7-Zip 26.02 passed 15 archive checks, including split volume and password cases. Synthetic old/unknown version processes were refused; no list/extract calls issued and archive bytes preserved (2 additional checks). The older host tests expecting unsigned installers to succeed were changed to explicit rejection tests; valid signed install remains open.
- `compileKotlinIosArm64` and `compileKotlinIosSimulatorArm64` passed on Windows. The two local iOS source changes still require actual debugger-free physical iPhone tests: ordinary backgrounding/lock during a throttled download, reopen, one completed task and one hash-verified file; then retry/callback ownership and cookie-consent checks. A Windows compile is not iOS runtime acceptance. Separate Android 2.4.0 Debug built successfully and launched on Galaxy A56 beside the production package; clip behavior is pending user/device evidence.
- No release publication was authorized. Never mark phased acceptance or distribution complete from these scoped results alone.

#### Working tree checkpoint · 24 December, release HOLD

Started from release-2.4.0 at 772f95b with the owner's local 1.11 addition. The comparison baseline is 35a4413 and c86aa10. The local round 2 file was unavailable. No conclusions rely solely on its preliminary notes. Prior reports and line numbers describe the inputs, before this batch.

| Evidence | What ran and what remains |
| --- | --- |
| Fresh, Windows JVM | 23 targeted classes, 158 reported test cases, zero failures or errors. Two optional live HLS cases and one real-cache case returned early without their environment inputs. HTTP and media-piece loopback servers used synthetic bytes. Pausing persisted 65,536 bytes of the first range. A repeated start left the map intact and resume requested offset 65,536. Unreadable identity metadata stopped reuse. Local recovery after a blocked destination made zero further requests for both single and parallel HTTP. C to E copy tests covered cancellation, wrong digest, preserving the old target, then successful replacement. A separate simulated interruption test verified matching .fjcopy prefix cleanup, refusal on changed bytes, ignoring an unrelated sibling and recognizing a published destination by hash. Tests also covered interrupted repair, partial export, malformed ranges, archive names, cookie origins, protected storage and hidden files. FTP tests cover parsing only. |
| Fresh, Windows sampling | FileStandardInfo allocation in the JVM task scratch directory during loopback download, including sidecars. For 3 MiB + 5 bytes, single reached 4,194,392 bytes (1.33×) and parallel 3,276,944 (1.04×). For 32 MiB + 5, single reached 33,685,592 (1.004×, 153 samples) and parallel 34,406,688 (1.025×, 115 samples). Samples can miss peaks and exclude destination allocation, scanner and extraction. The small single run exceeded target. Repeat on installed native desktop with representative archives before closing 1.11. |
| Fresh, queue | Six localhost HTTP tasks, repeated global and group commands, limits 1/2/3/unlimited, manual pause and explicit restart. Manual intent survived cache serialization. Existing records lack a pause reason and remain eligible. Verify real buttons, future schedules, named queues, rapid restart, mixed engines, physical devices and independent yt-dlp process overlap. |
| Compiled on Windows | Kotlin/Native Mingw shared logic and desktop core, Slint app markup, Android shared logic and Kotlin iOS simulator target. No host link, install, Swift build or device run. Full Linux and macOS compilation blocked offline by missing libraries (Linux Ktor 3.6.2 and serialization 1.13.0, macOS Ktor and Lifecycle among others). Isolated storage volume functions compiled for both targets with Kotlin/Native 2.4.21. Neither ran. |
| Remaining P0 | Eligible HTTP jobs stage in the private task cache. Same-volume rename avoids full assembly. On separate volumes allow one file on each, or up to two cache copies plus destination for legacy assembly or a retained parallel file on single-stream fallback, with additional repair space. Reservation accounting is conservative. Test provider limits, actual disk-full recovery, abrupt kill during copy and recovery of orphan .fjcopy files. Direct publication records a destination-bound copy journal after exclusive creation. Retry checks the prefix before removing a matching partial and copying again from the verified source. Changing folders or losing the journal can leave scratch behind. Verify process death before journal creation, after rename, and during cleanup. Verify updater refusal after tampering and ACL failure, live external archive quotas and link containment, stable HLS identity across credential rotation and mixed host saturation. |
| Remaining platform checks | Secure storage now refuses plaintext fallback. Failed encryption can retain an older task snapshot. Exercise key outages per field and persistent warning UX. Confirm cookie approval and redirects, signed media tool rollback, sync handoff on two devices, Android SD eviction and service restart. Check Swift callbacks and background delivery on a real iPhone, including late completion, hidden paths, pause and relaunch. |

[0 Baseline](#baseline) · [1 Integrity](#integrity) · [2 Credentials](#credentials) · [3 Platforms](#platforms) · [4 Queues](#240-queue-scope) · [5 Extensions](#extensions) · [6 Images](#image-capture-in-240) · [7 Performance](#performance) · [8 Release](#release-verification)

Phases 0–3 establish the baseline and release prerequisites. Phase 4 owns queues. Phase 5 may run alongside 4 after session isolation and bridge fixes. Phase 6 requires phase 5 and verified tool updates. Run phases 7–8 against the integrated candidate.

Audit IDs are stable references. The [canonical phase order](.dev/docs/codex-reply-2.4.0.md#4-proposed-execution-order-for-240) and these steps override earlier audit sequencing, including the old writer-first recommendation and step 3.8 version-gate reference. P0-4 comes first in phase 1. The version gate is now step 2.7. Release blockers are grouped by outcome: credential isolation, protected writes, exclusive task ownership, verified resume and assembly, bounded retries, safe platform lifecycle and archive safety. A failed or unverified blocker keeps release acceptance open. The old seven-row checklist is historical.

<a id="audit-24-phase-0--working-tree-regressions-fix-before-committing-local-hlshosttransfers-work"></a>

<a id="baseline"></a>

## Phase 0 — Baseline and local changes

- [ ] **0.1** Record HEAD, staged, unstaged and untracked inputs. Include HostTransfers.kt, ChunkLayoutManifestTest, HostTransfersTest and HostTransferLoadTest. Separate local changes from committed behavior. Run offline fixtures and record failures before editing.
- [ ] **0.2** WT-1 · P0. In HlsDownloader.kt:535–549, derive stable identity from the rendition, media sequence, byte ranges, init segment, discontinuities, IV and key ID. Exclude rotating credentials from playlist, segment and key URLs. Preserve parameters that select content. Re-resolve URLs on resume. If identity changes or cannot be proven, isolate cached parts and keys without deleting or mixing them. Test pause, rotate every signed URL and resume. Verify the final digest, no removal or re-fetch of verified segments during resume, and safe isolation for changed renditions, keys or init data.
- [ ] **0.3** WT-2 · P0. In HostTransfers.kt:81, estimate remaining bytes per host including HLS work pending outside the slot queue. Use known sizes or measured segment sizes. Treat unknown work as active and reserve zero for completion. Saturate the pool with an empty slot queue and pending segments. Assert a positive estimate and no false collapse at steady throughput. Verify sustained slowdown still triggers detection and mixed HTTP traffic remains unaffected.
- [ ] **0.4** WT-3 · P0. In HlsDownloader.kt:567–770, use monotonic time for Speedometer samples and the 250 ms progress throttle. Ignore non-positive deltas. Keep wall time for HTTP-date Retry-After. Simulate forward and backward clock jumps and repeated timestamps mid-download. Verify bounded non-negative speed, normal progress and both retry formats.
- [ ] **0.5** Record the [Windows baseline](#p1-windows-baseline-and-performance-verification) and [Android baseline](.dev/docs/audit-2.4.0.md#7-android-reliability) before tuning. Keep earlier IDM and Ezoo evidence separate from new results.

<a id="audit-24-phase-1--2--p0--final-240-release-blockers-7-items"></a>

<a id="integrity"></a>

## Phase 1 — Download integrity and recovery

- [ ] **1.1** **P0-4 · Cross-drive `copyIntoPlace()` recovery & cancellable `copyFileInBlocks()`** (`HttpChunkWorkers.kt:286-290`, `HttpChunkFiles.kt:52-96`, `HttpChunkDownloader.kt:229-235`): Make `copyFileInBlocks()` `suspend` with `ensureActive()`, write an `.assembled` marker after integrity verification, and run `deleteParts()` only after `copyIntoPlace()` succeeds. Check destination integrity and recover from a failed cross-volume copy before deleting source data.
- [ ] **1.2** P0-1. Serialize start, pause and cancel per task. Wait for the previous writer and cleanup to finish before another writer starts. Test rapid overlap and cancellation without a timeout that allows a second writer.
- [ ] **1.3** **P0-6 · `PieceDownloader.trim()` failure propagation & 206 `Content-Range` check** (`PieceDownloader.kt:324-336, 377-394`): Rethrow trim errors, use `FileHandle.resize(keep)`, and share `matchesPieceRange()` (preserving valid shorter 206 responses).
- [ ] **1.4** **P0-2 · Stop unbounded `ExpiredLinkException` retry storm in `PieceDownloader`** (`PieceDownloader.kt:153-212`): Enforce `STALL_FAIL_MS`, max consecutive refresh failures, exponential worker backoff, and immediate abort when `urlProvider(true)` returns the same rejected URL. Add `PieceDownloaderTest.kt`.
- [ ] **1.5** C-1. Verify local HTTP atomic manifest replacement and coverage tests. Complete equivalent checks in PieceDownloader. Reject gaps, overlaps, duplicate indices and truncated maps. Keep valid legacy layouts readable. Never reuse untrusted parts under a new split.
- [ ] **1.6** **P1-2 (merged P0-5) · Scoped `tickerJob` & guaranteed `.chunks` flush** (`HttpChunkWorkers.kt:111-136, 222-227`, `HttpChunkLayout.kt:202-212`): Launch `tickerJob` in scope, `cancelAndJoin()`, flush `.chunks` under `NonCancellable`, and clear `manifestDirty` only after disk write succeeds.
- [ ] **1.7** **P1-3 · Protect restored `PAUSED` scratch from `claimFileName` wipe** (`HttpChunkNameClaims.kt:17-38`, `HttpChunkDownloader.kt:222-235`): Count all unfinished tasks in `heldByOther()` and keep legacy scratch paths readable.
- [ ] **1.8** P1-6. Protect refreshed headers and URL visibility in PieceDownloader. Make assembly cancellable and test interruption.
- [ ] **1.9** **P1-4 · Restore `.partN.bak` on `CancellationException`** (`HttpIntegrity.kt:174-204`): Restore backups under `NonCancellable` before rethrowing cancellation.
- [ ] **1.10** **P0-4b · Assembly integrity.** Reject premature EOF in any piece. Validate total bytes after every assembly, including archive repair, before deleting parts, publishing or marking complete. Preserve recoverable data on failure.

- [ ] **1.11** **P0 - Bounded disk usage for large direct downloads (single staging file).** Windows report: roughly 2.5x storage during assembly/verification (not yet measured). Source confirms retained `.partN` files plus a second full assembled file (~2x), possible extra repair backups, and final cross-volume placement. Android and iOS foreground share `HttpChunkDownloader`; iOS background uses `NSURLSession` and must be assessed independently.
  - Measure allocated and peak bytes on the cache and destination volumes with synthetic large files, including ZIP/RAR/7z, single/multiple connections, repair, and low-space scenarios. Separate archive validation, Windows antivirus, and optional extraction; do not attribute extra space to a scanner without evidence.
  - Design one private staging file on the target volume where supported, with disjoint positional range writes, crash-safe verified range checkpoints, exclusive task ownership, and atomic publication only after length/digest/archive checks. Keep integrity checks and Windows scanning; never expose incomplete files as completed or open/execute them. Preserve legacy `.partN`/`.chunks` resume and device-sync compatibility; safely migrate or finish legacy tasks using 1.1-1.10 without deleting recoverable data. Do not create another full-size merge file or full-size repair backup in the new normal path.
  - Fail early with actionable free-space/destination permission information; handle unknown content length, full disk mid-transfer, cache eviction, SD card removal/FAT limits, non-seekable Android destinations and cross-volume placement. Use a bounded safe fallback when direct positional writes or atomic rename are unavailable; document its actual space requirement, never silently promise 1x. Preserve iOS system background transfer/resume and test its temporary-file move independently.
  - Acceptance: final SHA-256 matches fixtures; pause/resume, process kill/restart, cancellation, invalid ranges/changed validators, partial writes, disk-full and recovery preserve verified bytes or fail safely. For a seekable same-volume destination, target peak allocated data <= 1.05x final file size (plus bounded metadata; optional extraction excluded), measured rather than assumed. Verify Windows and Android physical-device behavior; iOS foreground/background on a real iPhone/Mac test host, and Linux/macOS desktop independently. No broader protocol/media refactor in this task; assess shared piece/media paths separately if the same symptom is reproduced.
Apply [resume fixtures](#p0-resume-and-file-integrity) and [network fault tests](.dev/docs/audit-2.4.0.md#7-android-reliability) throughout phase 1.

<a id="credentials"></a>

## Phase 2 — Session isolation and protected storage

- [ ] **2.1** P0-11. Prevent plaintext fallback per field. Preserve previous ciphertext when the key store fails, keep legacy reads, show a persistent Settings warning and never abort the entire task list for one failed field.
- [ ] **2.2** **P0-10 · iOS `fetchjet://` cookie-jar poisoning guard (preserving Safari extension)** (`IosFetchJetLinks.kt:36-68`, `DashboardViewModel.kt:367-369`): Ignore `cookie` on `fetchjet://download`; keep `fetchjet://add` cookies scoped to the pending dialog request only and defer `SiteCookieJar.remember()` until user confirmation. *(Needs Mac/iOS verification.)*
- [ ] **2.3** **P0-10b · Shared cookie isolation.** Scope remembered credentials to the exact origin by default across all platforms. Never infer permission to share a raw Cookie header from a common parent domain. Keep the iOS confirmation guard above.
- [ ] **2.4** **P1-high · P0-11 follow-up.** Protect cached Referer on write, migrate legacy values on successful save and retain usable tasks when key access fails. Review User-Agent separately. Test signed URLs through restart and export.
- [ ] **2.5** P0-7b. Synchronize TaskCache sealedValues access with backups and cache eviction.
- [ ] **2.6** P1-15 and P1-17a. Exclude pairing, device and torrent settings from Android backup and transfer rules. Clear hdrExtra on export and restore. Test old backup imports.
- [ ] **2.7** P0-12a. Check external archiver version before use. Keep the conservative 7-Zip 25.00 minimum until format-specific safety is verified. Test split and password ZIP, 7z and RAR separately.

Use the [Instinct acceptance cases](.dev/docs/audit-2.4.0.md#8-instinct-review) for phases 1–4.

<a id="audit-24-phase-3--5--p1--queue-resume--platform-stability"></a>

<a id="platforms"></a>

## Phase 3 — Platform stability and privacy

- [ ] **3.1** P0-8 and P1-13. Synchronize iOS task, sample and owner maps across callbacks. Flush before background completion, bound pause waits and check HTML and proxy handling. Stress-test on Mac and real iPhone.
- [ ] **3.2** **P0-9->P1 & P1-10 · Desktop `NativeApp.shutdown()` & `Dispatchers.Main` bridge** (`NativeApp.kt:283-297`, `Presenter.kt:78`, `BridgeServer.kt:197, 331-424`, `ExtensionBridgeServer.kt:640`): Stop active HTTP/Media jobs, clear `DashboardViewModel` via `ViewModelStore.clear()`, dispatch Desktop bridge callbacks on `Dispatchers.Main`, and validate `audioUrl`.
- [ ] **3.3** P1-12. Restore the Android bridge on BrowserReadyService restart. Pause and flush on foreground-service timeout. Set running state only after foreground startup succeeds.
- [ ] **3.4** P0-3. Serialize HTTP client creation per network revision and close superseded clients.
- [ ] **3.5** P0-7a and P1-9. Bound and lock torrent metadata caching and synchronize WebSeed progress.
- [ ] **3.6** **P1-5 · `QueueManagerRepository` state lock & delete flush** (`QueueManagerRepository.kt:59-64, 257-263, 1228-1275`): Synchronize `getInstance()`, flush `tasks_cache.json` after `removeTask()`, and mutate `pendingTasks` under `pumpLock` without awaiting engine `pause`/`cancel` inside `pumpLock`. *(Complete before/with Named Queues.)*
- [ ] **3.7** **P1-14 · 64-bit `ChangeNotifier` bitmask** (`Presenter.kt`, `ChangeNotifier.kt`, `app.cpp`): Widen before phase 4 **only if** Named Queues adds channel #33; otherwise add `check(channels.size <= 32)` and keep P2.
- [ ] **3.8** P0-12b. Reject unsafe ADS and reserved paths during archive extraction.
- [ ] **3.9** **P1 · P0-12 follow-up.** Enforce output limits and contain link writes during external extraction, retaining preflight and final checks.
- [ ] **3.10** P0-13a. Apply the download_file fallback after sanitization on Android and iOS. Test empty and dot-only inputs.
- [ ] **3.11** **P1-high · NET-1.** Default automatic torrent port mapping (UPnP/NAT-PMP) and local peer discovery off. Keep DHT available by default subject to proxy policy. Explain incoming connections and offer separate controls for mapping, DHT and local discovery on desktop, Android and iOS.
- [ ] **3.12** **P1 · PRIV-1.** Expose a persistent usage statistics opt-out on every platform. Apply it before startup sends and retries. Keep environment and development exclusions.
- [ ] **3.13** **P1 · PIN-1.** Explain the hidden-download lock boundary. Implement stronger secret verification and a six-digit minimum for new PINs with safe migration of existing locks.
- [ ] **3.14** **P1-high · Media tool updates.** Before IMG-3, verify yt-dlp and gallery-dl updates before activation and recover the last working version after failure. Keep Android native executables bundled.

3.14 partial implementation evidence (2026-12-25; not closed): exact immutable yt-dlp release tag and unique published SHA-256, bounded metadata/payload, candidate version and exit checks, last-known-good rollback on native/JVM desktop. Android previously removed the current directory before copying an unverified upstream file; now candidate digest and zipapp version are checked before staged swap, previous retained, running media processes prevent activation, startup recovers interrupted swap. iOS now verifies immutable upstream metadata and digest, stages update for next Python boot, rolls back on failed/interrupted import, rejects corrupted pending without blocking working copy, and verifies missing WebKit helper against release asset digest. Existing installed copies remain compatible; source authenticity beyond HTTPS/publisher manifests and signed distributions remains separately gated. Tests: desktop JVM MediaToolUpdatePolicyTest 6/6, Windows native compile success; Android assembleDebug all four ABIs; Swift production isolated verification/rollback 11/11, iOS Xcode simulator build and install/launch success, exact prior clips preserved. Official yt-dlp 2026.12.12 asset SHA-256 `64dc23fcd1838b1c085d20b4e60c63add7d8847f93348f58f28dc91ddf9a07cf` matches GitHub asset digest and SHA2-256SUMS; archive version 2026.12.12 and Windows Python 3.14 candidate reports same version. WebKit v0.1.1 asset digest/canonical URL verified independently. Mac system Python 3.9 is too old for current yt-dlp; no runtime replacement made. Real update/restart fixtures on each device, gallery-dl provenance/rollback and packaging/license review still open. macOS and Linux native compiles succeeded at afd1a33; Linux isolated JVM policy tests 6/6. Initial Linux native test-home compile had duplicate KLIBs; using the original single native toolchain resolved the build without a source change. Isolated gallery-dl 1.32.23 candidate verified six PyPI wheel digests; NASA Flickr list-only 25 of 26 images (8.12s, zero payload downloads), one skipped with TypeError despite exit zero. Completeness is partial, so retain existing fallback. Owner requests testing existing iOS photo adapters before any new library integration. Image feature remains unimplemented. No new public release.
Owner-reported Windows observations (2026-12-22): items 3.15-3.17 were observed on Windows; Android/iOS behavior is unverified. Verify mobile separately before claiming the issue is cross-platform.

- [ ] **3.15** Download progress display. Fix the total file size appearing twice while the downloaded size is missing. Show actual downloaded bytes and total size once each (for example, 12 MB / 100 MB), including unknown totals and resumed downloads.
- [ ] **3.16** Media range status. When downloading a selected video time range, show the actual post-download stage (merging/assembling audio and video, or trimming only when trimming is genuinely running). Verify progress labels and transitions through completion.
- [ ] **3.17** yt-dlp queue concurrency. Investigate the reported one-video-at-a-time behavior. Honor the configured concurrent download limit for independent yt-dlp tasks while keeping safe per-task ownership, pause, cancel, and completion. Test multiple queued videos with concurrency set above one and respect the limit of one when selected.

<a id="240-queue-scope"></a>

## Phase 4 — Existing queue reliability

Owner decision (2026-12-25): Named Queues and new scheduling UI are deferred to the undated backlog B6; they are not a 2.4.0 release requirement. Preserve existing scheduled starts, queue limits, manual pause, and existing reliability fixes.

- [ ] **4.6** **P1 · Android Wi-Fi only.** Apply the network preference to new, active and scheduled downloads. Resume only eligible tasks paused by this policy. See [network and update tests](.dev/docs/audit-2.4.0.md#7-android-reliability).
- [ ] **4.8** Owner-reported Stop All / Resume All regression (2026-12-23). Resume eligible tasks through the scheduler instead of starting every stopped task at once. Respect global and per-queue concurrency limits; preserve manual pauses and verified partial data. Reproduce on Windows, test limits of 1 and greater than 1, and verify Android/iOS separately before claiming parity.

Use [Android network tests](.dev/docs/audit-2.4.0.md#7-android-reliability) and the existing queue contract.

<a id="extensions"></a>

## Phase 5 — External browser extensions

- [ ] **5.1** **EXT-3 / EXT-5 · P1-high · Delivery and retry accuracy.** Retry known failures immediately without duplicating pending, accepted or uncertain deliveries. Preserve clip/review intent. Report actual accepted counts for current and legacy bridges, including partial rejection.
- [ ] **5.2** **EXT-1 / EXT-2 · P1-high · Video and quality targeting.** Open the clicked video and selected quality, including captured video/audio pairs. Keep explicit page actions separate. If the target is ambiguous, explain the failure and send nothing. Test adjacent videos, frames and unresolved sources.
- [ ] **5.3** **EXT-4 · P1 · Detected media selection.** Use the same eligible file selection for popup and context-menu bulk actions. Exclude streams, renditions and fragments. Preserve Canva and separate audio handling.
- [ ] **5.4** **EXT-6 / EXT-7 · P1 · Extension failure recovery.** Preserve manual input until success, restore controls after rejected messages, and confirm settings persistence before updating cached state or showing Saved. Cover popup, Options and site preferences.

- [ ] **5.5** Owner-requested download overlay sizing (2026-12-25). Keep the on-page media download icon compact by default; on pointer hover or keyboard focus expand smoothly without obscuring the video/image, and collapse on pointer leave/blur. Touch targets remain reachable without hover on Android and iOS. Test mouse enter/leave, adjacent media, scrolling/resizing, the correct target, repeated interaction, keyboard focus, RTL and touch; confirm no automatic download and no breakage of existing video/image actions on supported browsers.

5.5 implementation evidence (2026-12-25; Safari/physical touch and image/RTL acceptance remain open): real Chrome regression RED at 226.48px resting width; GREEN on Chrome 159 and Edge 159 (14 checks each), 34px resting icon, stable right anchor, hover/leave, focus/blur, 44x44 emulated touch controls. Firefox 162 temporary extension passed 14 checks, including compact remote iframe overlay, hover/leave and menu click. Seven existing JS suites (arrow, capture, content, direct, Canva and Udemy) exit 0; selected target, no automatic download and prior iOS handoff behavior retained. No store upload.

Run the [EXT regression cases](.dev/docs/audit-2.4.0.md#5-browser-extension-review), [automatic handoff checks](#p0-browser-handoff) and [link replacement checks](#p1-replace-an-expired-direct-link). Keep explicit page actions distinct from video selection.

<a id="backlog-gallery-dl-as-the-picture-engine-idea-of-2026-12-06-not-230-version-not-chosen"></a>

<a id="image-capture-in-240"></a>

## Phase 6 — Image capture and albums

- [ ] **6.1** **IMG-1 · Discovery.** Automatic discovery never starts a download. Detect images on load and scroll by default. Provide an independent off switch, filter small images and icons, deduplicate variants and bound per-tab memory. Clear stale results on navigation.

6.1 implementation evidence (2026-12-25): top-level DOM-only image discovery caches actual loaded HTTP(S) image URLs and natural dimensions in memory (256 maximum, explicit truncated state; scan limit 1500). Group by article/figure, exact duplicates within group and known pbs image-size variants only, retain signed-query variants and reject credentials/unsupported URLs/tiny images. Loaded/scroll/navigation and settings transitions tested; independently translated default-on setting fails closed when settings are unavailable. No network request or download is initiated by discovery. 11 deterministic cases passed, then Chrome 159 and Edge 159 real isolated 10 checks each and Firefox 162 real temporary extension 17 checks including previous iframe overlay regression; existing seven JS suites and all 15 locale tables passed. No iframe image discovery or physical Safari acceptance yet; page-wide gallery selection is 6.2, so keep 6.1 release acceptance open.
- [ ] **6.2** **IMG-2 · Selection.** Add an arrow for the exact image and a page gallery with previews, individual selection and Select all. Preserve the existing image context menu where supported. Send only confirmed selections and keep image batches separate from detected video files.

6.2 implementation evidence (2026-12-25): isolated real Chrome 159 and Edge 159 gallery has 4 thumbnails and no preselection; select-all/none, exactly chosen B+D on confirmation, image arrow sends actual hovered A (not latest detected image), and touch-emulated 44px target sends nothing on discovery. Edge also tested Arabic RTL. Firefox 162 temporary-extension gallery, select-all/none and selected two items passed with mocked bridge; prior iframe/video overlay checks still pass. Real 20-image lazy-scroll fixture passed, no automatic download. Common background 10 deterministic cases: stale/invalid IDs, exact subset, overlapping/repeated IDs, partial, pairing rejection/retry, uncertain timeout and oversized payload; iOS handoff/duplicate case passed without claiming acceptance. Existing seven JS suites and 15 translations passed. Selection bound to exact tab and page generation; existing paired /links endpoint reports accepted count and session ledger suppresses repeated/uncertain requests; iOS URL scheme opens review without confirmed accepted count. Actual app download acceptance/physical Safari remain open (bridge in real browser UI tests was deliberately mocked; no store upload).
- [ ] **6.3** **IMG-3 · Albums and engines.** Send the selected post or album to FetchJet. Preview the full ordered album at the highest available quality per image before download. Cover every site supported by either image engine. Use gallery-dl first for supported posts and albums, FetchJet HTTP for direct images and yt-dlp for video and audio. Keep legacy picture plugins for unsupported sites, extraction failures and known partial albums. Phase out each plugin only after verifying equivalent coverage and recovery across all affected sites and platforms. If extraction fails, show only images attributable to that post and flag incomplete results.

6.3 partial implementation (2026-12-25): shared router and strict source-attributed Flickr album adapter first. List-only external gallery-dl is opt-in, independent (no bundling, no app installation), pinned to 1.32.23, explicit approved launcher path and SHA-256, version checked and rehashed before invocation, bounded output/time and memory-only cache, no account cookies or payload. Windows actual verified isolated CLI invoked through Kotlin JVM provider: NASA album 25/26 (8.1s) explicitly PARTIAL, all 25 attributed to exact album/CDN with dimensions and zero preselected entries. Fallback must have same source evidence; no substitution of unrelated files. Android/iOS external provider disabled; existing legacy site adapters unchanged. 29 JVM tests (13 parser/router/policy + 1 opt-in live + 15 legacy) all passed; Windows native compile and Android all-ABI Debug succeeded. Optional launcher SHA checks do not vet every dependency of an externally managed environment, and no standalone release asset was available for the pinned GitHub tag. Production packaging/license and broad site coverage still open, as are native runtime and Mac/Linux/iOS checks.
6.3 X follow-up (2026-12-25): shared strict plain-post routing, original pbs CDN URLs, ordered image slots and exact tweet ID. The gallery-dl count is derived from emitted rows, not independent source proof: X stays UNVERIFIED until the legacy X adapter confirms the same source ID, expected count and image identities. Mixed/video and explicit /photo/N routes retain the old extraction behavior; an absent legacy photo result does not hide the video quality selector. Three new regressions failed before implementation. Windows 34/34 focused JVM tests passed (17 shared gallery + 2 real opt-in NASA metadata-only checks + 15 legacy adapters), including the 1600x900 NASA X photo and incomplete Flickr album. Python X adapter 8/8. On the prior 3dc4772 source, iOS Simulator 28/28 and macOS native compilation passed; latest source still needs platform verification. No provider bundled or public release.

6.3 cross-platform acceptance at 5daada1 (2026-12-25): Windows actual native Release core linked and Android assembleDebug passed; Linux isolated exact-commit JVM 32/32 and native compilation; Mac iOS Simulator 32/32 and macOS native compile, legacy Python adapter 8/8 on all three hosts. Native Windows actual approved Flickr preview passed in 10.31s: 25 rows, 0 selected, no tasks, visible incomplete 25/26 warning. The initial fixture timed out because its fresh home lacked the existing yt-dlp prerequisite (ENGINE_MISSING); seed a separately verified existing yt-dlp executable by path and SHA-256 rather than a fake, then the real test passes. Latest iOS Xcode Simulator build and install verified matching app dylib; pre-existing 4K and 1080p test files retained identical SHA-256. Actual NASA X preview shows one supported JPG with explicit Download button; no confirmed iOS selected-file transfer while Mac is locked. Physical Android/iOS, broader per-site parity and packaging/legal gates remain open; keep legacy plugins.

- [ ] **6.4** **IMG-4 · Verification and distribution.** Record compatibility, performance and recovery by platform and site. Carry the image scenarios into step 8.5.

6.4 verification evidence (2026-12-25): a deterministic popup regression reproduced the whole-page block after an uncertain/iOS handoff (RED: a disjoint unsubmitted image was disabled). GREEN: remember only submitted IDs for that tab and document generation; previously uncertain IDs remain blocked, select-all excludes them, changed selection during an outstanding handoff remains available, and no automatic retry. Desktop and iOS background ledger tests passed for disjoint and duplicate requests. Actual Chrome 159 extension paired with isolated native Windows Release core after its real pairing dialog; local gallery had three genuine 320x320 JPEGs, none selected initially. Only B explicitly selected; actual /links accepted one, exactly one task completed and only b.jpg (2230 bytes) was saved, SHA-256 5811859bc690fdb4187a529c139a835951e0ef56e602c56798843b32a238fb3d identical to fixture. No mocked bridge; isolated extension copy changed only loopback test port. Real Safari/iOS cancel and disjoint save, Android actual image acceptance, broad site coverage and public distribution remain open.

Use the [cross-platform image implementation plan](.dev/docs/image-engine-2.4.0-plan.md) and [IMG acceptance tests](.dev/docs/audit-2.4.0.md#6-image-capture-acceptance). Retire a legacy plugin only after tested parity on every dependent site and platform.

<a id="performance"></a>

## Phase 7 — Regression and performance

- [x] **7.1** P1-7. Check HLS dispatcher use, AES key retries and minimal header reads in removeDisguise. Test malformed masters in both selection paths. No empty-list crash is established.
7.1 evidence (2026-12-25): local JVM regression RED confirmed dangling 2160p stream tag incorrectly inherited the next 180p URI and a real temporary AES-128 key HTTP 503 with Retry-After: 1 failed immediately. GREEN 15/15 focused JVM cases (zero skips): exact rendition association, clear rendition-only/malformed errors in both selection paths, valid single/multi variants, retry key up to three attempts with server delay and prompt cancellation, permanent 403/invalid 15-byte key/excessive Retry-After 120 seconds not retried, existing range/discontinuity/size/disguise tests. Real synthetic encrypted HLS video (no audio or external content), using existing FetchJet FFmpeg: exactly two key requests and all 15 decoded frames matched original reference MD5. HLS network/disk work moved to IO dispatcher; removeDisguise already reads bounded header and streams remainder, unchanged. No empty-list crash reproduced. Windows native compilation and Android all-ABI Debug succeeded; same-source Mac and Linux each passed all 15/15 JVM cases with zero skips, including the real 15-frame encrypted video recovery. Linux opt-in used existing system FFmpeg 8.0.1, in line with production fallback (initial run 14 passed + one opt-in skipped because no app-local FFmpeg). iOS Simulator and native macOS/Linux compilation succeeded. Runtime Android/iOS HLS acceptance remains a separate release smoke gate.

- [x] **7.2** **P1-1 · Keep spare workers alive for `ConnectionTuner` ramp-up on 4-piece resume** (`HttpChunkLayout.kt:159-172`, `HttpChunkWorkers.kt:149-155`).
7.2 evidence (2026-12-25): RED deterministic four-piece resume test showed idle workers exiting while tuner still at 4. Keep idle workers only if a tuner can grow, splitting is allowed, a running range can safely split, and enough total bytes remain for tuning. Existing host cap/cooldown unchanged; small-tail and no-split cases exit spare workers. Final 32/32 Windows JVM (3 ramp, 10 tuner, 19 host limits) no skips. Actual loopback HTTP Range resume of 32 MiB with 1 MiB saved in each of four ranges reached 8 concurrent connections, 8 requests; no saved prefix was requested again, and output bytes/SHA-256 matched original. No claimed internet speed multiplier. Windows native compilation and Android Debug succeeded. Mac and Linux each passed the same 32/32 focused JVM cases without skips, including real 32 MiB four-piece resume: peak eight connections, eight requests, no saved prefix refetch, exact final bytes on all three desktop hosts. iOS Simulator, macOS and Linux native compilation passed; physical mobile runtime remains a separate acceptance gate.

- [ ] **7.3** **P2 · Engine contracts.** Exercise resume, cancel, name collisions and integrity failures per engine. Record unsupported capabilities.
7.3 evidence (2026-12-25; Linux and final Mac torrent checks pending): actual isolated Windows and macOS native Debug core at the same source passed 160 contract checks each using loopback fixtures: HTTP download/pause/resume/remove 29, integrity/mismatch 32, same-name 21, FTP collision/pause/resume/cancel 3, torrent local seeder 20, resume/replacement 20, media routing 31 and media-name 4 (fake yt-dlp metadata with actual direct payload; real HLS checked separately). Mac JVM 104/104. Initial stale test assumptions fixed rather than weakening checks: range-journal saved bytes SHA plus offsets, and dynamic local mock metadata URL. Additional actual torrent RED on Windows: Save as copy changed display name but reused old root; second incorrectly Completed without separate content although original preserved. Also HTTP-only webseed same-length mutated synthetic payload independently showed Completed with incorrect SHA. GREEN combined native core: create exclusive copy destination and keep actual metadata filename/path; webseed success must still pass libtorrent piece checking before Completed. Actual local torrent pause/resume retained saved progress with exact final file, Save as copy preserves both distinct correct files, cancel removes partial. Valid webseed exact bytes completed, corrupted webseed actually served but never marked Completed. Torrent JVM22/22 and Android Debug passed. No external swarm, no protected source content. FTP fixture has no server digest; verified against known fixture SHA externally, not a claim of protocol-supplied digest. iOS torrent unsupported by backend. Physical device and public release acceptance remain open.

- [ ] **7.4** P2-4. Test capped 206 responses, strict range validation and final lengths. Only continue from a verified offset with forward progress.
- [ ] **7.5** Repeat phase 0 measurements with the same fixtures. Compare slow tails, cold and warm caps, memory, CPU, energy and package size. Keep only changes with correct output and repeatable gains.

<a id="release-verification"></a>

## Phase 8 — Release verification

- [ ] **8.1** Run shared JVM tests, desktop core/host checks on Windows, macOS, and Linux, and an Android build plus download smoke test.
- [ ] **8.2** On a Mac, run iOS shared-engine smoke checks for any changes that reach iOS. Record every iOS/Swift change that still needs a Mac or device test.
- [ ] **8.3** Verify clean install, upgrade, legacy task and settings migration, partial downloads and offline restart. Record each result separately.
- [ ] **8.4** Test [Windows onboarding](#p2-windows-browser-extension-setup), pairing and handoff on Chrome, Edge and Firefox where supported. Verify Safari on macOS and real iPhone separately.
- [ ] **8.5** **EXT-Release · Browser extension distribution.** Record the approved extension version and verify actual publication on Firefox Add-ons and Microsoft Edge Add-ons. Install or update from each public store, confirm the installed version and extension ID, restart the browser, pair with FetchJet and repeat video targeting, quality selection, retry, bulk, settings and IMG-4 checks. Record browser, OS, app version and results. An unpacked build, submitted package or GitHub ZIP does not establish store publication or acceptance. Record pending review or unavailable updates as pending.
- [ ] **8.6** Record app acceptance and extension publication separately. Keep pending store reviews open. Release and store uploads remain owner actions.
- [ ] **8.7** Security gate before release acceptance. Perform a full source and shipped-artifact security review per platform (Windows, macOS, Linux, Android and iOS, as applicable), including browser extensions and native bridges. Inventory exact direct/transitive and embedded/static dependencies (Kotlin, C++, Rust/Slint, native libraries, FFmpeg, yt-dlp, gallery-dl and their runtimes when actually shipped); generate and verify a versioned SBOM and artifact hashes. Check current advisories against the real shipped versions, patches, and reachable input paths; review network/TLS, downloaded file and archive processing, subprocess invocation, credential storage, device pairing and update authenticity. Fix confirmed issues using compatible updates or verified patches, run focused regressions through the actual app, and re-scan final artifacts. Document affected editions/platforms, CVEs, evidence and unresolved risks; do not hide findings or close acceptance for unverified release blockers. Two preliminary reviews completed at `6f910ad`. Follow the [security review and remediation plan](.dev/docs/security-2.4.0.md) for remaining checks. Release acceptance stays open.

<a id="audit-24-p2--deferred--non-blocking-cleanup"></a>

## Non-blocking and deferred work

- **B1 · P2.** P1-8 HLS error state cleanup, P1-11 pairing locks and atomic saves, P0-7c early batches, P2-1 nullable task observation, P2-2 atomic state and removal cleanup, P2-3a atomic file counter.
- **B2 · P2.** P0-12c archiver argument separator and ratio limits, P0-13b full filename and extension limits, P2-6 explicit 413 and port alignment, P1-16 browser defensive flags, P1-17b automation cleanup, P1-18 tray behavior and P2-7 pasteboard polling.
- **B3 · Later.** P1-19 Android MediaStore, P2-5 isolated removal of unused androidUi iOS target and 11 source files, P2-3b layout consolidation, P2-6b listener unification and C-2 same-volume scratch with legacy migration.
- **B4 · Later.** Weekday scheduling, recurring sync, remote ZIP preview, saved Grabber projects and advanced live HLS. Keep core resume and static playlist regressions in scope.
- **B5 · Maintenance.** Review shared platform rules, generated language providers and the pending PLAN.md.partial deletion against [structural evidence](.dev/docs/audit-2.4.0.md#structural-review).

- **B6 · Undated · Named Queues and scheduling.** Deferred by owner on 2026-12-25. Preserve the requirements below; no release version or date assigned. Phase 4.6 and 4.8 remain existing queue reliability requirements in 2.4.0. Revisit when explicitly prioritized.
  - [ ] **4.1** Extract QueueScheduler with an injected clock. Test existing per-task starts and global concurrency first. Leave engine dispatch and persistence in QueueManagerRepository.
  - [ ] **4.2** Add named queues and explicit assignment. Verify existing tasks remain accessible.
  - [ ] **4.3** Persist membership and order. Test reordering, deletion, failed jobs, migration and restart with existing partial downloads.
  - [ ] **4.4** Apply each queue limit within the global cap. Verify two competing queues and slot release after pause, failure or cancellation.
  - [ ] **4.5** Implement one-time start and stop windows. Respect manual pauses and existing task start times. Keep weekday recurrence and recurring content synchronization in B4.
  - [ ] **4.7** Test overlapping windows, restart inside and outside each window, offline recovery, Wi-Fi transitions and manual stops. Verify no duplicate dispatch or lost tasks.

<a id="first-implementation-batches"></a>

<a id="-claude-third-review-adjustments"></a>

## Historical evidence and regression fixtures

The following sections preserve the 2.3 baseline and prior research. Their priority labels identify the original analysis. Only the numbered steps above drive 2.4.0. See the [review decisions](.dev/docs/audit-2.4.0.md#execution-decisions) and [earlier implementation sequence](.dev/docs/audit-2.4.0.md#historical-sequence).

## Release scope (2026-12-03)

The December 3 scope covered browser handoff, HTTP integrity, link replacement and Windows measurements against 2.2.1. See [recorded 2.3 results](.dev/docs/final-roadmap.md#ترتيب-تنفيذ-23). Retain Firefox store verification in step 8.5.

## Evidence from IDM 6.43.19.2

The findings below came from static analysis with REA and Ghidra. A later Windows test used the installed IDM build with local ZIP fixtures.

| Area | Finding |
| --- | --- |
| Chunk selection | `IDMan.exe:0x55AA20` scans the chunk list and selects the largest eligible remaining range. `0x55C300` checks that result against a computed threshold on one branch. |
| Connection ramp-up | `0x59A330` checks connection state and caps the next target. One branch doubles the target, and another includes 2 → 3, 4 → 6, and 6 → 8. The conditions and units of every field are still unresolved. |
| Resume and join | `0x5BDF60` writes `Downloaded` to the Registry. `0x561280` reads numbered records and measures existing bytes via `GetFileSize` when rebuilding chunk state. `0x562870` handles joining. |
| HTTP ranges | `0x58E630` builds bounded and open-ended Range requests. `0x58FB50` reads the end and total fields from `Content-Range` and has response branches for `ETag` and `Last-Modified`. The incoming-header handler at `0x5DEFE0` returns on `If-Range` before forwarding other headers. Whether another request path synthesizes that validator remains unverified. See `build/idm-comparison/idm-http-identity-evidence.txt`. |
| Browser handoff | The bundled Chromium extension can pause a browser download and cancel or resume it later. Native Messaging goes through `IDMMsgHost.exe:0x402830`, a per-session named pipe, and `IDMNetMon.dll`. Windows registration and the bundled type library identify `SendLinkToIDM2` and `SendLinksArray` on the COM server in `IDMan.exe`. The traced single-link path reaches the internal task registration routine. |
| Other areas | HLS markers, MP4/DASH class names, scheduler files, and WFP/TDI components were found in the distribution. They establish presence. The media, scheduler, and driver implementations were outside the detailed trace. |

## P1. Windows baseline and performance verification

- Run FetchJet against the existing fixtures. Use `slowreq=N:KB` for a slow connection, `maxconn=1` for a connection cap, `busy=503&retryafter=S` for backoff, and `cutonce` for resume. Give each run a fresh `key` so counters start at zero.
- Record time to first byte, time to finish, time to merge, active connections over time, retries, bytes transferred again, and final SHA-256. Use the same file, server limits, and maximum connections for each run. Repeat timing runs and report median and spread.

### First Windows FetchJet and IDM measurements

Three runs per case with the same deterministic 24 MiB ZIP served on loopback and verified against its SHA-256. IDM used its installed settings and was timed from command-line invocation to detecting the verified file. FetchJet used the freshly linked Windows Release core, its automatic connection policy, and time from dispatch to task completion. Each FetchJet run used a fresh local port to avoid carrying over learned limits. Keep these timing boundaries in mind when comparing the medians.

| Case | IDM median and range | FetchJet median and range | Observed server load |
| --- | --- | --- | --- |
| 3,000 KiB/s per connection | 5.023 s (5.022–6.183) | 2.302 s (2.299–2.306) | Peak 8 for IDM and 5 for FetchJet |
| Two connections allowed, Retry-After 2 s | 7.395 s (7.341–7.495) | 10.509 s (10.503–10.515) | Peak 2 for both. IDM: 38–878 HTTP 429 replies. FetchJet: 3 per run. |
| Fifth request at 100 KiB/s | 3.662 s (3.510–5.328) | 5.273 s (5.247–5.290) | Peak 4–5 for IDM and 4 for FetchJet |

The initial text-generated fixture triggered IDM's HTML confirmation dialog. The benchmark used binary ZIP content after that and excludes the first attempt.

In an additional same-origin run, FetchJet reused the learned host cap in subsequent transfers. The next two capped runs finished in 8.642 s and 8.615 s with zero 429 responses. Changing the fixture policy on that origin then left the next slow-tail run at one active connection. Use fresh origins for cold comparisons and test how an established host cap recovers when conditions improve.

## P1. Connection ramp-up and the last slow chunk

FetchJet already splits the largest eligible running piece when it has at least 2 MiB left, then divides the remaining range in half. `ConnectionTuner.kt` already doubles the cap during an automatic climb if measured throughput improves by at least 10%. It starts at four when no host setting is learned, uses a 3 s measurement window and 1.5 s settle time after a change, and freezes tuning below 6 MiB remaining. `HttpChunkLayout.kt` separately raises a cap reduced by server pressure one slot at a time. Media requests through `PieceDownloader.kt` have a separate scheduler.

- Compare cold and warm starts, short and long transfers, and the existing slow-connection restart path. Measure whether the first 3 s window and later settling time leave throughput unused on transfers that finish quickly. Keep the user's manual connection override in the matrix.
- Profile refill behavior while the cooldown is active, and measure recovery from a cached low cap. Keep the low refusal count while closing the timing gap. Test shared HTTP changes on iOS from a Mac.
- Explain variation in the two-slot case. Test the initial metadata GET separately because it can overlap the first piece burst at the server. Compare cold and learned caps on a wider set of hosts.
- Evaluate whether a minimum amount of remaining work or a measured time-to-finish avoids opening connections that cost more than they save. Use controlled runs to choose parameters.
- Keep candidates that improve the relevant baseline and preserve correct output, predictable small-file latency, and backoff on a constrained server. Compare the media scheduler separately before sharing changes.

## P0. Resume and file integrity

FetchJet already has `.partN` files, a `.chunks` manifest, and conditional range handling in `HttpChunkModels.kt` and `HttpChunkWorkers.kt`. Device sync also transfers the resume files.

- Verify pause/resume and app termination during writes, splits, and merge. Cover a missing or truncated part, a stale manifest, and resume from a transferred task.
- Verify changed size or ETag, invalid or mismatched `Content-Range`, a full response to `If-Range`, and 416. The result must either match the fixture SHA-256 or stop with a clear recovery path. Verify that completed bytes are reused when safe.
- Split that verification into three cases with the local fixture. A matching validator resumes at the first missing byte. A changed validator never appends a full response to the existing part. A matching status with shifted range bounds retries the original range. Use server request ranges to verify each outcome independently of the UI status.

- Keep older manifests readable. See [replacement checks](#p1-replace-an-expired-direct-link).

### P1. Replace an expired direct link

IDM documents a per-task action that opens the original page and waits for the browser to capture a replacement. Strings referenced by `0x4ED610` confirm that only one task can wait for recapture and that IDM can ask whether a detected link belongs to that task. A separate recovery branch in `0x5D1BA0` downloads the owner page, probes a candidate, checks its nonzero size against the saved task, and compares further fields when present. The semantics of those fields and the complete browser candidate-matching logic still need verification. See `build/idm-comparison/idm-refresh-evidence.txt`.

FetchJet already persists the original source URL and captured headers in its task cache. `HttpChunkSource.fromOriginalLink` can re-resolve the original source after selected HTTP failures or an HTML response, and `HttpChunkDownloader` compares saved file identity when the result has a usable validator.

- For browser recapture, bind the replacement to the selected task and show a confirmation when association is ambiguous. Only use request headers captured for the replacement and keep source cookies scoped to the original origin.

## P0. Browser handoff

`extension/background.js` already pauses an in-progress browser download, sends it to the paired FetchJet bridge, and cancels it after a successful response. On failure it returns the download to the browser.

- Verify on Chrome, Edge, and Firefox with a local fixture. Cover app closed, pairing refused, a late successful response after a timeout, a browser download completing during handoff, and repeated events for the same download.

- Use `extension/test/capture.sim.js` and `desktopNative/tests/corehost/test_bridge.py` to verify each paired download ID yields at most one acceptance. Test single and bulk delivery, version mismatch and worker restart. Query the recorded decision after a lost reply. Distinguish accepted, declined and unknown before resuming or cancelling. Cover expiry before acceptance and browser completion during the decision.

## Follow-up static analysis

- REA confirmed that this build of `IDMan.exe` has no PE export directory. The RTTI-backed `CIDMLinkTransmitter` vtable at `0x70D67C` maps `SendLinkToIDM2` to `0x42CBB0` and `SendLinksArray` to `0x426BD0`. The single-link implementation calls `0x429E30`, which sends or posts Windows message `0x2B3E` on the traced branches. The MFC message map dispatches it to `0x49AD80`, which handles filename decoding and normalization, then calls `0x48A5F0`. That routine reaches `0x5C14D0` on task-registration branches. The latter allocates a task ID through `maxID` and writes file metadata. A separately verified start routine at `0x444E00` calls the session manager at `0x5D1AB0`. The exact route from registration to automatic start depends on the branch and remains unverified.
- `0x49E9A0` loads the stored queue value and parses space-delimited numeric IDs. The public scheduler documentation covers independently configured download queues and recurring synchronization. The saved-project follow-up also verified that `0x5C1080` writes task state under `Status`, and `0x5D1A90` calls `AfxBeginThread` on the asynchronous download-start branch.
- Queue follow-up: `0x49E3B0` writes the per-queue `q_%s.dt` file and `0x49EE60` reads it. Separate schedule routines use `s_%s.dt`. `0x466C00` walks queue members, checks eligibility and a queue limit, and can dispatch a start via `0x5D1AB0`. The full recurring synchronization and retry policy still needs a runtime trace. See `build/idm-comparison/idm-parity-evidence.txt`.
- Schedule settings: `0x529A90` writes separate start and stop switches, weekday selection, start day and time, stop time, and `FilesAtTheSameTime` on one branch. `0x529CA0` reads the schedule fields. `0x537BD0` and `0x537C90` store and read event records including `evQueueStarted` and `evQueueFinished`. Those records alone do not establish how an interrupted queue resumes. See `build/idm-comparison/idm-schedule-policy-evidence.txt`.
- ZIP follow-up: `0x55A8A0` locates the piece covering a ZIP directory offset, and `0x5FC480` reads from the end of the file, parses the end record and reads the central directory. This establishes tail-aware parsing and chunk selection. The exact network requests sent by the Preview action are still unmeasured. See `build/idm-comparison/idm-parity-evidence.txt`.
- ZIP scheduling trace: `0x561DB0` has a branch that tries the piece covering the directory offset before calling the normal largest-piece selector at `0x55AA20`. It falls back to the normal selector when the directory piece is unavailable or below the branch's cutoff. `0x5C0220` gates the call to the ZIP parser on required pieces being ready, and `0x5FDD20` looks for the end-of-central-directory signature. Compare standalone ZIP listing with listing available during an ongoing download as separate workflows. See `build/idm-comparison/idm-zip-flow-evidence.txt`.
- Grabber follow-up: `0x4D3060` builds `.igp` paths under `Grabber\Projects`, `0x4D99A0` opens the project registry, and `0x51F480` saves the recent-project list. RTTI identifies separate project scheduler and custom template classes. The file field layout and recurring execution rules remain open. See `build/idm-comparison/idm-grabber-storage-evidence.txt` and `build/idm-comparison/idm-grabber-evidence.txt`.
- `0x5A60C0` and `0x5A6240` parse HLS master and media playlist tags, including alternate media, segment sequence, keys, byte ranges, maps, and discontinuities. FetchJet already handles alternate audio, keys, byte ranges, and maps.
- A Ghidra trace and a source inspection establish behavior for the paths they cover. Throughput, recovery time, and user-visible duplicate rates still need measured runs.

## IDM feature parity backlog

The Windows Ghidra project `build/idm-comparison/IDM643192.gpr` was saved and reopened without auto-analysis. `IDMan.exe.functions.tsv` indexes 21,918 internal functions and `IDMan.exe.strings.tsv` indexes 7,383 defined strings. The detailed evidence exports cover selected functions. Keep addresses tied to the installed build's SHA-256 and use the saved program for follow-ups.

These notes informed the original implementation batches. Remaining IDM questions are tracked where they matter for a feature. These include preview network requests, every automatic-start branch, recurring queue and Grabber rules, and deeper media and Windows integration behavior. Use focused runtime checks when static evidence cannot answer a product question.

| Area | FetchJet today | Parity checks |
| --- | --- | --- |
| Browser handoff | The paired HTTP bridge handles direct, bulk and captured downloads. | Compare accept, decline, and retry behavior. Verify the late-response race and downloaded filename preservation. |
| Resume and URL changes | Part manifests, file identity checks, and source-based renewal are in place. | Cover manually pasting an expired URL's replacement and IDM's workflow of reopening the source page to associate a newly captured link with the existing task. Check changed validators and retention of valid bytes. Keep the manual replacement item linked to 2.3.0. |
| Download queues | `QueueManagerRepository` has a global concurrent-download limit and per-task start times. | Check named queues, queue-specific limits, reordering, start/stop, retry limits, and recurring sync behavior. See [phase 4](#240-queue-scope). |
| Site grabber | `SiteGrabber` crawls links with depth, page, file, parallelism, and probe limits. | Test saved projects, include/exclude filters, category routing, relative folders, and scheduled synchronization. Offline link rewriting is a separate behavior to verify. |
| ZIP preview | FetchJet has downloaded-archive validation and extraction through `ArchiveCheck` and `ZipReader`. | Check showing entries before downloading the full file. Reuse ZIP directory parsing and range handling where applicable. |
| Media | The shared engine has HLS and yt-dlp paths plus local audio/video merging. | Compare supported capture paths, variant and audio choices, discontinuities, live playlists, and resume after a partial stream. |
| Windows integration | The extension and local bridge provide the core workflow across supported platforms. | Compare outcomes for browser downloads, link selection and clipboard. Treat Windows-specific transport and driver internals as evidence for behavior. |

### P2 Windows browser extension setup

IDM registers its Chrome extension externally. The observed Windows registry entry contains the local `IDMGCExt.crx` path and version `6.43.18`. Ghidra also shows an Edge registration routine that writes `path` and `version` (`0x41AD60`). The observed Chrome entry and the Edge routine establish what IDM registers. Activation on fresh browser profiles still needs a runtime check. The extension connects to `com.tonec.idm` through Native Messaging after activation. See `build/idm-comparison/idm-extension-install-evidence.txt` and `build/idm-comparison/idm-edge-provisioning-evidence.txt`.

Verify FetchJet's existing Edge first-run registration first, then Chrome and Firefox onboarding. The regular Windows installer build already registers the Edge Add-ons `update_url` through `BrowserIntegration.mingw.kt`. Use supported browser distribution and keep FetchJet's existing paired bridge for the connection check. [Chrome external installation](https://developer.chrome.com/docs/extensions/how-to/distribute/install-extensions) · [Edge external distribution](https://learn.microsoft.com/en-us/microsoft-edge/extensions/developer-guide/alternate-distribution-options) · [IDM Firefox setup](https://internetdownloadmanager.com/register/new_faq/bi4.html)

- Edge. Install the regular Windows build, run FetchJet once with Edge closed, and launch Edge with a clean profile. Verify the registered ID and `update_url`, record any activation prompt, and check that the Edge Add-ons fallback opens the correct listing when discovery fails. Restart both apps and verify one extension entry.
- Chrome. On a clean Windows profile, verify store-backed discovery if the published listing supports it. Record the browser's activation prompt and verify the Chrome Web Store fallback if discovery is unavailable or the prompt is dismissed.
- Firefox. On a clean profile, verify the supported signed-add-on install route, user approval, and persistence after a browser restart. Use the published add-on listing if available and record a missing signed distribution route as a blocker.
- For each activated extension, pair it and hand off one local test download. Verify one FetchJet task and usable browser fallback when installation is declined or the app is unavailable. Confirm the Store, portable, and development builds skip automatic Edge registry registration.

### P2 acceptance details

- Remote ZIP listing. Reuse FetchJet's ZIP and ZIP64 directory parsing from `ArchiveCheck.kt`. Fetch bounded ranges for metadata, verify the archive identity across requests, and measure bytes transferred. Cover a long ZIP comment, corrupt or oversized directory, unsupported ranges, and a file that changes between probes. Selective file extraction is a separate scope decision.
- After standalone listing is verified, test whether an active FetchJet download can provide the same archive listing with its existing parts. Verify listing latency, duplicate bytes fetched, and total completion time before considering priority changes in the chunk scheduler.
- Saved Grabber projects. Reopen a saved scan with its start URL, scope, and filters. Verify project settings survive restart and remain separate from the found-file list. Evaluate recurring synchronization after saved projects work.
- Media parity verification. Start with `HlsDownloader.kt` and the existing `test_hls_pick.py` fixture. Compare alternate audio, initialization-map changes, and discontinuities across a master and a direct media playlist. Verify completed audio/video decode, duration, and stream selection. Live reload and partial-stream resumption need a changing-playlist fixture before implementation can be specified.
- Windows integration verification. Exercise captured downloads, explicit link and bulk selection, and clipboard entry through FetchJet's existing bridge and UI. Verify filename, source URL, selected task count, and fallback when the app is unavailable. Further WFP/TDI investigation is an evidence dependency only for an observed Windows-specific workflow gap.

### Parity readiness and evidence gaps

| Item | Ready to schedule | Evidence still needed |
| --- | --- | --- |
| P0 Browser handoff | Deterministic late-response regression and a paired handoff contract. | Verify real delayed acceptance and app restart on supported browser/platform pairs. Existing Node simulation proves the race, but does not measure its frequency. |
| P0 HTTP resume | Verify manifest, part-file and validator behavior with the local fault fixtures. | Exercise abrupt interruption at a deterministic write, split or merge point on the native core. |
| P1 Expired link | Pasted replacement, followed by one browser recapture session. | Full IDM candidate matching remains unknown. Validate FetchJet against its own expected file identity and recovery rules. |
| P1 Tuning | Repeat the controlled Windows baseline before tuning further. | Earlier IDM and FetchJet runs used different start/end measurements. Comparable cold and learned-host results are needed to claim a speed difference beyond those runs. |
| Named queues (phase 4) | One-time queues with per-queue membership, order and limits. | Runtime behavior for recurring sync, failed-item rotation and restart is still open. Coordinate release ownership with 2.3.0. |
| P2 ZIP listing | Standalone metadata preview with bounded range reads. | Measure IDM Preview requests before asserting how many bytes it fetches or how it shares an active download. |
| P2 Grabber | Native FetchJet saved-project model with explicit scope and filters. | The IDM project format and recurring sync semantics are unresolved. Compatibility with `.igp` would need a format study and a separate acceptance specification. |
| P2 Media | Static playlists and discontinuity verification. | Live behavior needs a changing fixture and comparative runtime trace. |
| P2 Windows integration | User-visible handoff verification through the existing bridge. | Specific driver-backed gaps require a reproduced scenario before planning a Windows-only transport change. |

Public feature references for the resume, queue, and grabber checks. [Refresh download address](https://secure.internetdownloadmanager.com/register/new_faq/sites2_3.html) · [IDM Scheduler](https://www.internetdownloadmanager.com/support/idm-scheduler/idm_scheduler.html) · [Grabber Wizard](https://www.internetdownloadmanager.com/support/idm-grabber/grabber_wizard.html) · [Grabber Scheduler](https://www.internetdownloadmanager.com/support/idm-grabber/grabber_scheduler.html)

### Historical gallery-dl measurements

Measured on Windows (2026-12-06, no sign-in, list only, original size on both): X post 1.7 s vs 2.6 s, Pinterest pin 1.2 s vs 2.1 s (gallery-dl vs yt-dlp with our plugins). About 1 s faster per link; the phone was not measured. Package size: about 0.8 MB zipped alone, about 1.4 MB with the `requests` libraries it needs (yt-dlp is about 2.9 MB); the standalone gallery-dl `.exe` is much larger and was not measured, so desktop should reuse the Python that already runs yt-dlp.

Historical Reddit result: gallery-dl is blocked the same way ("blocked by network security", d154ac5:PLAN.md Step 20). Not tested: gallery-dl with an authenticated Reddit account (`oauth:reddit`), sites that need a sign-in, the real phone.
