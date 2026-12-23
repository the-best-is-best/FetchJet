# FetchJet 2.4.0 security review and remediation plan

**Step 8.7 remains open.** Two preliminary reviews covered source and available local artifacts at `6f910ad` on `release-2.4.0`. Neither round built or ran release candidates. No fixes or release sign-off are recorded here.

## Round 1 — source review

The [earlier audit](audit-2.4.0.md#execution-decisions) supplies the historical IDs. Keep the [numbered roadmap](../../ROADMAP-2.4.0.md#implementation-order) as the work list. These observations confirm existing work and should count once.

| Existing work | Review result | Acceptance check |
| --- | --- | --- |
| [2.1–2.6](../../ROADMAP-2.4.0.md#credentials) | Protected storage failure handling and iOS handoff consent still need correction. Cross-origin isolation and backup coverage need verification. | Preserve protected values and other tasks through a key-store failure and recovery. Check consent, cancellation, redirects and legacy restore without sharing credentials across origins or devices. |
| [2.7](../../ROADMAP-2.4.0.md#credentials), [3.8–3.9](../../ROADMAP-2.4.0.md#platforms) | External archiver policy, output containment and size limits remain open. | Exercise supported archive formats, split and protected files, rejected output paths, quota failure and cleanup. Verify the actual external tool version. |
| [3.14](../../ROADMAP-2.4.0.md#platforms) | Mobile media update authenticity remains unresolved. The installed tool set can change after app installation. | Verify provenance and integrity before activation. Reject invalid updates, interrupt an update and restore the last working version. Repeat after restart. |

Source inspection alone did not establish end-to-end safety for [download recovery](../../ROADMAP-2.4.0.md#integrity), TLS and redirects, subprocess arguments, device sync, [extension pairing](../../ROADMAP-2.4.0.md#extensions) or app update signatures. Include these in final testing.

## Round 2 — dependency evidence

**Verified local inventory.** Eight APKs covered four ABIs each for 2.2.1 release and 2.3.0 debug. Windows evidence came from a local native build and its matching Slint SDK. These samples cannot establish what 2.4.0 ships.

| Component | Evidence and interpretation |
| --- | --- |
| Android | The bundled Python 3.14.6 and torrent runtimes carry separate OpenSSL copies, 3.6.3 and 3.5.5 respectively. Both match the affected ranges for [CVE-2026-35189](https://www.openssl-library.org/news/vulnerabilities-3.6/) (low severity, possible memory exhaustion). Confirm vendor patches and certificate processing in each runtime. |
| Windows | The torrent DLL contains OpenSSL 3.6.5, outside that advisory's range. The [3.6 support period](https://openssl-library.org/source/) has ended. The Slint DLL matched SDK 1.18.1 by SHA-256. |
| Rust / Slint | 110 crate/version markers in the DLL overlapped 101 of 492 SDK license entries. Reconcile the nine additional pairs with the producer's lockfile. OSV reported four advisories on the DLL markers and ten on the 501-pair union, including the first four. SDK entries may cover other targets. |
| Kotlin / Android | Offline OSV found no matches among 53 declared Maven coordinates and 105 AndroidX version records from arm64 APKs. These sets overlap and omit parts of the resolved graph. Grype had no usable local database. |

**Version alerts and exclusions.** No application-level exploitability was demonstrated.

- Rust markers include `pulldown-cmark 0.13.4` and `url 2.5.8`. Check enabled features and actual call sites. If applicable, require at least [0.13.6](https://rustsec.org/advisories/RUSTSEC-2026-0433.html) for both [Markdown advisories](https://rustsec.org/advisories/RUSTSEC-2026-0414.html) and [2.5.9](https://rustsec.org/advisories/RUSTSEC-2026-0592.html) for URL handling. Track [chrono](https://rustsec.org/advisories/RUSTSEC-2026-0543.html) as maintenance risk.
- The [Android FFmpeg pin](../../tools-pins/ffmpeg-android.txt) selects 7.1.1. Its decoder selection excludes the [JPEG2000 issue](https://nvd.nist.gov/vuln/detail/cve-2025-9951). The requested DASH demuxer could not be confirmed in the local binaries. Verify compiled features and AAC patches against [FFmpeg security records](https://ffmpeg.org/security.html). Evaluate standalone tools separately.
- Linux and macOS player recipes select FreeType 2.13.3. Linux also selects Expat 2.7.1. Verify packaged versions, backports and input reachability for [FreeType](https://github.com/advisories/GHSA-878v-mxg6-vj8f) and [Expat](https://github.com/advisories/GHSA-vjqp-pjp6-xcxx). The [macOS torrent recipe](../../desktopNative/torrent/build-mac.sh) pins OpenSSL 3.5.9. Linux system dependencies require evidence from the target distribution.
- The [Apple package lock](../../iosApp/iosApp.xcodeproj/project.xcworkspace/xcshareddata/swiftpm/Package.resolved) records wrappers. Verify the embedded FFmpeg, OpenSSL and [Python runtime](../../scripts/ios-prepare-frameworks.sh) separately. No final Apple or Linux packages were available. Record installed yt-dlp versions separately and include gallery-dl only where present. Historical benchmarks do not prove inclusion.

## Remediation order and release evidence

1. Follow the existing phase order for source corrections. In parallel, obtain producer build records and prioritize both Android OpenSSL copies and Windows support status. Evaluate [3.5.10 LTS](https://www.openssl-library.org/news/openssl-3.5-notes/) for compatible 3.5 builds. Rebuild 3.6 consumers against a supported compatible line. Test TLS, media extraction and torrent reconnect on each affected target.
2. Refresh media dependencies after confirming build features. Evaluate [FFmpeg 7.1.6 and 6.1.7](https://www.ffmpeg.org/download.html) for their respective branches where applicable. Recheck current patches before freezing versions. Test playback, subtitles, conversion, cancellation and retry. Resolve Rust matches through the SDK build and verify startup and rendering.
3. Exercise normal and failure paths through the installed app. Include resume after interruption, destination integrity, invalid certificates, redirect isolation, argument handling, pairing rejection and revocation, duplicate handoff, sync authorization and rejected update signatures. Record platform, build, test result and remaining risk.
4. Produce a versioned SBOM and SHA-256 manifest per final edition, OS and architecture, including extensions and bridges. Reconcile resolved Kotlin, C++, Rust, static libraries, nested runtimes and separately downloaded tools with package contents. Record build flags, vendor patches and tool provenance. Verify hashes against the distributed files.
5. Re-scan those exact artifacts with current advisory data. Record database dates and a disposition with supporting evidence for every match. Repeat after any rebuild. Keep 8.7 open while release-blocking findings or required platform checks remain unresolved.
