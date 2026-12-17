# FetchJet 2.5.0

Two planned workstreams share the existing download engine. Keep external browser extension fixes, image capture, network policy and tool updates in [2.4.0](ROADMAP-2.4.0.md#release-verification).

Use BR for browser tasks and HF for public model tasks. The two tracks can proceed independently. Record platform-specific evidence before closing a step.

## In-app browser

Start with Android WebView in `InAppBrowser.android.kt`. Validate WKWebView in `FJPageBrowser.swift` independently on iOS. Record platform gaps and unsupported actions before claiming parity.

### P1-high · Media capture and handoff

- [ ] **BR-1** List distinct direct files, HLS and DASH manifests with source, size and quality when known. Filter fragments and duplicates. Test adjacent players, frames, redirects, authenticated files and two streams on one page. Send only the selected item. Explain ambiguous and unsupported blob sources without silently sending another item or the page.
- [ ] **BR-2** Test confirmation, cancellation, repeated taps and failure. Require one accepted task or visible recovery. Keep credentials scoped across redirects. Return to the same tab and scroll position. Recapture a replacement link for the original task and preserve only verified partial bytes.

### P1 · Tabs and session recovery

- [ ] **BR-3** Support entry from the app and Add Download, normal tabs, back/forward navigation and session restoration. Test tab switches, screen lock, process restart and WebView eviction. Release inactive tabs under memory pressure and restore URL and scroll without replaying downloads.
- [ ] **BR-4** Cover history, bookmarks, find in page, fullscreen video, per-site desktop mode, sharing and external opening. Check RTL, TalkBack and VoiceOver.

### P1 · Privacy and blocking

- [ ] **BR-5** Control permissions and pop-ups. Test updateable ad and tracker lists with blocking on, off and bypassed for a single site. Verify sign-in, legitimate pop-ups and media playback. Measure list size and startup impact.
- [ ] **BR-6** Enable private browsing only after proving session isolation. Verify no private history or restored private tabs and clear private cookies and storage on close without disrupting normal sessions.

### P2 · Settings and statistics

- [ ] **BR-7** Show browser settings and blocking counts. Verify counts respect site exceptions and do not retain private browsing history.

### Release verification

- [ ] **BR-8** Repeat the [2.4.0 baseline](.dev/docs/audit-2.4.0.md#7-android-reliability) on the same Android device and pages. Compare with Ezoo where available. Report capture accuracy, latency, duplicate tasks, memory and crashes. Use a separate FetchJet baseline on a real iPhone.

## 1. Hugging Face models

- [ ] **HF-1** Recognize a public model URL or `owner/name` in Add Download. Verify the file metadata API before implementation. Read names, sizes and available SHA-256 values.
- [ ] **HF-2** Group files by format and quantization. Test selection in Compose, Slint and SwiftUI with multiple GGUF variants and sharded weights. Include all required shards and exclude unrelated variants.
- [ ] **HF-3** Queue the chosen files as one group in a model folder through the normal HTTP engine. Test interruption and resume. Verify each available SHA-256 and reject mismatches. Distinguish missing hashes from verified files.
- [ ] **HF-4** Cover grouping in JVM tests and desktop handoff in corehost tests. Update localized strings and 2.5.0 release notes in all 15 languages.

Private and gated models, token setup and mirrors remain deferred.
