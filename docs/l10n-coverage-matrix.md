# FetchJet 2.5 Global Language Coverage Matrix (`L10N-1`)

Source methodology: [localization-sources.md](localization-sources.md) (Unicode CLDR, IANA Language Subtag Registry, India Census 2011).

This inventory separates **official/widely used languages**, **locale/script variants**, and **enabled FetchJet catalogs**. It never equates an official language with full population coverage, never infers nationality from IP, and exposes only complete, vetted catalogs in the app picker.

## Enabled catalogs (15)

| Locale | Autonym | Script / Direction | Primary territories (deduplicated) | Fallback | Status |
| --- | --- | --- | --- | --- | --- |
| `en` | English | Latn / LTR | US, GB, SG, IN, AU, CA, NZ, IE, PH, ZA, NG | — | Enabled |
| `ar` | العربية | Arab / RTL | EG, SA, AE, LB, JO, MA, DZ, TN, IQ, KW, QA | — | Enabled (Standard Arabic) |
| `fr` | Français | Latn / LTR | FR, CA, BE, CH, MA, DZ, TN, SN, CI | `en` | Enabled |
| `de` | Deutsch | Latn / LTR | DE, AT, CH, LU | `en` | Enabled |
| `es` | Español | Latn / LTR | ES, MX, AR, CO, CL, PE, US | `en` | Enabled |
| `pt` | Português | Latn / LTR | BR, PT, AO, MZ | `en` | Enabled |
| `it` | Italiano | Latn / LTR | IT, CH | `en` | Enabled |
| `ru` | Русский | Cyrl / LTR | RU, KZ, BY, KG | `en` | Enabled |
| `tr` | Türkçe | Latn / LTR | TR, CY | `en` | Enabled |
| `id` | Bahasa Indonesia | Latn / LTR | ID | `en` | Enabled |
| `zh` | 简体中文 | Hans / LTR | CN, SG, MY | `en` | Enabled |
| `ja` | 日本語 | Jpan / LTR | JP | `en` | Enabled |
| `ko` | 한국어 | Kore / LTR | KR | `en` | Enabled |
| `hi` | हिन्दी | Deva / LTR | IN | `en` | Enabled |
| `fa` | فارسی | Arab / RTL | IR, AF | `en` | Enabled |

## Planned catalogs (not yet enabled — pending vetted translations & font verification)

| Locale | Autonym | Script / Direction | Target markets | Shared parent fallback | Roadmap item / blocker |
| --- | --- | --- | --- | --- | --- |
| `ms` | Bahasa Melayu | Latn / LTR | SG, MY, BN | `en` | `L10N-2` — native Singapore/Malaysia review required |
| `ta` | தமிழ் | Taml / LTR | SG, IN, LK, MY | `en` | `L10N-2`/`L10N-3` — Tamil font shaping + desktop fallback glyph gap (`03-font-fallback.slint`) + native review |
| `bn` | বাংলা | Beng / LTR | IN, BD | `en` | `L10N-3` — Bengali font verification + native review |
| `mr` | मराठी | Deva / LTR | IN | `hi` | `L10N-3` — native review |
| `te` | తెలుగు | Telu / LTR | IN | `en` | `L10N-3` — Telugu font verification + native review |
| `gu` | ગુજરાતી | Gujr / LTR | IN | `en` | `L10N-3` — Gujarati font verification + native review |
| `ur` | اردو | Arab / RTL | IN, PK | `ar` | `L10N-3` — Nastaliq/Arabic RTL shaping check + native review |
| `arz-EG` | مصري | Arab / RTL | EG | `ar` | Pilot (`localization-sources.md`) — Egyptian native review |
| `apc-LB` | لبناني | Arab / RTL | LB | `ar` | Pilot (`localization-sources.md`) — Lebanese native review |

## Key deduplication rules

- `ta` serves Singapore (`ta-SG`), India (`ta-IN`), Malaysia (`ta-MY`), and Sri Lanka (`ta-LK`) from one catalog.
- `ms` serves Singapore (`ms-SG`), Malaysia (`ms-MY`), and Brunei (`ms-BN`) from one catalog.
- `ar` remains the default and fallback for all Arabic territories (`ar-EG`, `ar-LB`, `ar-SA`, `ar-AE`, etc.) and planned dialect pilots (`arz-EG`, `apc-LB`).
- Regional tags without a separate reviewed catalog resolve to their base language (e.g. `en-SG -> en`, `zh-SG -> zh`, `pt-BR -> pt`, `hi-IN -> hi`).
