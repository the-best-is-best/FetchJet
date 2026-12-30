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
  - L10N-1 source created (2026-12-30; unchecked pending native/data review): added [l10n-coverage-matrix.md](docs/l10n-coverage-matrix.md) documenting the 15 enabled catalogs, planned locales (`ms`, `ta`, `bn`, `mr`, `te`, `gu`, `ur`, `arz-EG`, `apc-LB`), script/direction, fallback, and deduplication rules.
- [ ] **L10N-2 — Singapore.** Add Malay (`ms`) and Tamil (`ta`) alongside existing English and simplified Chinese. Verify locale selection, translations, font shaping/transliteration where applicable, and actual UI rendering. Tamil also improves India coverage.
  - L10N-2 blocker (2026-12-30; unchecked — no fake/unvetted machine translations added): `ms` and `ta` are registered as planned (`enabled = false`) in `LanguageCatalog.kt` and `docs/l10n-coverage-matrix.md`. Requires native-speaker-vetted 1,400+-key catalogs (`MalayProvider`, `TamilProvider`, extension tables) plus Tamil font bundling/fallback fix (desktop `03-font-fallback.slint` already flags missing Tamil glyphs; `AppFont.kt` only maps Latin/Arabic/CJK).
- [ ] **L10N-3 — India.** Starting with Hindi and English already supported, plan Bengali, Marathi, Telugu, Tamil, Gujarati and Urdu first. Assess other scheduled languages against L10N-1; do not claim full coverage until verified. Reference: [India Census 2011 language tables](https://censusindia.gov.in/nada/index.php/catalog/42458/download/46089/C-1625062018.pdf).
  - L10N-3 blocker (2026-12-30; unchecked): `bn`, `mr`, `te`, `ta`, `gu`, `ur` registered as planned (`enabled = false`) in `LanguageCatalog.kt` and `docs/l10n-coverage-matrix.md`. Requires vetted native translations and Indic/Nastaliq font verification before enabling.
- [ ] **L10N-4 — Localization acceptance for every new locale.** Reuse shared localization providers; test complete key coverage, placeholders, plurals, script/font shaping, bidirectional text, language persistence, fallback and layout on Android, iOS, desktop, and browser extensions. Update supported user-facing documentation and release notes for all enabled locales, not a hard-coded language count. Record platform-specific evidence before closing a language; preserve 2.4.0 unchanged.
  - L10N-4 infra fix (2026-12-30; unchecked pending locale tests): added `ur` and `he` to `fjIsRtl` and added regional/dialect fallback (`arz`/`apc` -> `ar`) in `extension/i18n/i18n.js`, aligning extension RTL and fallback with `LocalizationStart.kt` / `LanguageCatalog.kt`.
- [ ] **L10N-5 — Country-first language picker.** Replace the flat list with a searchable country/region → language → locale/script or dialect hierarchy (show the last level only when real variants exist). Offer System default and All languages, preserve existing manual language preferences, and never infer nationality from IP or force a language by country. Use stable locale identifiers, shared language resources and explicit locale-to-base fallback; separate language selection from regional formatting. Verify country/language/variant back-navigation, switching, persistence, accessibility and shared locale identity on every supported platform.
  - L10N-5 source implementation (2026-12-30; unchecked pending platform builds & UX verification): added separate `LanguageCatalog.kt` (territory-to-language catalog, search, Country -> Language hierarchy showing only enabled catalogs, explicit `resolveSupportedLocale` for regional/dialect fallback) and wired it into `AppLanguage.change()`, Compose `LanguagePickerContent` + `LanguagePickerPreview.android.kt` (Light/Arabic RTL), SwiftUI `SettingsGeneralPage.swift`, and Desktop Native `SettingsRows.kt` (preserving 32-bit Slint ABI). Pending: full runtime/accessibility verification and dedicated typed i18n labels for `Country`/`All languages`/`Search` picker headers once strings are translated.
- [ ] **L10N-6 - Language and dialect source catalog.** Use [localization sources](docs/localization-sources.md) for the global inventory, vetted dictionaries, Egyptian and Lebanese Arabic pilot variants, licensing and native-speaker review. No automatic dictionary redistribution or new runtime dependency.

## Verification update, 30 December 2026 (all gates remain open)

- **HF:** `PublicModelTest` (4/4) and `ModelGroupTest` (3/3) passed on JVM; `GalleryAlbumTest` (17/17) passed on JVM, Android host, and Mingw; corehost `test_hf3_recovery.py` passed 3/3 (saved offsets + SHA-256 restart, bad digest refused, cancel cleanup). Opt-in public checks `test_hf1`/`test_hf2`/`test_hf4` not run (require `FJ_HF*_PUBLIC*=1`).
- **BR:** JVM `BrowserHandoffTest` (4/4), `BrowserMediaTest` (5/5), `BrowserSettingsTest` (16/16), `BrowserSiteAccessTest` (7/7), `BrowserTabsTest` (33/33), `PrivateBrowserTest` (9/9) all passed. Real Samsung A56 (`com.michelle.raouf.fetch_jet.debug`): `Browser settings` opened cleanly (`Block some ads and trackers` toggle + host list + private-browsing notice rendered, zero crash; note blocked counter row stays hidden while count is 0). Android isolated private WebView profile, iOS `CLLocationManager` bridge, and remote filter-list URL remain open.
- **L10N-5:** Real Samsung A56 verified `LanguagePickerContent` Country→Language hierarchy (`Brazil`, `China`, `Egypt`, `France`, `Germany`, `India`) and `All` view (note: temporary reused labels currently display `"Language"` and `"All downloads"` instead of dedicated `Country`/`All languages`/`Search` i18n keys). Desktop `SettingsRows.kt` reverted to clean native language names to keep `test_report.py` green (17/17); dedicated Slint country-first picker remains open. `L10N-2`/`L10N-3` remain blocked on vetted native translations and Indic/Tamil fonts.
- **Mobile Add Source Popover (Design A, source/compile/test ONLY; unchecked pending phone visual/touch acceptance):**
  - Replaced `App.kt` `choosingSource` `AlertDialog` with compact anchored `AddSourceAnchoredPopup` (`AddSourcePopover.kt`) adjacent to `AddFab` (phone, above anchor) and `FjTopBar` `+` (tablet, below anchor), two 48dp+ rows (`Add link` / `Open browser` with vector icons), outside/back/tab-switch/dialog-open dismissal, Light/Dark/Arabic RTL `@Preview` (`AddSourcePopoverPreview.android.kt`), and typed localization keys (`addSourceAddLink` / `addSourceOpenBrowser` in `AppLocalization.kt`, `EnglishProvider.kt`, `ArabicProvider.kt`).
  - Removed mobile Browser entry from `MorePage.kt` (`MoreContract.kt`, `SettingsContent.kt`) and removed the in-app Browser Settings group from `SettingsPages.kt` `GeneralPage` while preserving browser-specific settings inside `InAppBrowser.android.kt` / `BrowserSettingsPage.android.kt`.
  - Offline checks passed (no ADB, no device install, no iOS/desktop edits): `:sharedLogic:jvmTest --tests "*MoreContractTest"` **3/3 passed (0 fail/err/skip)**; `:androidUi:testAndroidHostTest` (`AddSourcePopoverTest`) **4/4 passed (0 fail/err/skip)**; `:androidUi:compileAndroidMain :androidApp:compileDebugKotlin` **BUILD SUCCESSFUL**. Real-phone visual/touch/RTL acceptance on A56 remains open.
