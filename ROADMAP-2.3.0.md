# FetchJet 2.3.x

[Open work and acceptance checks](PLAN.md#current-priorities) · [2.3.0 release notes](release-notes/2.3.0/ar.md) · [Release priorities](.dev/docs/final-roadmap.md)

## Release plan (2026-12-03)

2.3.0 added link replacement, browser recapture, download error guidance and photo lists. [Recorded results](PLAN.md#reliability-checks) distinguish simulator, device and Windows checks. Follow-up work starts with file integrity and privacy (25–29), then browser recovery, HLS retries and load (30–33). Firefox extension delivery remains separate.

## 1. Hugging Face models

Deferred by owner on 2026-12-15 without a target version. Keep model selection, grouped downloads and hash verification out of current work.

## 2. Everything else Prism has and FetchJet does not (owner picks later)

Unscheduled ideas include player sound improvements, archive preview, saved Grabber projects and media tooling. See [Android package measurements](.dev/docs/gap-analysis.md) before size experiments.

### 9e-B. In-app browser and ad blocking (Android): 66 missing, 13 partial

Historical comparison counts only. Follow the [mobile browser roadmap](.dev/docs/final-roadmap.md#المتصفح-الداخلي-على-android-وios) for current scope.

### Android 7–8 trim previews

Owner-requested follow-up. Measure time per tile and total time on API 24 before trying keyframe previews below API 27. Preserve exact cuts and verify no regression on API 27+ and Galaxy A56.

## 10. Photo posts from other sites (added 2026-12-03, owner asked)

- Instagram and Pinterest photo lists were owner-tested. Windows also downloaded the supplied Pinterest image and video. YouTube Community supports pictures and attached videos. Reddit remains blocked and out of scope.
- X picture extraction passed fixtures. The owner confirmed X videos on Galaxy A56. Verify a real photo post separately. For new sites check complete image sets and mixed posts on Windows and Android.
- Find files filters inaccessible items. Unsupported sites fail early. For the Mac sign-in popup, check Escape, outside click, Return in the password field and Arabic dark mode. See [Mac handoff](HANDOFF-MAC-2.3.0.md).

Original comparisons, fixture instructions and design notes are available with `git show 0062e66:ROADMAP-2.3.0.md`.
