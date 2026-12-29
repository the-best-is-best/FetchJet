# FetchJet 2.5 localization research and source catalog

Status: planning/reference only; checked 2026-12-29. No dictionaries imported, no translations implemented, no new runtime dependency.

## Global source catalog

| Source | Purpose | Reuse rule |
| --- | --- | --- |
| [Unicode CLDR charts](https://cldr.unicode.org/index/charts), [population-data methodology](https://cldr.unicode.org/index/requesting-additionsupdates-to-cldr-languagepopulation-data), [LDML specification](https://www.unicode.org/reports/tr35/) | Territory-to-language population estimates, display names, scripts, plural rules, RTL, numbering and fallback. Generate a compact offline country picker from a pinned release rather than hand-maintain every country. | CLDR data: Unicode license; retain relevant notices and pin the exact release. It is not a complete list of mother tongues or proof of legal official status. |
| [IANA Language Subtag Registry](https://www.iana.org/assignments/language-subtag-registry/language-subtag-registry) | Registered BCP 47 language, region, script and variant codes; canonical identifiers and aliases. | Use registered identifiers; verify before implementation. |
| [Glottolog downloads](https://glottolog.org/meta/downloads), [language/dialect search](https://glottolog.org/glottolog) | Worldwide language families, regional dialects, geography and bibliography of grammars/dictionaries. | Data CC BY 4.0, retain attribution; linked third-party publications have separate rights. Not a translation catalog. |
| [CLARIN lexica catalog](https://www.clarin.eu/resource-families/lexica) | Search downloadable scholarly lexicons and dictionaries for individual languages. | Each resource has its own license; check separately. |
| [Kaikki dictionaries](https://kaikki.org/dictionary/) | Machine-readable dictionaries extracted from Wiktionary; candidate vocabulary sources across languages. | Wiktionary-derived data carries CC BY-SA/GFDL conditions; attribution and share-alike review before reuse; reference-only until reviewed. |
| [Mozilla Pontoon](https://github.com/mozilla/pontoon) | Reference workflow for context-aware, version-controlled, community-reviewed localization; not required at runtime. | Software BSD; translation content has separate licensing. Do not copy untranslated software strings wholesale. |
| [India Census 2011 language tables](https://censusindia.gov.in/nada/index.php/catalog/42458/download/46089/C-1625062018.pdf) | 121 classified languages, 22 constitutionally scheduled; rank Indian language additions. | Reference statistical data, cite census year. |

## Arabic dialect pilots

Keep existing Arabic (standard UI) as fallback. Standard Arabic regional formatting (`ar-EG`, `ar-LB`) does not imply Egyptian/Lebanese vernacular UI. IANA identifies Egyptian Arabic as `arz`, and Levantine Arabic as `apc`; use locale-tag candidates `arz-EG` and `apc-LB` for explicitly authored colloquial translations. Review platform support and preserve the selected application locale independently of OS locale limitations. Levantine Arabic is broader than Lebanon; do not label the generic dictionary as exclusively Lebanese.

| Scope | Reference | Limitations |
| --- | --- | --- |
| Egyptian Arabic | [CLARIN Egyptian dictionary](https://www.clarin.eu/resource-families/machine-readable-dictionary-egyptian-arabic), [Kaikki Egyptian Arabic](https://kaikki.org/dictionary/Egyptian%20Arabic/index.html) | CLARIN item-specific license must be verified; Kaikki is community-derived and incomplete. |
| Lebanese Arabic | [Glottolog North Lebanese Arabic](https://glottolog.org/resource/languoid/id/nort3140), [Kaikki North Levantine Arabic](https://kaikki.org/dictionary/North%20Levantine%20Arabic/index.html) | Broader Levantine lexicon needs Lebanese-native review. |
| Cairo, Alexandria, Aswan, Beirut and other Arab cities | [NYU Abu Dhabi MADAR corpus and lexicon](https://camel.abudhabi.nyu.edu/madar-parallel-corpus/), [research paper](https://aclanthology.org/L18-1535/) | Internal research/evaluation only under published terms; no redistribution or modification rights. Link as reference; do not import or redistribute. |
| Egyptian and Lebanese commercial lexicons | [DiaLEX Egyptian](https://catalog.elda.org/en-us/repository/browse/ELRA-L0206/), [DiaLEX Lebanese](https://catalog.elda.org/en-us/repository/browse/ELRA-L0211/) | Licensed/paid resources; not approved for inclusion. |

## Implementation acceptance

- Store the country/territory-to-locale relationship separately from language resources. Display only verified and enabled translations; offer System default and All languages. Track missing variants as roadmap items instead of promising support.
- Record for each locale: code, display name/autonym, territory associations, scripts, direction, parent fallback, original source URL, version/retrieval date, license/attribution, translation progress and reviewer status.
- Maintain a small original FetchJet terminology glossary per locale for download, pause, resume, queue, retry, cancel, settings, file and network errors. Give translators UI context and keep product names, URLs, tokens, numeric placeholders and file extensions intact.
- Example (illustrative original UI copy, not reviewed): Standard Arabic: "إيقاف التنزيل مؤقتًا"; Egyptian Arabic: "وقف التحميل مؤقتًا"; Lebanese Arabic: "وقّف التنزيل مؤقتًا". Review real technical screens with fluent speakers before publishing; dictionaries alone cannot validate a product UI.
- Download only approved data during development/build; use minimal generated offline metadata and application translations at runtime. No whole dictionary or external translation API in the installer. Maintain third-party notices and keep 2.4.0 unchanged.
- Verify key completeness, placeholders, plural forms, RTL, fonts, layout, fallback, accessibility, and locale persistence on all relevant platforms.


## Additional language-specific references and acceptance cases

- [Lisaan Masry](https://www.lisaanmasry.org/info/en/home.html): Egyptian Arabic meanings, examples and grammar. Reference lookup; do not assume redistribution rights from free access.
- [Living Arabic guide](https://livingarabic.com/en/help): distinguishes Lebanese (usually Beiruti), Syrian and pan-Levantine observed usages. Reference only, all rights reserved; not an exclusive map of dialect boundaries.
- [Tamil Virtual Academy dictionaries](https://www.tamilvu.org/en/dictionaries) and [Dewan Bahasa dan Pustaka Malay dictionary/terminology](https://prpm.dbp.gov.my/Cari1?d=243192&keyword=kamus+dewan): terminology lookup; verify scope and permissions, seek Singapore-based review as well as Indian/Malaysian reviewers.
- Regression: India and Singapore Tamil selection resolves to one shared `ta` text catalog, with region-specific formatting if needed. Device locale `ar-EG` or `ar-LB` selects existing Standard Arabic unless the user explicitly chooses a reviewed dialect. Explicit `arz-EG` or `apc-LB` override falls back to Standard Arabic for missing strings; it must not advertise an incomplete pack as ready. Test manual preference survives restart on Galaxy A56 and Dell and is not overwritten by country browsing. Check mixed-direction filenames, URLs, and speeds in an RTL screen.
