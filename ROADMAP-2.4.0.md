# FetchJet 2.4.0 work list and download reliability plan

Original draft, 2026-12-02. Checked items record completed work. Use the current FetchJet build as the baseline and IDM as a reference for behavior to investigate.

## Release scope (2026-12-03)

The browser handoff, HTTP integrity, manual link replacement, and performance verification work below belongs to **2.3.0**. The owner is publishing 2.2.1 now. Use 2.2.1 and the recorded measurements as the baseline for 2.3.0. The handoff must produce one accepted download per browser request, even after a late or lost reply. Manual replacement depends on safe reuse of partial files, and browser recapture also depends on the handoff contract. See the [2.3.0 test handoff](ROADMAP-2.3.0.md#release-plan-2026-12-03) for the owner-verified Edge flow and the Windows performance baseline that comes next. Firefox-specific acceptance checks are deferred to a separate extension release.

### 2.4.0 queue scope

- Add named queues with persistent membership and order, independent concurrency limits, and one global download cap.
- Add per-queue start and stop schedules. Verify migration of existing tasks, overlapping schedules, and reopening the app inside and outside a schedule window.
- Decide recurring synchronization after basic queues and one-time scheduling work. Leave remote ZIP preview, saved Grabber projects, and advanced HLS work in the backlog pending prioritization.

[Shared release roadmap](.dev/docs/final-roadmap.md#ترتيب-الإصدارات)

## Implementation order

| Order | Work | Why now | Completion criteria |
| --- | --- | --- | --- |
| 1 · P0 | Browser handoff consistency | The timeout race is reproduced and can start the same download twice. | A late, lost, or repeated response produces one usable download or a visible recovery option. Verify app launch, pairing, timeout, and retry on desktop and Android with Chrome, Edge, and Firefox where supported. |
| 2 · P0 | Resume and file integrity | URL replacement depends on knowing which existing bytes are safe to keep. | Verify pause, termination, truncated pieces, stale manifests, changed validators, and invalid ranges. Tests either reproduce the expected SHA-256 or show a clear recovery path. |
| 3 · P1 | Replace an expired direct link | Users can recover a paused or failed download while keeping verified partial bytes. | Start with pasted links and cover browser recapture after the handoff contract is stable. Verify preservation of task identity, destination, and valid parts. Coordinate with the existing 2.3.0 item. |
| 4 · P1 | HTTP performance verification | The first Windows results cover one file size. Repeat before changing tuning again. | Measure short and large files, cold and learned limits, and constrained servers. Compare matching timing boundaries, final SHA-256, and refusal counts. |

Release gate for the selected scope is the [verification matrix](#release-verification). Keep the recorded Windows benchmarks as a baseline. Additional P2 features can be scheduled separately.

### First implementation batches

| Batch | Start in | Deliverable and check |
| --- | --- | --- |
| 1A · P0 | `extension/background.js`, `extension/test/capture.sim.js` | Turn the reproduced timeout into a deterministic test. Cover success, decline, timed-out reply after acceptance, and repeating the same browser event. |
| 1B · P0 | Desktop `BridgeServer.kt`, Android `ExtensionBridgeServer.kt`, shared `ExternalDownloadBridge.kt` | Add an opt-in handoff contract for paired clients. One request ID yields at most one accepted task. Return the recorded decision after loss of the response. Preserve the ordinary add and bulk workflows and cover extension/app version mismatch. |
| 1C · P0 | `desktopNative/tests/corehost/test_bridge.py` and the browser extension | Verify that the extension resumes or cancels the browser download using the recorded decision. Include a browser finishing while the app is deciding and extension service-worker restart. |
| 2 · P0 | `HttpChunkDownloader.kt`, `HttpChunkLayout.kt`, `HttpChunkWorkers.kt`, `desktopNative/tests/corehost/test_robust.py` | Verify resume files across pause, crash, changed identity, and merge recovery before extending the task model. Compare local bytes, reported ranges, and final SHA-256. |
| 3A · P1 | `HttpChunkSource.kt`, `QueueManagerRepository.kt`, `TaskCache.kt` | Add pasted replacement for a paused or failed HTTP task. Preserve its ID, path and safe partial bytes. An invalid candidate or cancelled validation leaves the original task usable. |
| 3B · P1 | The handoff contract from batch 1, plus the replacement flow from 3A | Support one explicit browser recapture session for a selected task. Verify ambiguous links, expired sessions, and a replacement whose size matches but content differs. |
| 4 · P1 | `desktopNative/tools/testserver/`, `test_slowtail.py`, `test_slots.py` | Record comparable throughput, valid output hashes, and server refusal counts before deciding whether further connection tuning belongs in this release. |

Batches 1 and 2 can be verified independently. Batch 3A follows batch 2 and batch 3B follows both. Named queues, remote ZIP listing, and saved Grabber projects can be specified after the core acceptance checks are settled.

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

- [x] Verify the existing local fixture server with `python desktopNative/tools/testserver/server.py --selftest` on Windows. All checks passed on 2026-12-02. This verifies the server, including ranges, change detection, throttling, and connection limits.
- [ ] Run FetchJet against the existing fixtures. Use `slowreq=N:KB` for a slow connection, `maxconn=1` for a connection cap, `busy=503&retryafter=S` for backoff, and `cutonce` for resume. Give each run a fresh `key` so counters start at zero.
- [ ] Record time to first byte, time to finish, time to merge, active connections over time, retries, bytes transferred again, and final SHA-256. Use the same file, server limits, and maximum connections for each run. Repeat timing runs and report median and spread.
- [x] Run the first Windows comparison with the same 24 MiB binary archive and server configuration, three repeats per case. Additional file sizes and platforms are still pending.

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

- [ ] Compare cold and warm starts, short and long transfers, and the existing slow-connection restart path. Measure whether the first 3 s window and later settling time leave throughput unused on transfers that finish quickly. Keep the user's manual connection override in the matrix.
- [x] Allow one early HTTP connection replacement in the final phase. The connection must be at least 1 s old, below one fifth of the observed peak, and have at least 2 s of estimated work left. Keep the existing minimum remaining bytes and later restart limits. The JVM suite passed with 594 tests, including the early-replacement regression.
- [x] Re-run the Windows Release core on the same 24 MiB ZIP with fresh local origins and SHA-256 verification. The slow request case dropped from 5.273 s median to 1.353 s (1.353–1.365 s), compared with the earlier IDM median of 3.662 s. The regular case stayed within the same range at 2.231 s median (2.231–2.240 s). The malformed range retry passed again.
- [x] Honor `Retry-After` seconds and HTTP dates on direct ranged `429` and `503` replies. Hold new pieces for that download while active transfers keep running. The host cap and fallback for absent or invalid headers remain in effect. A delay beyond the remaining stall budget reports an error. Windows JVM suite passed (593 tests, zero failures).
- [x] Compare refusal counts and completion time with a cap of two. Three 429 replies per cold run with FetchJet, with a roughly 3.1 s higher median time than IDM in this scenario.
- [ ] Profile refill behavior while the cooldown is active, and measure recovery from a cached low cap. Keep the low refusal count while closing the timing gap. Test shared HTTP changes on iOS from a Mac.
- [x] Trace cold two-slot runs on the Windows Release core (three fresh origins). The initial burst produced three 429s in 10–18 ms. The server was idle for around 1.9 s in total and served a single connection for around 8.2 s. Both slots were occupied together for only 14–17 ms. Completion was 10.479–10.489 s. The client estimates a cap of one from the surviving workers, then waits 10 s after the Retry-After deadline before the existing cap-raise path can run.
- [x] Try one additional slot after the first positive Retry-After cooldown for an origin without a learned cap. Keep the cooldown if the probe is refused. The Windows Release core completed the two-slot fixture in 6.707, 6.716, and 8.454 s, with three 429s each. The previous FetchJet median was 10.509 s and the earlier IDM median was 7.395 s. The one-slot fixture still completed at one active connection with five 429s per cold run. All files matched SHA-256.
- [ ] Explain variation in the two-slot case. Test the initial metadata GET separately because it can overlap the first piece burst at the server. Compare cold and learned caps on a wider set of hosts.
- [ ] Evaluate whether a minimum amount of remaining work or a measured time-to-finish avoids opening connections that cost more than they save. Use controlled runs to choose parameters.
- [ ] Keep candidates that improve the relevant baseline and preserve correct output, predictable small-file latency, and backoff on a constrained server. Compare the media scheduler separately before sharing changes.

## P0. Resume and file integrity

FetchJet already has `.partN` files, a `.chunks` manifest, and conditional range handling in `HttpChunkModels.kt` and `HttpChunkWorkers.kt`. Device sync also transfers the resume files.

- [ ] Verify pause/resume and app termination during writes, splits, and merge. Cover a missing or truncated part, a stale manifest, and resume from a transferred task.
- [ ] Verify changed size or ETag, invalid or mismatched `Content-Range`, a full response to `If-Range`, and 416. The result must either match the fixture SHA-256 or stop with a clear recovery path. Verify that completed bytes are reused when safe.
- [ ] Split that verification into three cases with the local fixture. A matching validator resumes at the first missing byte. A changed validator never appends a full response to the existing part. A matching status with shifted range bounds retries the original range. Use server request ranges to verify each outcome independently of the UI status.
- [x] Validate HTTP 206 range bounds in `downloadPiece` before passing the body to `pumpPiece`. Compare against the original request because in-flight splitting can shrink the local piece. The JVM tests cover matching, missing, shifted, and malformed headers.
- [x] Run the `wrongrange=first-piece` fixture against the Windows Release core. The server recorded one malformed header and a repeated request for the original range. The final ZIP matched its expected SHA-256.
- [ ] Keep older manifests readable. Coordinate any manual URL replacement with [the existing 2.3.0 item](ROADMAP-2.3.0.md#2-everything-else-prism-has-and-fetchjet-does-not-owner-picks-later).

### P1. Replace an expired direct link

IDM documents a per-task action that opens the original page and waits for the browser to capture a replacement. Strings referenced by `0x4ED610` confirm that only one task can wait for recapture and that IDM can ask whether a detected link belongs to that task. A separate recovery branch in `0x5D1BA0` downloads the owner page, probes a candidate, checks its nonzero size against the saved task, and compares further fields when present. The semantics of those fields and the complete browser candidate-matching logic still need verification. See `build/idm-comparison/idm-refresh-evidence.txt`.

FetchJet already persists the original source URL and captured headers in its task cache. `HttpChunkSource.fromOriginalLink` can re-resolve the original source after selected HTTP failures or an HTML response, and `HttpChunkDownloader` compares saved file identity when the result has a usable validator.

- [x] Start with one HTTP task in a paused or failed state. Provide a paste path and a separate action to reopen its original page. Preserve task ID, name, destination, and partial files while validating the candidate.
- [x] Probe the candidate through the existing downloader. Require valid range support and compatible file identity before reusing pieces. Test a changed validator and a same-size different file, including a new URL on another origin. When identity cannot be established, present an explicit restart choice and keep the existing partial data until the choice is made.
- [ ] For browser recapture, bind the replacement to the selected task and show a confirmation when association is ambiguous. Only use request headers captured for the replacement and keep source cookies scoped to the original origin.
- [x] On Windows corehost, test the same-file path with a local URL that expires mid-transfer, a replacement that reaches completion with the expected SHA-256, and server logs showing reuse of the already downloaded bytes. Cover cancellation and failed validation without changing the saved task.

## P0. Browser handoff

`extension/background.js` already pauses an in-progress browser download, sends it to the paired FetchJet bridge, and cancels it after a successful response. On failure it returns the download to the browser.

- [ ] Verify on Chrome, Edge, and Firefox with a local fixture. Cover app closed, pairing refused, a late successful response after a timeout, a browser download completing during handoff, and repeated events for the same download.
- [ ] Confirm what a successful bridge response guarantees and make a retry idempotent if testing shows duplicates. Every case should end with one usable download or a visible failure. Check single-link and bulk-link entry points.
- [x] Reproduce the 20 s handoff race in a Node simulation using the extension's actual `takeOver` and `giveBack`. With a deferred app response the event order was pause, browser resume, app acceptance. The standard capture simulation also passed.
- [ ] Make handoff acceptance explicit. A stable request ID and a status check need to distinguish accepted, declined, and unknown outcomes before the browser resumes. Verify on Chrome, Edge, and Firefox with a delayed desktop or Android bridge response.
- [ ] Define the bridge contract before implementing it. Bind the request ID to the browser download and the paired client. Keep task creation idempotent. A timeout before acceptance should expire or cancel the request. If only the response was lost, check the app's recorded decision before resuming or cancelling the browser download. Exercise duplicate events and extension service-worker restart.

## Follow-up static analysis

- REA confirmed that this build of `IDMan.exe` has no PE export directory. The RTTI-backed `CIDMLinkTransmitter` vtable at `0x70D67C` maps `SendLinkToIDM2` to `0x42CBB0` and `SendLinksArray` to `0x426BD0`. The single-link implementation calls `0x429E30`, which sends or posts Windows message `0x2B3E` on the traced branches. The MFC message map dispatches it to `0x49AD80`, which handles filename decoding and normalization, then calls `0x48A5F0`. That routine reaches `0x5C14D0` on task-registration branches. The latter allocates a task ID through `maxID` and writes file metadata. A separately verified start routine at `0x444E00` calls the session manager at `0x5D1AB0`. The exact route from registration to automatic start depends on the branch and remains unverified.
- `0x49E9A0` loads the stored queue value and parses space-delimited numeric IDs. The public scheduler documentation covers independently configured download queues and recurring synchronization. The saved-project follow-up also verified that `0x5C1080` writes task state under `Status`, and `0x5D1A90` calls `AfxBeginThread` on the asynchronous download-start branch.
- Queue follow-up: `0x49E3B0` writes the per-queue `q_%s.dt` file and `0x49EE60` reads it. Separate schedule routines use `s_%s.dt`. `0x466C00` walks queue members, checks eligibility and a queue limit, and can dispatch a start via `0x5D1AB0`. The full recurring synchronization and retry policy still needs a runtime trace. See `build/idm-comparison/idm-parity-evidence.txt`.
- Schedule settings: `0x529A90` writes separate start and stop switches, weekday selection, start day and time, stop time, and `FilesAtTheSameTime` on one branch. `0x529CA0` reads the schedule fields. `0x537BD0` and `0x537C90` store and read event records including `evQueueStarted` and `evQueueFinished`. Those records alone do not establish how an interrupted queue resumes. See `build/idm-comparison/idm-schedule-policy-evidence.txt`.
- ZIP follow-up: `0x55A8A0` locates the piece covering a ZIP directory offset, and `0x5FC480` reads from the end of the file, parses the end record and reads the central directory. This establishes tail-aware parsing and chunk selection. The exact network requests sent by the Preview action are still unmeasured. See `build/idm-comparison/idm-parity-evidence.txt`.
- ZIP scheduling trace: `0x561DB0` has a branch that tries the piece covering the directory offset before calling the normal largest-piece selector at `0x55AA20`. It falls back to the normal selector when the directory piece is unavailable or below the branch's cutoff. `0x5C0220` gates the call to the ZIP parser on required pieces being ready, and `0x5FDD20` looks for the end-of-central-directory signature. Compare standalone ZIP listing with listing available during an ongoing download as separate workflows. See `build/idm-comparison/idm-zip-flow-evidence.txt`.
- Grabber follow-up: `0x4D3060` builds `.igp` paths under `Grabber\Projects`, `0x4D99A0` opens the project registry, and `0x51F480` saves the recent-project list. RTTI identifies separate project scheduler and custom template classes. The file field layout and recurring execution rules remain open. See `build/idm-comparison/idm-grabber-storage-evidence.txt` and `build/idm-comparison/idm-grabber-evidence.txt`.
- `0x5A60C0` and `0x5A6240` parse HLS master and media playlist tags, including alternate media, segment sequence, keys, byte ranges, maps, and discontinuities. FetchJet already handles alternate audio, keys, byte ranges, and maps.
- [x] Preserve `EXT-X-DISCONTINUITY` at the original media or initialization boundary in FetchJet's local playlist. The JVM regression covers both kinds of boundary. Windows Release decoded both timestamp-reset periods and their AAC audio after the real HLS download. The corehost HLS suite passed 20 checks, and the shared JVM suite passed 604 tests.
- A Ghidra trace and a source inspection establish behavior for the paths they cover. Throughput, recovery time, and user-visible duplicate rates still need measured runs.

## IDM feature parity backlog

The Windows Ghidra project `build/idm-comparison/IDM643192.gpr` was saved and reopened without auto-analysis. `IDMan.exe.functions.tsv` indexes 21,918 internal functions and `IDMan.exe.strings.tsv` indexes 7,383 defined strings. The detailed evidence exports cover selected functions. Keep addresses tied to the installed build's SHA-256 and use the saved program for follow-ups.

The comparison is ready to guide the first implementation batches. Remaining IDM questions are tracked where they matter for a feature. These include preview network requests, every automatic-start branch, recurring queue and Grabber rules, and deeper media and Windows integration behavior. Use focused runtime checks when static evidence cannot answer a product question.

| Area | FetchJet today | Parity checks |
| --- | --- | --- |
| Browser handoff | The paired HTTP bridge handles direct, bulk and captured downloads. | Compare accept, decline, and retry behavior. Verify the late-response race and downloaded filename preservation. |
| Resume and URL changes | Part manifests, file identity checks, and source-based renewal are in place. | Cover manually pasting an expired URL's replacement and IDM's workflow of reopening the source page to associate a newly captured link with the existing task. Check changed validators and retention of valid bytes. Keep the manual replacement item linked to 2.3.0. |
| Download queues | `QueueManagerRepository` has a global concurrent-download limit and per-task start times. | Check named queues, queue-specific limits, reordering, start/stop, retry limits, and recurring sync behavior. Coordinate with the existing 2.3.0 named-queue item. |
| Site grabber | `SiteGrabber` crawls links with depth, page, file, parallelism, and probe limits. | Test saved projects, include/exclude filters, category routing, relative folders, and scheduled synchronization. Offline link rewriting is a separate behavior to verify. |
| ZIP preview | FetchJet has downloaded-archive validation and extraction through `ArchiveCheck` and `ZipReader`. | Check showing entries before downloading the full file. Reuse ZIP directory parsing and range handling where applicable. |
| Media | The shared engine has HLS and yt-dlp paths plus local audio/video merging. | Compare supported capture paths, variant and audio choices, discontinuities, live playlists, and resume after a partial stream. |
| Windows integration | The extension and local bridge provide the core workflow across supported platforms. | Compare outcomes for browser downloads, link selection and clipboard. Treat Windows-specific transport and driver internals as evidence for behavior. |

### P2 Windows browser extension setup

IDM registers its Chrome extension externally. The observed Windows registry entry contains the local `IDMGCExt.crx` path and version `6.43.18`. Ghidra also shows an Edge registration routine that writes `path` and `version` (`0x41AD60`). The observed Chrome entry and the Edge routine establish what IDM registers. Activation on fresh browser profiles still needs a runtime check. The extension connects to `com.tonec.idm` through Native Messaging after activation. See `build/idm-comparison/idm-extension-install-evidence.txt` and `build/idm-comparison/idm-edge-provisioning-evidence.txt`.

Verify FetchJet's existing Edge first-run registration first, then Chrome and Firefox onboarding. The regular Windows installer build already registers the Edge Add-ons `update_url` through `BrowserIntegration.mingw.kt`. Use supported browser distribution and keep FetchJet's existing paired bridge for the connection check. [Chrome external installation](https://developer.chrome.com/docs/extensions/how-to/distribute/install-extensions) · [Edge external distribution](https://learn.microsoft.com/en-us/microsoft-edge/extensions/developer-guide/alternate-distribution-options) · [IDM Firefox setup](https://internetdownloadmanager.com/register/new_faq/bi4.html)

- [ ] Edge. Install the regular Windows build, run FetchJet once with Edge closed, and launch Edge with a clean profile. Verify the registered ID and `update_url`, record any activation prompt, and check that the Edge Add-ons fallback opens the correct listing when discovery fails. Restart both apps and verify one extension entry.
- [ ] Chrome. On a clean Windows profile, verify store-backed discovery if the published listing supports it. Record the browser's activation prompt and verify the Chrome Web Store fallback if discovery is unavailable or the prompt is dismissed.
- [ ] Firefox. On a clean profile, verify the supported signed-add-on install route, user approval, and persistence after a browser restart. Use the published add-on listing if available and record a missing signed distribution route as a blocker.
- [ ] For each activated extension, pair it and hand off one local test download. Verify one FetchJet task and usable browser fallback when installation is declined or the app is unavailable. Confirm the Store, portable, and development builds skip automatic Edge registry registration.

### P2 acceptance details

- [ ] Named queues. Persist queue membership, order, weekday and start/stop settings across restarts. Verify two queues with different limits, overlapping schedules, a global cap, and restart inside versus outside a schedule window. Keep failed tasks usable and validate the one-time download flow before recurring synchronization.
- [ ] Remote ZIP listing. Reuse FetchJet's ZIP and ZIP64 directory parsing from `ArchiveCheck.kt`. Fetch bounded ranges for metadata, verify the archive identity across requests, and measure bytes transferred. Cover a long ZIP comment, corrupt or oversized directory, unsupported ranges, and a file that changes between probes. Selective file extraction is a separate scope decision.
- [ ] After standalone listing is verified, test whether an active FetchJet download can provide the same archive listing with its existing parts. Verify listing latency, duplicate bytes fetched, and total completion time before considering priority changes in the chunk scheduler.
- [ ] Saved Grabber projects. Reopen a saved scan with its start URL, scope, and filters. Verify project settings survive restart and remain separate from the found-file list. Evaluate recurring synchronization after saved projects work.
- [ ] Media parity verification. Start with `HlsDownloader.kt` and the existing `test_hls_pick.py` fixture. Compare alternate audio, initialization-map changes, and discontinuities across a master and a direct media playlist. Verify completed audio/video decode, duration, and stream selection. Live reload and partial-stream resumption need a changing-playlist fixture before implementation can be specified.
- [ ] Windows integration verification. Exercise captured downloads, explicit link and bulk selection, and clipboard entry through FetchJet's existing bridge and UI. Verify filename, source URL, selected task count, and fallback when the app is unavailable. Further WFP/TDI investigation is an evidence dependency only for an observed Windows-specific workflow gap.

### Parity readiness and evidence gaps

| Item | Ready to schedule | Evidence still needed |
| --- | --- | --- |
| P0 Browser handoff | Deterministic late-response regression and a paired handoff contract. | Verify real delayed acceptance and app restart on supported browser/platform pairs. Existing Node simulation proves the race, but does not measure its frequency. |
| P0 HTTP resume | Verify manifest, part-file and validator behavior with the local fault fixtures. | Exercise abrupt interruption at a deterministic write, split or merge point on the native core. |
| P1 Expired link | Pasted replacement, followed by one browser recapture session. | Full IDM candidate matching remains unknown. Validate FetchJet against its own expected file identity and recovery rules. |
| P1 Tuning | Repeat the controlled Windows baseline before tuning further. | Earlier IDM and FetchJet runs used different start/end measurements. Comparable cold and learned-host results are needed to claim a speed difference beyond those runs. |
| P2 Named queues | One-time queues with per-queue membership, order and limits. | Runtime behavior for recurring sync, failed-item rotation and restart is still open. Coordinate release ownership with 2.3.0. |
| P2 ZIP listing | Standalone metadata preview with bounded range reads. | Measure IDM Preview requests before asserting how many bytes it fetches or how it shares an active download. |
| P2 Grabber | Native FetchJet saved-project model with explicit scope and filters. | The IDM project format and recurring sync semantics are unresolved. Compatibility with `.igp` would need a format study and a separate acceptance specification. |
| P2 Media | Static playlists and discontinuity verification. | Live behavior needs a changing fixture and comparative runtime trace. |
| P2 Windows integration | User-visible handoff verification through the existing bridge. | Specific driver-backed gaps require a reproduced scenario before planning a Windows-only transport change. |

Public feature references for the resume, queue, and grabber checks. [Refresh download address](https://secure.internetdownloadmanager.com/register/new_faq/sites2_3.html) · [IDM Scheduler](https://www.internetdownloadmanager.com/support/idm-scheduler/idm_scheduler.html) · [Grabber Wizard](https://www.internetdownloadmanager.com/support/idm-grabber/grabber_wizard.html) · [Grabber Scheduler](https://www.internetdownloadmanager.com/support/idm-grabber/grabber_scheduler.html)

## Backlog: gallery-dl as the picture engine (idea of 2026-12-06; not 2.3.0, version not chosen)

Idea: gallery-dl reads the picture list of a post (X, Pinterest, Instagram, TikTok photos and more) and yt-dlp stays for video and as the fallback. It replaces our own yt-dlp picture plugins (`XPosts.kt`, `PinterestPosts.kt`, `InstagramPosts.kt`, the TikTok photo plugin) where gallery-dl covers the site.

Measured on Windows (2026-12-06, no sign-in, list only, original size on both): X post 1.7 s vs 2.6 s, Pinterest pin 1.2 s vs 2.1 s (gallery-dl vs yt-dlp with our plugins). About 1 s faster per link; the phone was not measured. Package size: about 0.8 MB zipped alone, about 1.4 MB with the `requests` libraries it needs (yt-dlp is about 2.9 MB); the standalone gallery-dl `.exe` is much larger and was not measured, so desktop should reuse the Python that already runs yt-dlp.

Does not help: Reddit. gallery-dl is blocked the same way ("blocked by network security", PLAN.md Step 20). Not tested: gallery-dl with an authenticated Reddit account (`oauth:reddit`), sites that need a sign-in, the real phone.

Before choosing a version: measure the same links on the Galaxy A56; check file names and picture order against the current plugins; decide how its sign-in cookies are passed on each platform; decide who updates it when a site changes (a second engine to maintain). Acceptance: a real post of each moved site downloads every picture on Android and Windows with the same names and order as today, and a failure falls back to the current plugin.

## Release verification

- [ ] Run shared JVM tests, desktop core/host checks on Windows, macOS, and Linux, and an Android build plus download smoke test.
- [ ] On a Mac, run iOS shared-engine smoke checks for any changes that reach iOS. Record every iOS/Swift change that still needs a Mac or device test.
- [ ] Record benchmark results and test coverage in the release work list before selecting which experiments ship.
