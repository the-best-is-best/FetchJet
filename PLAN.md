# FetchJet execution plan

Updated 2026-12-15. Work on one numbered step at a time. Start with **Step 25**. Record the build, platform, fixture and outcome before checking a step. [Release priorities](.dev/docs/final-roadmap.md) and [2.3.0 feature notes](ROADMAP-2.3.0.md#10-photo-posts-from-other-sites-added-2026-12-03-owner-asked) provide context. Steps 1–24 below are historical evidence.

## Current priorities

### P0 — File integrity and privacy

- [ ] Step 25. Clean up interrupted Hidden operations. Windows Step 10 left readable plaintext in a partial .fjpart after unhide. Interrupt hide and unhide mid-copy and before rename, then reopen twice. Verify that no readable temporary copy remains after recovery, unrelated files survive, and the original or restored file matches SHA-256.
- [ ] Step 26. Validate HLS byte ranges. HlsDownloader currently defaults a missing offset to zero and accepts any successful nonempty body. Resolve consecutive implicit offsets on the same resource. Test explicit and implicit ranges, initialization maps, ignored Range (200), shifted 206 and short bodies. Cache only the requested bytes. Verify the joined media against the fixture or fail clearly.
- [ ] Step 27. Verify HLS cache identity and key recovery. The local manifest change can adopt nonempty legacy parts without proof of identity. A failed key fetch can leave an empty key file. Test absent, corrupt and changed manifests, changed content at the same URL, interrupted key writes and a normal pause/resume. Reuse verified parts, refetch unverified data safely and confirm decrypted output. Preserve recoverable old tasks.
- [ ] Step 28. Check HTTP resource length in HttpChunkWorkers. A numeric Content-Range total can disagree with the known length and still pass matchesPieceRange. Exercise parallel pieces and single-stream resume with conflicting totals, unknown totals, changed validators and valid shorter replies. Never append conflicting bytes. Verify safe retry or explicit failure and SHA-256 on success.
- [ ] Step 29. Remove sensitive playlist URLs from diagnostics. HlsDownloader writes the full URL in verbose mode. Use synthetic signed URLs and check normal, error and retry logs with verbose on and off. Keep useful segment counts without tokens, credentials or cookies.

### P1 — Recovery and load

- [ ] Step 30. Resolve browser handoff after restart. In Step 8 the accepted task survived but Edge received unknown and remained paused. Replay the same ID after restarting the app and extension separately, before and after acceptance. Confirm one usable copy, no second task and explicit recovery for an unresolved decision. Repeat late and lost replies.
- [ ] Step 31. Retest external Firefox on Android with the current app and extension. The [2.2.1 report](#firefox-for-android-test-report) observed 403 and a repeated Add prompt. Record both versions. Verify one task on repeat, protected file SHA-256 or a clear supported fallback, and no credentials sent to a redirect destination.
- [ ] Step 32. Bound HLS retries. Count requests for expired links, permanent 403/410, transient errors and 429/503 with Retry-After. Stop repeated failures across the playlist, preserve valid parts and verify recovery after link renewal. Pause must interrupt waiting promptly.
- [ ] Step 33. Measure the local HostTransfers changes against a matching build without them. Run HTTP and HLS together on one host and separate hosts at 10, 20 and 50 tasks. Include 4K media, network changes, cancellation and 429/503. Compare peak RAM, throughput, fairness, refusals, time to recover and final hashes or media checks. Record cold and warm runs separately.
- [ ] Step 34. Define Start Now behavior before [2.4.0 queues](ROADMAP-2.4.0.md#240-queue-scope). Manual start currently bypasses the queue. With all slots occupied, test Start Now, Resume All and overlapping schedules against the agreed global and per-queue limits, including after restart.

### P2 — Measured optimizations

- [ ] Step 35. Profile Android package size and runtime memory. [Local arm64 baseline](.dev/docs/gap-analysis.md) attributed 74.6% of APK bytes to native libraries. Measure current release artifacts per ABI and Play delivery size. Isolate Python and libtorrent costs, compare one change at a time and verify media, torrent, offline startup and updates before adopting savings.

## Windows baseline

Steps 1–4 and 16. Five Windows Release runs per case. Median milliseconds to a readable file, 2.2.1 → 2.3.0. Cold 1 MiB 974 → 1007, cold 64 MiB 1216 → 1241, capped 64 MiB cold 2232 → 2234 and warm 1034 → 1009. Hashes matched, timing ranges overlapped and learned limits avoided repeat 429s. Use Release for benchmarks.

## Reliability checks

- Steps 5–8. Owner confirmed cold Edge launch. Pairing refusal, late replies and lost replies passed. Restart left the browser paused with an unknown decision after app completion (Step 30).
- Steps 9–10. Windows recovered missing, truncated and legacy HTTP parts with matching hashes. Interrupted Hidden operations recovered but left temporary files (Step 25).
- Steps 11–15. Android and iOS simulator in-app handoff and link refresh passed within tested scope. Step 15 closed by owner decision without a physical iPhone run. iPad coverage was inferred.
- Steps 17–21. [Photo post coverage and remaining checks](ROADMAP-2.3.0.md#10-photo-posts-from-other-sites-added-2026-12-03-owner-asked). Reddit excluded.
- Step 22. Duplicate link regression passed 55/55 on Windows. Repeated active and paused links retained one task in the iPhone simulator.
- Step 23. Windows error cards passed 18/18. Samsung covered 401 and expired-link refresh. The iPhone simulator covered Arabic error cards. Recapture no longer has a two-minute deadline.
- Step 24. Keep Slint. Against the Windows Qt Quick prototype it used 79 MiB less RAM during download and displayed its window 251 ms sooner.

## Firefox for Android test report

Firefox 161.0.1 on Galaxy A56 with 2.2.1-debug passed cold handoff and page restoration. A repeat reopened Add, a protected download returned 403 and a cross-origin redirect stayed in Firefox without leaking the fixture cookie. Retest in Step 31.

Detailed runs and build timings are available with `git show 0062e66:PLAN.md`.
