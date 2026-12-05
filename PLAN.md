# FetchJet 2.3.0 plan

Updated from the 2026-12-03 release handoff. **Next is Step 1.** Execute one selected step per task. Mark it done after its acceptance check and record the result in one line. Promote any reproducible file loss ahead of tuning.

Already implemented and checked on Windows: resume integrity after shutdown and file changes, manual link replacement, and Edge recapture (owner verified). Browser handoff simulation and bridge checks passed. Real-browser restart behavior and mobile verification are pending.

## Windows baseline

Use Windows release builds of 2.2.1 and 2.3.0 with isolated profiles, the same local fixture, identical settings, and a fresh fixture request key per run. For each case repeat the runs and record median completion time and spread, first-byte and merge time, peak memory, active connections, refused requests, and final SHA-256.

- [ ] Step 1. Compare a small direct file on both builds with cold host tuning. Both hashes must match the fixture.
- [ ] Step 2. Repeat the comparison for a large direct file with cold host tuning.
- [ ] Step 3. Repeat the large-file comparison with a local one-connection limit (maxconn=1) and cold host tuning.
- [ ] Step 4. Repeat Step 3 with the host limit learned in the same session. Record the measured bottleneck or lack of one.

## Reliability checks

- [ ] Step 5. Verify Edge handoff from a closed app. One accepted request must create one task.
- [ ] Step 6. Verify Edge handoff with pairing refused. The original browser download must have a usable recovery path.
- [ ] Step 7. Repeat Edge handoff with a late reply, then a lost reply and retry. Replaying the same request ID must not create another task.
- [ ] Step 8. Restart the app while an Edge handoff is unresolved. Verify there is no duplicate task and that the browser state and recovery action are clear.
- [ ] Step 9. Re-run Windows corehost resume checks with missing or truncated parts, an older manifest, and invalid Range responses. Require a matching SHA-256 or a clear recovery path.
- [ ] Step 10. Interrupt hide/unhide on Windows and reopen the app. Verify task state and files agree in both directions. Fix any reproduced loss before continuing.
- [ ] Step 11. Test Android in-app browser handoff with a local file, redirect, and local authenticated fixture. Verify one task, origin-scoped credentials, and return to the same page and scroll position.
- [ ] Step 12. Repeat Step 11 for iOS WKWebView on a Mac or iPhone.
- [ ] Step 13. Test Android recapture with the local expiring-link fixture (desktopNative/tools/testserver/expiring.py). Verify an accepted capture updates the same task and a cancelled or mismatched capture leaves it intact.
- [ ] Step 14. On Mac, build iOS and verify the SwiftUI replacement actions, then repeat Step 13 on iOS.
- [ ] Step 15. On iPhone, interrupt a background download and resume it. Check missing bytes, saved pieces, and final SHA-256.

## Performance and photo posts

- [ ] Step 16. If the baseline exposes a bottleneck, trial one change and repeat the affected baseline and integrity cases. Keep it only if the measurements improve and integrity and backoff pass.
- [ ] Step 17. After reliability passes, inspect a locally supplied Instagram single-photo and carousel fixture with the bundled extractor.
- [ ] Step 18. Repeat the extractor check for a locally supplied X photo post.
- [ ] Step 19. Repeat the extractor check for a locally supplied Pinterest photo post.
- [ ] Step 20. Repeat the extractor check for a locally supplied Reddit single-photo post and gallery.
- [ ] Step 21. For one confirmed site per task, reuse the TikTok photo-post flow and verify Windows and Android download every image and preserve normal video handling. Live-site acceptance needs a separate owner check.

2.2.1 publishing is owner-managed per the handoff. 2.2.2 is reserved for urgent fixes if needed. Firefox extension release checks are separate. Named queues and scheduling belong to 2.4.0. Public Hugging Face model downloads belong to 2.5.0.

References on request: [2.3.0 work list](ROADMAP-2.3.0.md#release-plan-2026-12-03), [reliability fixtures](ROADMAP-2.4.0.md#p1-windows-baseline-and-performance-verification), [release roadmap](.dev/docs/final-roadmap.md).
