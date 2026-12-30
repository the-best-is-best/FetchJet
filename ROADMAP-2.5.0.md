# FetchJet 2.5.0

Two planned workstreams share the existing download engine. Keep external browser extension fixes, image capture, network policy and tool updates in [2.4.0](ROADMAP-2.4.0.md#release-verification).

Use BR for browser tasks and HF for public model tasks. The two tracks can proceed independently. Record platform-specific evidence before closing a step.

## In-app browser

Start with Android WebView in `InAppBrowser.android.kt`. Validate WKWebView in `FJPageBrowser.swift` independently on iOS. Record platform gaps and unsupported actions before claiming parity.

### P1-high · Media capture and handoff

- [ ] **BR-1** List distinct direct files, HLS and DASH manifests with source, size and quality when known. Filter fragments and duplicates. Test adjacent players, frames, redirects, authenticated files and two streams on one page. Send only the selected item. Explain ambiguous and unsupported blob sources without silently sending another item or the page.
  - BR-1/BR-2 source implementation (2026-12-30; unchecked pending Android/iOS device acceptance): removed blanket rejection of hosts with saved logins/cookies inside `BrowserMediaPicker` while keeping review-only handoff (`review = true`) and `BrowserRecapture` isolation intact; added bounded, deduplicated `.m3u8`/`.mpd` resource-timing observation (`performance.getEntriesByType('resource')`) to `BrowserMedia.script`. Cross-origin iframe isolation retained; real device tests on authenticated pages/two-stream pages remain open.
- [ ] **BR-2** Test confirmation, cancellation, repeated taps and failure. Require one accepted task or visible recovery. Keep credentials scoped across redirects. Return to the same tab and scroll position. Recapture a replacement link for the original task and preserve only verified partial bytes.

### P1 · Tabs and session recovery

- [ ] **BR-3** Support entry from the app and Add Download, normal tabs, back/forward navigation and session restoration. Test tab switches, screen lock, process restart and WebView eviction. Release inactive tabs under memory pressure and restore URL and scroll without replaying downloads.
  - [Mobile lifecycle checks](tests/browser/BR3-lifecycle.md) cover redundant session writes, failed checkpoints and the device benchmark plan. The ten-tab JVM regression went from 11 redundant file replacements to zero. Android and iOS device acceptance remains open.
- [ ] **BR-4** Cover history, bookmarks, find in page, fullscreen video, per-site desktop mode, sharing and external opening. Check RTL, TalkBack and VoiceOver.

### P1 · Privacy and blocking

- [ ] **BR-5** Control permissions and pop-ups. Test updateable ad and tracker lists with blocking on, off and bypassed for a single site. Verify sign-in, legitimate pop-ups and media playback. Measure list size and startup impact.
  - [Page permissions](tests/browser/BR5-permissions.md) covers temporary HTTPS media access, Android approximate location, revocation and recovery. Native verification, per-site bypass and blocking measurements remain open.
  - BR-5/BR-7 source implementation (2026-12-30; unchecked pending Android/iOS device verification): added `BrowserFilterListStore` (hosts/ABP `||domain^` parser, bounded atomic persistence, built-in fallback) and `BrowserBlockingStats` (non-private persisted blocked counter; strictly ignores private mode) in `BrowserFilterList.kt`. Wired both into Android `InAppBrowser.android.kt` & `BrowserSettingsPage.android.kt` (replacing `BrowserHostList.empty` and ephemeral `AtomicInteger`, adding reset action) and iOS `FJBrowserSettings.swift` (`filterRequests`/`thirdPartyCookies` toggles, `WKContentRuleList` compilation, non-private count + reset). Real blockers remaining: iOS `CLLocationManager` browser geolocation bridge and Android isolated private WebView profile remain unimplemented; remote filter-list HTTP updater source URL requires owner policy choice.
- [ ] **BR-6** Enable private browsing only after proving session isolation. Verify no private history or restored private tabs and clear private cookies and storage on close without disrupting normal sessions.
  - [Private session acceptance](tests/browser/BR6.md) covers the single iOS HTTPS window, cancellation and fresh retries, storage markers, interrupted sessions and download metadata. JVM policy tests and isolated Playwright contexts on Linux cover the portable paths. Native builds, WebKit delegates, process loss and real-device isolation remain open. Android keeps the ordinary WebView and explains that private browsing is unavailable.

### P2 · Settings and statistics

- [ ] **BR-7** Show browser settings and blocking counts. Verify counts respect site exceptions and do not retain private browsing history.

### Release verification

- [ ] **BR-8** Repeat the [2.4.0 baseline](.dev/docs/audit-2.4.0.md#7-android-reliability) on the same Android device and pages. Compare with Ezoo where available. Report capture accuracy, latency, duplicate tasks, memory and crashes. Use a separate FetchJet baseline on a real iPhone.

## 1. Hugging Face models

- [ ] **HF-1** Recognize a public model URL or `owner/name` in Add Download. Verify the file metadata API before implementation. Read names, sizes and available SHA-256 values.
  - HF source status (2026-12-30; unchecked pending cross-platform test/UI execution): added `ModelFileHashKind { SHA256, GIT_BLOB, MISSING }` and `ModelFile.hashKind` in `PublicModel.kt` so UI/callers can distinguish SHA-256 vs Git blob vs missing hashes without weakening mismatch rejection. `ModelLabels.kt` already performs base-locale fallback. Full migration of `ModelLabels.kt` / `Browser*Labels.kt` into `AppLocalization` remains deferred cleanup so 2.4.0 strings stay unchanged.
- [ ] **HF-2** Group files by format and quantization. Test selection in Compose, Slint and SwiftUI with multiple GGUF variants and sharded weights. Include all required shards and exclude unrelated variants.
- [ ] **HF-3** Queue the chosen files as one group in a model folder through the normal HTTP engine. Test interruption and resume. Verify each available SHA-256 and reject mismatches. Distinguish missing hashes from verified files.
- [ ] **HF-4** Cover grouping in JVM tests and desktop handoff in corehost tests. Update localized strings and 2.5.0 release notes in all 15 languages.

Private and gated models, token setup and mirrors remain deferred.

## Localization and market coverage

- [ ] **L10N-1 — Country/language coverage inventory.** Build a global market matrix using official language and reliable speaker data; distinguish official languages, widely used languages, locale/script variants, and actual supported FetchJet locales. Prioritize by demand, reach, and shared languages; deduplicate locale work across countries. Do not equate an official language with complete population coverage.
- [ ] **L10N-2 — Singapore.** Add Malay (`ms`) and Tamil (`ta`) alongside existing English and simplified Chinese. Verify locale selection, translations, font shaping/transliteration where applicable, and actual UI rendering. Tamil also improves India coverage.
- [ ] **L10N-3 — India.** Starting with Hindi and English already supported, plan Bengali, Marathi, Telugu, Tamil, Gujarati and Urdu first. Assess other scheduled languages against L10N-1; do not claim full coverage until verified. Reference: [India Census 2011 language tables](https://censusindia.gov.in/nada/index.php/catalog/42458/download/46089/C-1625062018.pdf).
- [ ] **L10N-4 — Localization acceptance for every new locale.** Reuse shared localization providers; test complete key coverage, placeholders, plurals, script/font shaping, bidirectional text, language persistence, fallback and layout on Android, iOS, desktop, and browser extensions. Update supported user-facing documentation and release notes for all enabled locales, not a hard-coded language count. Record platform-specific evidence before closing a language; preserve 2.4.0 unchanged.
- [ ] **L10N-5 — Country-first language picker.** Replace the flat list with a searchable country/region → language → locale/script or dialect hierarchy (show the last level only when real variants exist). Offer System default and All languages, preserve existing manual language preferences, and never infer nationality from IP or force a language by country. Use stable locale identifiers, shared language resources and explicit locale-to-base fallback; separate language selection from regional formatting. Verify country/language/variant back-navigation, switching, persistence, accessibility and shared locale identity on every supported platform.
- [ ] **L10N-6 - Language and dialect source catalog.** Use [localization sources](docs/localization-sources.md) for the global inventory, vetted dictionaries, Egyptian and Lebanese Arabic pilot variants, licensing and native-speaker review. No automatic dictionary redistribution or new runtime dependency.
