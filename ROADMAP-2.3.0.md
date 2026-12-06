# FetchJet 2.3.0: work list

Written 2026-11-29 (owner's decision), after a look at Prism Download Manager (`FortoGraphy/prism-download-manager`,
Rust + Tauri, MIT; read from its README and source, the app itself was not run).
Legend: [x] done and tested as said, [ ] not done or not tested yet.

## Release plan (2026-12-03)

- An HTTP 401, 403 or 410 during a direct download now prompts to open its saved source page and arm refresh for the same task. Windows bridge passed 55/55 and Android debug Kotlin compiled. The button-only fixture can cut active responses at the 60-second deadline with `--cut-on-expiry`.
- Embedded-player controls and their option list now render in the top page and relay actions to the original frame. Firefox 161 headless verified the button is above the frame and the menu remains clickable outside it. Android phone layout and iOS still need on-device verification.

- Browser recapture adds a two-minute session for one paused or failed HTTP task. The extension sends a clicked download as a scoped handoff with the session ID. The app checks its saved resource, size, strong ETag and a real range response before updating the existing task. Unverified or cancelled captures leave the task alone. Android and iOS in-app browsers feed their download clicks into the same verifier.
- Windows corehost passed 53/53, including a same-size mismatched file, a cancelled session, and a verified link that completed the original task with the expected SHA-256. The extension simulation passed and Android debug Kotlin compiled. Android and iOS device validation remain pending.

- The owner confirmed link refresh works after updating the Edge extension. Windows testing uses the normal installed FetchJet at `%LOCALAPPDATA%\FetchJet` and bridge port 28450. The bridge's `/config` reported 2.3.0 after replacing the installed binaries. `build/fetchjet-2.3.0-recapture/run-test.cmd` opens that same app. The prior binaries are backed up under `build/fetchjet-installed-backup-20261203-224137/`.
- To repeat the button-only test, run `python desktopNative/tools/testserver/expiring.py --port 18272 --button-only --cut-on-expiry`. The 5 MiB response cuts off 60 seconds after its first request. Confirm the app prompt, then click Download again on the source page to refresh the same task.
- The owner decided Firefox needs a fresh extension release as a separate effort. Edge is the browser for current 2.3.0 testing. The local Firefox compatibility work compiled on Windows and Android (see `build/fetchjet-2.3.0-recapture/gradle-legacy-refresh.log`), with installation and end-to-end validation still outstanding.
- Next, baseline Windows 2.2.1 against 2.3.0 on the same host, files and settings. Cover small and large files, a server with a connection limit, and cold and warm host tuning. Record elapsed time, peak process memory, refused requests and final SHA-256 before tuning.

- The shared app version and iOS marketing version are 2.3.0. For a manual Windows check, the isolated launcher is `build/fetchjet-2.3.0-test/run-test.cmd`. Run `python desktopNative/tools/testserver/expiring.py` to open the local fixture on port 18271. Each 5 MiB link expires 60 seconds after its first request. A fresh link serves identical bytes, the same strong ETag, and byte ranges.

- HTTP resume now reuses saved partial bytes when the length and strong ETag match. With no strong ETag, the common HTTP engine still downloads with several connections (pieces are checked with `If-Range: Last-Modified` during the run), but a later resume starts from byte zero. Native Desktop writes the current task cache before shutdown and newly accepted tasks are saved without waiting for the progress timer.
- Manual HTTP link replacement is available from the row menu for paused or failed tasks. FetchJet probes the clipboard URL, reuses parts only when the effective resource, strong ETag, length and actual range response agree, and asks before restarting when it cannot prove a match. An invalid candidate or dismissal leaves the original task and parts intact. The original page can be opened when FetchJet has its address.
- Windows verified the 403 expiry, invalid candidate, cancellation, another origin with the same ETag, unknown length, saved range offsets and final SHA-256 for both reuse and restart. The replacement checks passed 8/8, the row menu passed 24/24 and HTTP robustness passed 18/18. Android debug Kotlin compiled. The SwiftUI menu, confirmation dialog and NSURLSession restart still need a Mac run.
- Windows corehost verified both regressions in `test_resume_integrity.py`. The same-length change without ETag or Last-Modified produced the new SHA-256, and immediate shutdown preserved the paused task and its final SHA-256. `test_robust.py` passed 18/18, `test_download.py` passed 29/29, and `test_devices.py` passed 43/43. Android debug Kotlin compiled. Killing the Windows core after 1 MiB of a 96 MiB assembly kept the task and produced the correct SHA-256 after restart without new range requests. iOS background resume on Mac is pending.

- Browser handoff: removed the independent 20-second fallback in `takeOver` and added a paired `/handoff` route on Desktop and Android. The extension keeps the request ID across background restarts. If a reply is lost, the app returns its recorded decision or closes the request before the browser resumes. The capture simulation covers late acceptance, late decline, replay, unknown outcomes, cold launch, and the older app path. Windows corehost bridge passed 45/45 and Android debug Kotlin compiled. The app keeps decisions in memory for 30 minutes. After an app restart, an unresolved browser download stays paused. Real-browser verification is pending.

- **2.2.1, publishing now (2026-12-03).** The owner is publishing the current release. New development starts with 2.3.0.
- **2.2.2, if needed.** Urgent fixes found after publication.
- **2.3.0, download reliability.** First fix duplicate browser handoffs after late or lost replies. Test partial-file integrity across interruption and server-side file changes. Then add pasted replacement links and browser recapture for an existing task. Ship tuning changes after comparable measurements. The implementation order and acceptance checks are in [the download reliability plan](ROADMAP-2.4.0.md#implementation-order). After it: [photo posts from other sites](#10-photo-posts-from-other-sites-added-2026-12-03-owner-asked).
- **2.4.0, named queues and scheduling.** See [queue scope](ROADMAP-2.4.0.md#240-queue-scope).
- **2.5.0, Hugging Face.** Start with public models, version or quantization selection, grouped downloads, and SHA-256 verification where available. Private and gated models, token setup, and mirrors can follow once prioritized. See [the Hugging Face notes below](#1-hugging-face-models).

Playback position, Android and iOS background playback, and automatic renewal from the original source are already in the 2.2.1 branch commits. Manual replacement and browser recapture are implemented in 2.3.0, with Edge recapture confirmed by the owner.

The remaining hide/unhide work needs separate interruption tests. Promote any reproduced file-loss bug to the first fix. Better player sound, remote ZIP preview, saved Grabber projects, and the other comparison ideas remain in the backlog pending prioritization. Sections below retain the original research and test notes.

The [Android and iOS in-app browser roadmap](.dev/docs/final-roadmap.md#المتصفح-الداخلي-على-android-وios) tracks the mobile browser separately from the external extension. Start with reliable download handoff, return to the same page, and link recapture once replacement works. Assign the later browser phases to release versions after testing the foundation.

## 1. Hugging Face models

Hugging Face (huggingface.co) is where AI models are published (Llama, Qwen, Mistral...). A model is a repo of
large files (often several GB, split into shards), usually in several versions (GGUF quantizations, safetensors...).
Today a user can only download them one direct link at a time.

What Prism does (so we know what "done" has to cover):
- The user types a model name (`Qwen/Qwen3-8B`), pastes its link, or searches by name.
- If the model has several versions, the user picks one (one GGUF quantization, or the weights in one format); only the
  files of that version are downloaded.
- Files go to their own "Hugging Face" queue, each one over many connections.
- Each file is checked against its SHA-256 from Hugging Face.
- Gated / private models: an access token in Settings (also reads the token saved by `hf auth login`). The token is sent
  only to Hugging Face, never to the servers the files are redirected to.
- Mirrors such as hf-mirror.com, and LM Studio's models folder as a destination.

Plan (to confirm with the owner before starting):
- [ ] Detect a Hugging Face model link / `owner/name` in the Add dialog (`DetectLinkTypeUseCase`).
- [ ] Read the model's file list from the Hugging Face API (file names, sizes, SHA-256 of LFS files). Verify the exact
  endpoints and fields against the live API before coding.
- [ ] Group the files into versions (GGUF quantizations, safetensors, other) and show a picker in the Add dialog
  (Compose, Slint, SwiftUI), reusing the existing link list / playlist pieces.
- [ ] Queue the picked files as one group (`playlistId`) in a folder named after the model, through the normal HTTP
  engine; the SHA-256 goes to the existing integrity check (`HttpIntegrity.kt`).
- [ ] Settings: Hugging Face token (stored with `Secrets`), sent only to huggingface.co (not on redirects to the CDN:
  check `RedirectCookieGuard` / `useNetworkSettings`); optional mirror host.
- [ ] New texts in the 15 languages; tests (jvmTest for the file grouping, corehost for the desktop flow).
- [ ] Release notes `release-notes/2.5.0/` (15 languages).

## 2. Everything else Prism has and FetchJet does not (owner picks later)

Listed 2026-11-29 from Prism's README, `ARCHITECTURE.md`, `crates/prism-core/src/settings.rs` and the module headers,
each one checked against our code by a search (not by running Prism). Nothing here is decided: the owner picks what
goes in. Left out on purpose: writing straight into the final file (owner: the join step does not matter) and Intel
Macs (owner's rule, no Intel Mac to test on).

Downloads and engine:
- [ ] **Change the link of a download** ("Refresh download address", like IDM): paste a new link into a paused / failed
  download; the size (and ETag) is checked, then it continues from where it stopped. We only renew links ourselves on
  403 / 410.
- [ ] **Mirrors**: several links for the same file, connections spread over them, a failing one is left out.
- [ ] **Tail race**: when nothing is left to split, a free connection downloads the same last bytes as the slow one and
  the first to finish wins. We replace the slow connection instead.
- [ ] **Remember a server's connection limit** across downloads for 24 h (we learn it per download, `HostLimits.kt`
  keeps it only in memory: check how long).
- [ ] **Adaptive request size**: bounded ranges of ~2 s each (4-16 MB), so a split rarely drops a socket and keep-alive
  is reused.
- [ ] **HTTP/2 (and an experimental HTTP/3) as an option**; we are HTTP/1.1 only.
- [ ] **NTLM login** (Windows company servers / intranets). We have Basic and Digest.
- [ ] **POST downloads**: a browser download that came from a form (method + body) is repeated as POST.
- [ ] **Batch link pattern**: `file[001-100].zip`, `[a-z]` expanded into a list of links.
- [ ] **File already exists**: a setting Ask / Rename / Overwrite (we always rename).
- [ ] **Keep the server's date** on the saved file (Last-Modified -> file time).
- [ ] **Most downloads at once, queues included** as one global number (check how ours compares).

Queues and when done:
- [ ] **Several named queues**, each with its own number of downloads at once, speed limit, order and schedule
  (weekdays, once / daily, start and stop time). We have one queue.
- [ ] **More "when done" actions**: hibernate, lock the screen, run a command, play a sound (we have exit, sleep, shut
  down), and per queue.

Archives:
- [ ] **"What's inside" a ZIP before downloading it**: the file list is read from the end of the archive with range
  requests, and the user can download single files of it without the whole archive.

Video and audio (yt-dlp):
- [ ] **SponsorBlock**: sponsor parts of YouTube videos marked as chapters or cut out.
- [ ] **Embed thumbnail, metadata and chapters** into the file.
- [ ] **File name template** (yt-dlp syntax, `%(artist,uploader)s - %(title)s`), and numbering playlist videos.
- [ ] **Preferred quality / codec / container** saved in Settings (height, codec, mp4 / mkv, audio format), and HDR / 8K
  choices.
- [ ] **Cookies from the browser** for yt-dlp (`--cookies-from-browser`) as a setting.
- [ ] **Video button only for videos longer than N seconds** (hides it on short previews / ads).

Tools for finished files:
- [ ] **Convert** a finished file to another format (video and audio; stream copy when it already fits). We convert audio
  only in the Add dialog.
- [ ] **Make smaller to fit a size** (Discord, e-mail, WhatsApp or a custom size): video bitrate and resolution from the
  size and length, two-pass H.264; audio bitrate; pictures as JPEG / WebP. We have Compress audio only.
- [ ] **Zip finished files** from the list.

Browser capture:
- [ ] **Capture rules in Settings**: file types and MIME types to take, sites never to take, minimum size, and a key
  (Alt / Ctrl / Shift) held on click to let the browser keep the download.
- [ ] **Download all images / all videos of a page** as separate choices next to "all links".

Look and windows:
- [ ] **Completion sounds** (several to pick, custom file, volume; done / failed / queue done).
- [ ] **Mini window** that stays out of the way, and a **drop zone** to drop links on.
- [ ] **Per-download window** with live connection bars and a speed graph.
- [ ] **Completion dialog** (open / show in folder / verify).
- [ ] **Accent colours** (six), row density, choose which columns show.
- [ ] **Custom categories** with own file types and save folder (we have the fixed kinds).

Other:
- [ ] **Hugging Face** (item 1).
- [ ] **Export / import all settings** as one file.
- [ ] **Linux .rpm (Fedora / openSUSE) and AppImage** builds; we ship .deb and the portable folder.
- [ ] **Live web demo** of the app on the download page.

## 3. Why Prism's files are smaller

Release files compared 2026-11-29 (Prism 1.2.10, FetchJet 2.2.0, from the GitHub releases):

| File | Prism | FetchJet |
|---|---|---|
| Windows setup.exe | 12 MB | 27 MB |
| Windows .msi | 17 MB | 27 MB |
| Windows portable .zip | 16 MB | 34 MB |
| macOS .dmg (arm64) | 17 MB | 38 MB |
| Linux .deb | 19 MB | 26 MB |

Our Windows app unpacked (`desktopNative/build-release/Release`): `fjcore.dll` 29.9 MB (Kotlin/Native: all the shared
logic, ktor, kotlinx, 15 languages), `slint_cpp.dll` 26.7 MB (the prebuilt Slint SDK), `fjtorrent.dll` 9.4 MB
(libtorrent + boost + OpenSSL), `FetchJet.exe` 8.2 MB.

Why Prism is smaller:
- Its UI is a web page shown by the system's WebView (WebView2 on Windows, WKWebView on macOS, WebKitGTK on Linux), which
  is not in its files. We ship our own UI toolkit (Slint, 26.7 MB). The price on their side: a WebView takes more RAM
  when running.
- One Rust binary with only the code it uses; their torrent engine (librqbit) is pure Rust inside that binary.
- yt-dlp and ffmpeg are downloaded on first start, as ours are on desktop.

Things to look at to make ours smaller (not measured yet):
- [ ] Build Slint from source with only the features we use (one renderer, one window backend) instead of the prebuilt
  SDK; check what the prebuilt `slint_cpp.dll` contains first.
- [ ] Look at what takes the space in `fjcore.dll` (Kotlin/Native release, unused dependencies, the translation tables).
- [ ] `fjtorrent.dll`: build libtorrent / OpenSSL with size options and strip it.

## 4. Better sound in the media player [ ]

Owner's request 2026-11-30: make a recording with bad sound easy to understand (hear well what is being said).
The owner will send a sample file with the problem; it has not been looked at yet, so check every feature below on it.

Today (read from the code):
- Desktop (libmpv): volume up to 200% (`volume-max` in `player_mpv.cpp`), no audio filter.
- Android (Media3) and iOS (AVPlayer): the device volume only, no audio processing.
- The desktop player library: a text search inside the Windows `libmpv-2.dll` found `dynaudnorm`, `loudnorm`,
  `equalizer`, `highpass`, `lowpass`, `volume` and `pan`, and did not find `afftdn`, `arnndn`, `anlmdn`,
  `speechnorm` or `acompressor`. No filter has been run in it yet; macOS and Linux libraries not checked.

Features:
- [ ] **Clear speech**: cut the low hum and the high hiss and lift the speech frequencies (high-pass, low-pass,
  equalizer).
- [ ] **Even volume**: raise quiet speech without making the loud parts hurt (`dynaudnorm` / `loudnorm`).
- [ ] **One side only**: play the good channel on both ears when one side is broken or weaker (`pan`).
- [ ] **Noise removal** (fan, street, hiss): needs a new `fetchjet-tools` player library build with one more filter.
- [ ] **AI noise removal** (RNNoise, `arnndn`): the new library build plus a model file (check its licence and size).
- [ ] **Save a cleaned copy** of the file with ffmpeg, to play anywhere.
- [ ] **Volume above 100% on Android and iOS.**
- [ ] All of the above on Android and iOS: separate work on each (the desktop filters do not carry over).

Limits to keep in mind: badly broken or clipped sound and people talking over each other can get better, but lost
words do not come back, and strong noise removal can eat parts of the speech.

Before coding: test the filters on the owner's sample with ffmpeg and let him listen to the results.

## 5. Continue each video / audio where it stopped (moved to 2.2.1) [ ]

Owner's request 2026-11-30; the same day the owner moved it into 2.2.1: it must continue from the same place after the
user stops, closes the app, or the system closes it. Today `PlayerProgress.kt` saves only which file was last played in a group; a search
found no saved position.

- [ ] Save the last position of every video and audio file by itself (shared code), and open it from there next time
  on Android, iOS and desktop.
- [ ] A file that ended, or nearly ended, starts from the beginning (proposed).
- [ ] Hidden files: their position must not be written to a plain file (proposed).

## 6. "Play in background" button in the player [ ]

Android and iOS implementation moved to 2.2.1. The original proposal follows.

Owner's request 2026-11-30.

Today: Android pauses the player on `ON_STOP`. iOS: no `UIBackgroundModes` was found in the app's `Info.plist`.
Desktop: not checked (what happens when the window is minimised or closed).

- [ ] A button in the player. On: the audio or video keeps playing when the user leaves the app or locks the screen (a
  video is only heard). Off: playback stops on leaving. The last choice is remembered.
- [ ] Android: a media playback service with a notification and lock screen controls (play, pause, previous, next).
- [ ] iOS: the background audio mode and lock screen controls; test on the Mac.
- [ ] Desktop: check what it does today first.
- [ ] Hidden files always stop on leaving, so their names do not show in a notification (proposed).

## 7. Hide / unhide in the background, safe if the app is closed [ ]

Owner's request 2026-11-30: hide and unhide keep working in the background, and a file is never damaged or lost if the
app is closed in the middle, by the system or by the user.

Today (read from `HiddenStore.kt`, `HiddenMedia.kt`, `HiddenCrypt.kt`, `HiddenFiles.kt`, `QueueHidden.kt`; no kill
test has been run):
- Encrypting hide: writes a temporary copy, checks its length and last chunk, saves the key, renames the copy and only
  then deletes the original.
- Unhide: decrypts into a `.fjpart` file and renames it when done.
- At start the app tries again to hide tasks marked hidden whose files are still in the old place.

Gaps seen in the code (to confirm with tests):
- "Unhide all" clears the hidden mark only at the end of the whole batch, so a close in the middle may hide the already
  finished files again at the next start.
- A close in the last steps of an unhide may leave the task pointing at the wrong file (when it was saved under a new
  name), or give two copies.
- No cleanup was found for temporary files left by a close; a copy to another disk (a file that is not encrypted) may
  leave a partial file.
- Nothing in the hide code was found that keeps it running after the user leaves the app.

Plan:
- [ ] A journal per operation, written before it starts and updated at each step; at start the app finishes it or rolls
  it back.
- [ ] Delete the source last, only after the whole new copy is checked and its place is saved.
- [ ] Remove leftover temporary and partial files at start.
- [ ] Android: a foreground service with a progress notification.
- [ ] iOS: background task time (limited by the system); an unfinished operation continues at the next open.
- [ ] Desktop: keeps running with the window closed; quitting while it works warns the user (check today's behaviour).
- [ ] Tests that kill the app at every step and check the file is whole.

## 8. Engine gaps found by comparing with XDM and Ghost Downloader [ ]

Written 2026-12-01 (owner's request), after reading `subhra74/xdm` (XDM 9, a Kotlin rewrite, GPL-3.0 with additional
terms in its file headers: take ideas, not code). Read from its HTTP downloader, retry policy and browser bridge, with
a quick look at other parts; ours from the code too. Neither app was run for this and no speed was compared. Reproduce
each point with a local test server before changing the engine.

In the order proposed:
- [ ] **Renew a dead link in the middle of a plain HTTP download.** `fromOriginalLink` (`HttpChunkSource.kt`) has one
  caller, at the start (`HttpChunkDownloader.kt`). In `HttpChunkWorkers.kt` a 403 / 410 on a piece is retried with a
  delay, and the download fails after `STALL_FAIL_MS` without data. The 403 / 410 renewal in `PieceDownloader.kt` is
  the media engine's (this corrects the "we only renew links ourselves" wording in item 2). XDM asks the source link
  again while downloading, checks size and Last-Modified, and does so again only after progress since the last time,
  with a minimum gap (`LinkRefresher.kt`). Related: "Change the link of a download" in item 2.
- [ ] **`Retry-After` and a 403 while other connections work.** No code reading `Retry-After` was found in our
  `commonMain`; only 429 / 503 lower the connection cap. XDM waits as long as the server asks (capped), and treats a
  refusal while other connections receive data as a connection limit.
- [ ] **Sync to disk now and then.** `PartWriter` writes through the file handle and no sync to disk was seen; a resume
  takes the part file's length as downloaded. XDM syncs every 30 s and saves only synced progress. The risk (a power
  cut leaving a part with the right length and wrong bytes) is theoretical, not tested.
- [ ] **Tail race** (item 2): XDM fetches the rest of a small last piece on a second connection into memory and keeps
  the first one; the first to finish wins. It also splits down to 256 KB; our split needs 2 MB left in a piece.
- [ ] **NTLM login** (item 2): XDM has it for servers and proxies.

Seen, not proposed now:
- XDM writes straight into the final file; our join step needs at least twice the file's size on disk while it runs
  (already left out in item 2, owner's decision).
- XDM muxes HLS / DASH without ffmpeg, and fills the part file in steps on FAT32 / exFAT so the first writes do not
  stall.

### Added from Ghost Downloader 3 (2026-12-01)

Read from `XiaoYouChR/Ghost-Downloader-3` (Python + Qt, GPL-3.0): its HTTP task, file writer, client setup and parts of
its browser bridge, RPC and updater. It was not run.

- [ ] **Check `Content-Range` on every piece. Do this first, before the XDM points above.** `downloadPiece`
  (`HttpChunkWorkers.kt`) accepts any 206; no check of the returned start and end was found (`Content-Range` is read
  only by the probes there). A server or proxy that answers with another range could damage the file unnoticed unless
  there is a checksum. Not reproduced yet: make a test server that answers 206 with a wrong range. Ghost checks the
  unit, start, end and total (`matchRange`).
- [ ] **Change the link of a download** (same as item 2): Ghost keeps the progress when the new link supports ranges and
  has the same size. It does not renew a dead link by itself: a 403 / 404 / 410 fails the task at once.
- [ ] **A refused extra connection:** each of Ghost's requests runs to the end of the file, so when a new connection is
  refused before any data, the connection on its left continues into that range without a new request.

Looked at, owner decides later (not proposed now):
- A real browser's TLS fingerprint on plain downloads (the `wreq` library); we have impersonation only through yt-dlp.
- Updates that download only the difference (hdiff patches).
- eD2k, recording live M3U8 on Android, Bilibili with subtitles and danmaku, an `aria2`-compatible RPC.

## 9. TikTok on every platform, and what Ezoo 1.0.13 / 1.0.14 brought [ ]

Written 2026-12-02 (owner's request: "TikTok does not work at all: links, posts, nothing"). Ezoo read from its source
(`AhmedEzo686/ezoo-download`, commits after `v1.0.12`, cloned to a scratch folder; the app was not run). Ours from the
code, plus one yt-dlp run on this PC. Nothing changed in the code yet.

### 9a. TikTok: causes found (verify each with a real link before changing code)

Fixed 2026-12-02 (not committed):
- [x] **Format cookies passed to our own engine** (`DirectMediaResolver.cookieHeader`, commonMain, every platform; HLS
  links left as before). Proven first: the TikTok video link answers 403 without `tt_chain_token` and 206 with it. A56:
  the log said `own engine failed, using yt-dlp: HTTP 403` before; after, the video downloaded with no fallback (18.7 s,
  h264 + aac). jvmTest `DirectMediaCookiesTest`.
- [x] **DNS failure of curl_cffi on the native desktop** (`MediaStreamExtractorPlatform.nativeDesktop.kt`): when yt-dlp
  fails with `curl: (6) Could not resolve host` and no proxy is set, it is run again through a local proxy that resolves
  with the system, and later runs use it until the app closes. The failure is intermittent on this PC; seen in the
  desktop core (third try): error, retry, qualities, download completed with our own engine. The old JVM desktop is not
  changed. A56: no DNS failure seen there.
- Some TikTok videos answer "Your IP address is blocked from accessing this post" from Egypt (2 of 4 tried); that is
  TikTok's answer to yt-dlp, not changed.
- Not run: macOS, Linux, iOS (the cookie fix is shared code; iOS needs a Mac).
- [x] **TikTok photo posts** (`TikTokPhotos.kt`): our yt-dlp plugin `fetchjet:tiktokphoto` (written next to the EJS
  plugin on Android / iOS; the native desktop passes `--plugin-dirs <settings>/yt-dlp-plugins`) reads the pictures and
  the music; the Add dialog shows them as a list of files (the browser playlist view, no new screen), "Download N files",
  grouped in a folder named after the post. The music is `.m4a` or `.mp3` by what the server says (HEAD). `vm.` / `vt.`
  / `/t/` links are followed first to see if they are a photo post. Desktop core: 6 files (5 JPG + m4a) completed. A56:
  the same post, 6 files in its folder (before the header text change). jvmTest `TikTokPhotosTest`; all JVM tests pass.
  A56, after the second hang fix: the header "Photo post · 8 files · 8 selected" showed about 8 s after the link.
  Not run: a real `vm.tiktok.com` link to a photo post, iOS (needs a Mac: `AddSections.swift` button text, the plugin through iOS's default plugin folder), macOS,
  Linux, the browser extension on a photo post. It uses yt-dlp's private `_extract_web_data_and_status`.
- [x] **A direct link with a non-Latin name was saved as `%E6%B5%8B...`**: the Add dialog and the HTTP engine took
  the last part of the link as it is. Both now use `urlFileName` (`HttpChunkFileNames.kt`: percent-decoded, kept as it
  was when the bytes are not UTF-8). jvmTest `UrlFileNameTest`; all JVM tests pass. A56: a 150-character Chinese name
  saved as 80 characters + `.bin` (244 bytes). Not run: desktop, iOS, a duplicate `(1)` of such a long name (it may
  pass 255 bytes together with the temp suffix).
- [x] **The list now scrolls to a download that was just added** (before: always to row 0, so a finished one stayed
  below the paused rows). `revealTaskId` in the UI state; Compose scrolls to its row (or the folder / playlist row
  holding it, opening a collapsed section), the native desktop reveals it through the keyboard focus (the row is
  highlighted; made visible, not necessarily first), SwiftUI `scrollTo`. Browser batches reveal their first file. The
  sort order is unchanged. A56 (folder page, list scrolled down): the new file was the first row. Desktop core compiles,
  Android builds, JVM tests pass. Not run: the desktop window, iOS (needs a Mac: `TaskListScreen.swift`), the list
  without folder grouping, a collapsed section, a browser batch.
- [x] **TikTok Lite share text** (`https://vm.tiktok.com/... This post is shared via TikTok Lite. Download TikTok Lite
  ... https://www.tiktok.com/tiktoklite`): pasted, the advert counted as a second link and the Add dialog showed a link
  list. `extractLinks` drops that advert when another link is there. Sharing it into the app already took the first link
  (A56, downloaded). Desktop core: the pasted text became the short link, 3 qualities, download completed with our own
  engine. jvmTest `ExtractLinksTest`. A56, Paste button: the box got only the short link, 3 qualities listed.

- [ ] **DNS inside yt-dlp's curl_cffi (seen on this PC).** `yt-dlp-dir/yt-dlp.exe` 2026.11.23 `-j` on a public TikTok
  video failed in 15 s: `curl: (6) Could not resolve host: www.tiktok.com (Could not contact DNS servers)`. TikTok's
  extractor asks for impersonation (`impersonate=True` on the page request, yt-dlp `tiktok.py`), so the page goes
  through curl_cffi, whose resolver (c-ares) reads the adapters' DNS list itself. Here the Wi-Fi adapter has an IPv6 DNS
  `2001:4860:4860::8888` that does not answer (`nslookup` fails on it too), while Windows' own resolver works
  (`curl https://www.tiktok.com/` 200). Sites that do not impersonate (YouTube) work; TikTok and other impersonating
  sites fail. Users with a dead IPv6 DNS hit the same. Not yet proven that c-ares picks that server (my reading of the
  error). Android too: our APK ships curl_cffi (6.8 MB inside `libpythonslim.zip.so`), and c-ares on Android 8+ cannot
  read the phone's DNS servers unless it is initialised through JNI (`ares_library_init_android`), so the same "Could
  not contact DNS servers" is likely there for every impersonating site: check the A56 log on a TikTok inspect. To decide: retry the inspect once without impersonation on a curl_cffi DNS error, or give yt-dlp an address we
  resolved (the native app has its own DNS since 1.5.0 item 3). After that, test the same link again for the next
  problem.
- [ ] **Format cookies not passed to our own engine (code read, not proven).** `DirectMediaResolver.kt` keeps only each
  format's `http_headers`; yt-dlp also gives a `cookies` field per format (TikTok's video CDN wants the `tt_chain_token`
  cookie set while the page was read). Without it our piece download likely gets 403 and the task falls back to yt-dlp
  or fails. Check: `-j` on a TikTok link, then `Range: bytes=0-1023` on the format URL with and without that cookie. If
  proven: pass `cookies` to the piece downloader (commonMain, all platforms, every site, not only TikTok).
- [x] **Photo posts (pictures + music): were not supported** (done, above). yt-dlp has no reader for them (no
  `imagePost` in `tiktok.py`). Ezoo (Android only) does it in Python (`android/app/src/main/python/ezoo_video.py:31-72`):
  follows a short link (`vm.` / `vt.` / `tiktok.com/t/`), and when it lands on `/@user/photo/<id>` calls yt-dlp's own
  `TikTokIE._extract_web_data_and_status` on `/@user/video/<id>`, then takes `imagePost.images[].imageURL.urlList[0]`
  and `music.playUrl`. Its Add dialog offers "All photos (N)" (one download per picture, `title_1.jpg`...) or "Music
  only" (`.mp3`), with `Referer: https://www.tiktok.com/` (`AddSheet.kt:203-223`). Ours would be the same small reader
  as a yt-dlp plugin in our plugin folder (the `EjsCachePlugin.kt` way, loaded on desktop, Android and iOS), a choice in
  the Add dialog (Compose, Slint, SwiftUI) and the pictures queued as one group (`playlistId`). It uses a private yt-dlp
  function, so a yt-dlp update can break it: add a test link to the tests.
- [ ] **Links from the TikTok app.** Short links are already followed (`MediaStreamDownloader.kt:483`). Check on the A56
  (debug build): TikTok Share -> Copy link, paste; and Share -> FetchJet. The shared text may carry words around the link
  (`OnUrlChanged` keeps a single link). Also a `/photo/` link from the app.
- [ ] Extension: `content.js:793` already matches `/@user/(video|photo)/`; check the page button on a photo post once
  the app supports it.

### 9b. Ezoo 1.0.13 (2026-11-26) and 1.0.14 (2026-12-02, Android only)

1.0.13 (Windows): a separate Windows 7 / 8 / 8.1 32-bit setup with its own `version-legacy.json` (offers Microsoft's
KB2999226 runtime when a video needs it, rustls instead of the system TLS there, no dark menus before Windows 10 1809);
the clipboard read through a Windows clipboard listener instead of a look every second; Firefox 115 ESR asks for "all
sites" with a badge. The first Android APK is on the 1.0.13 release; 1.0.14 is Android only (Windows files unchanged).

Their Android app in short:
- Kotlin + Compose UI over the whole Rust desktop engine through JNI (`libezoo.so`); the list is polled as JSON every
  500 ms.
- yt-dlp in Chaquopy Python 3.11 (the newest that runs on 32-bit phones), updated only with a new APK, and no JS runtime
  for YouTube (only the `yt-dlp-ejs` scripts). Ours is ahead here: yt-dlp updated at start, QuickJS.
- Their own small ffmpeg 8 (LGPL, http only) as `libffmpeg.so` in `jniLibs` with legacy packaging, run as a process
  (the same trick as ours). Video and audio fetched by the multi-connection engine, merged by ffmpeg (as ours). "Download
  a part" through a local range proxy (ours: `MediaClipCut.kt` / `ClipTime.kt`).
- Torrents: librqbit (magnet, and .torrent through SAF).
- Foreground service `dataSync`, a wake lock with a 10 min timeout renewed every second, the service restarted at app
  start when downloads were running. No battery exemption, no Wi-Fi lock, no boot receiver.
- Files written straight to `Download/Ezoo/<kind>`; a folder outside Download / Documents asks for All files access.
- One universal APK (arm64 + armeabi-v7a), minSdk 24, no R8. Self-update through `PackageInstaller` with no tap after
  the first (API 31+), Ed25519-signed `version-android.json`, every 6 h, cannot be turned off.
- Android problems they solved: no system TLS for native code (rustls), no exec of downloaded binaries (ffmpeg as a
  `.so`), 32-bit phones (Python 3.11), 16 connections on a phone, a refused foreground service start (caught, ignored).

### 9c. What their Android app has and ours does not (owner picks)

- [x] **TikTok photo posts** (9a).
- [ ] **A full in-app browser.** Ours (`InAppBrowser.android.kt`, ~380 lines) is one page with a media finder. Theirs:
  tabs, private tabs on a separate WebView profile, history, bookmarks, a start page with site shortcuts, find in page,
  text size, phone / computer view remembered per site (user agent and client hints rewritten, viewport 1024 in
  computer view), WebView traces removed (`; wv`, `X-Requested-With`, the WebView brand in client hints) so sites see
  Chrome, real popup windows for sign-ins and a "popup blocked" notice for the rest, the download button shown only when
  the page has a video or files.
- [ ] **Ad blocking in that browser** (Brave's adblock-rust with EasyList / uBO / AdGuard / Liste AR, typed empty answers
  for blocked requests, cosmetic filters at page start). Do not copy their loading of uBO scripts from jsDelivr at run
  time (supply-chain risk).
- [ ] **"Open in the phone's browser inside the app"**: a Custom Tab with a download button that sends the current page
  back to the app (`ChromeTab.kt`).
- [ ] **Share over the other app + a floating progress bubble**: sharing a link opens a small Add dialog on top of
  TikTok / YouTube (own activity, `taskAffinity=""`), then a draggable round progress icon (overlay window, drop on ✕ to
  close, tap opens the file). Ours: the "Link received" notification or the app comes forward.
- [ ] **Wi-Fi only** switch on the main screen (pauses on mobile data, resumes on Wi-Fi). Not found in ours.
- [ ] Clip UI details: the timeline kept left-to-right in Arabic, typed times accept Arabic digits, the estimated size of
  the part.
- Not proposed: donation prompts, an update check that cannot be turned off, emoji icons, "Remove with file" with no
  confirmation.

### 9d. Why their APK is smaller (45.7 MB for two ABIs; ours 2.2.0 arm64 alone 68.3 MB)

Measured on our local release APK (`androidApp-arm64-v8a-release.apk`, built 2026-11-27, 75.5 MB); theirs from its
build files (their APK was not downloaded).
- [ ] **Native libraries stored uncompressed: 52.5 MB.** Ours keep `.so` files stored (page-aligned, the default);
  theirs use `useLegacyPackaging = true`, so the `.so` files are compressed in the APK (smaller download, bigger after
  install). Deflated, ours would be: libtorrent4j 15.8 -> 6.4 MB, ffmpeg + ffprobe 12.8 -> 6.6 MB. The Python zip does
  not shrink (already a zip).
- [ ] **libtorrent4j 15.8 MB** vs librqbit compiled into their one Rust library.
- ffmpeg: ours was already built with `--disable-everything` (`fetchjet-tools/ffmpeg-android`), and since build 3 it
  keeps one copy of the libraries (below). Theirs has no ffprobe.
- [ ] **Python 21.7 MB**: Python 3.14 stdlib 14.7 MB with curl_cffi 6.8 MB and Cryptodome 1.5 MB, plus OpenSSL 2.8 MB;
  theirs is Chaquopy 3.11 with no curl_cffi. curl_cffi is what lets impersonating sites work (and see 9a: it may be what
  breaks TikTok on Android); dropping it is a trade, not a free win. 1019 `.py` files and no `.pyc`: check whether
  shipping `.pyc` only (or a smaller stdlib) is worth it.
- All our `.so` files are already stripped (no `.symtab`, no `.debug_*`): nothing to win there.
- Installed size, measured on the A56 (2026-12-02): Ezoo 1.0.13 = APK 45.7 MB + extracted arm64 libs 26.9 MB (~73 MB,
  its private data not readable). FetchJet 2.2.1 = APK 68.3 MB + data 74 MB (the debug build shows where it goes:
  Python unpacked 64 MB, of which `lib/python3.14` 48 MB: `site-packages` 32 MB, curl_cffi alone 20 MB, Cryptodome
  4.4 MB). curl_cffi is the biggest single item on the phone; Ezoo has none. Check: curl_cffi's size on disk (one big
  `.so`?), shipping it only compressed, or Python from the zip without unpacking `.py` files.

Done 2026-12-02 (ffmpeg build 3 and the hang fix, not committed in FetchJet yet):
- [x] **One copy of the ffmpeg libraries.** `fetchjet-tools` `9a6225a` + `90dc81a` on `main`, release
  `ffmpeg-android-7.1.1-3`, pinned in `tools-pins/ffmpeg-android.txt`; `androidApp/build.gradle.kts` copies every
  `lib*.so` of the zip. arm64: ffmpeg parts 12.8 -> 7.26 MB; local release arm64 APK 63.1 MB (2.2.0 release 68.3).
  Also added: `framemd5` and `eac3` muxers (both were missing), and `VideoCut.kt` falls back to the built-in `vorbis`
  encoder for `.ogg` cuts (`libvorbis` is not built). `ffmpeg-android/check-device.sh` runs 40 ffmpeg / ffprobe
  commands on a phone: build 3 40 / 40 on the A56. In the debug app on the A56: YouTube merge (h264 + aac), "Only the
  clip" with an embedded English subtitle (8.01 s, mov_text), audio converted to MP3.
- [x] **Android hang: a tool that ends with `exit()` never finished** (there since 1.5.0, not from the new ffmpeg).
  Seen: MP3 download stuck on "Resolving streams…" for minutes, a `qjs` child waiting forever. Its stack:
  `qjs main -> exit -> __cxa_finalize -> libEGL egl_cache_t::terminate -> pthread_cond_wait` (the forked child runs the
  app's own exit handlers). Fix in `fjexec.c`: after loading the tool, its `exit` relocation points to `fj_exit`
  (`_exit`). A second hang the same day (photo post inspect, python child asleep 5 min): `fj_exit` itself ran
  `fflush(NULL)` and blocked on a `FILE` lock copied by `fork` from another thread; it now flushes only `stdout` /
  `stderr`, and only if their lock is free. A test that holds such a lock: old launcher hung, new one returned the exit
  code (A56). Checked with a small program whose exit handler blocks: old launcher hung, new one returned the
  tool's exit code. In the app: MP3 in 13 s, 5 inspections 17-18 s each, no leftover process. 32-bit (REL tables) not
  run: the A56 is 64-bit only. Release note for the next version.
- Stale generated assets in `androidUi/build` put 16 old font files (~7.4 MB) into local APKs; deleted. The fonts are
  in the APK once (17 files, 7.2 MB).

Without compressing anything (owner's question, 2026-12-02), in the order proposed; measure each on a release build:
- [x] **A smaller ffmpeg: already done.** Built in `fetchjet-tools/ffmpeg-android/build.sh` (submodule
  `tools/fetchjet-tools`, release `ffmpeg-android-7.1.1-1`, pinned in `tools-pins/ffmpeg-android.txt`, fetched by the
  `fetchFfmpeg` task) with `--disable-everything`, `--enable-small`, `-Os`, `--gc-sections`, only the listed components
  (`config.sh`), ffprobe without network. Same idea as Ezoo's script. The one-copy point above is the size left there.
- [ ] **CJK fonts on demand (~5 MB).** SC / JP / KR are 12 of the 16 font files and only used when the app is in
  Chinese / Japanese / Korean. Fetch them through Android downloadable fonts (Google Fonts provider, Noto Sans SC / JP /
  KR) or download them once on choosing that language; the system font until then. Or keep Regular + Bold only.
- [ ] **Unused Python parts (~2-4 MB, to measure).** No browser-cookie reading on Android, so `sqlite3` (and
  `libsqlite3.so` 1.2 MB) may go; `ncurses` / `readline` / `gdbm` / `tkinter` / `lib2to3` / `ensurepip` / `pydoc_data` /
  tests. Check yt-dlp imports before removing (a missing module fails only on the site that needs it).
- Not possible without our own build: libtorrent4j (.text 10 MB, the whole libtorrent + JNI).
- Their size drivers: Python for two ABIs, `libezoo.so` (engine + librqbit + rustls + adblock) x2, their small ffmpeg x2,
  no R8 (ours has R8 and resource shrinking on).

### 9e. Second, full comparison (2026-12-03): everything not listed above

Made by reading both code bases (Ezoo 1.0.13 / 1.0.14); nothing of theirs was run and nothing here is checked on a
device unless it says so. "Missing" = no match in our code by search. A row may overlap another. Not proposed on
purpose: donation prompts, an update check that cannot be turned off, and the things listed under "do not copy".
Evidence is `file:line` in our tree at the time (lines move).

Do not copy from them: uBlock scripts loaded from jsDelivr at run time with trusted permission; unsigned filter
lists; page cookies sent to a third-party media host; tabs that are all lost on rotation or a theme change; their
weak popup blocking; the user-agent disguise without thinking about site rules.

Confirmed on the A56 (FetchJet Debug, 2026-12-03):

- [ ] **System Back closes the whole in-app browser** instead of going back a page: from the second page Back landed on
  the Downloads list. `BackHandler` sits outside the `Dialog` (`InAppBrowser.android.kt:241-247`), so the dialog's
  `onDismissRequest = onClose` takes Back. **Owner: leave it for the browser rework** (the browser may be replaced).
- [x] **A shared `.torrent` file was not accepted** (`SEND` was `text/plain` only). Added the type and read the shared
  `content://` file like "Open with". A56: the app is offered, and a shared test torrent opened in the Add dialog with
  its file listed. Not run: sharing from another app's share sheet by hand; an app that shares a torrent as
  `application/octet-stream` is still not offered.

Seen in our code while comparing (check on a device before calling it a bug): the
WebView is not paused in the background; `LoginBridge` has no token while `MediaBridge` has one; Ctrl+click on a
file link seems to be taken by the extension; the dragged page-button position is saved from private windows too.
Item 8 above still lists the Content-Range check and Retry-After as open; the current code seems to have both.

#### 9e-B. In-app browser and ad blocking (Android): 66 missing, 13 partial

**Entry points and place in the app**

- [ ] `B-A1` (partial) Browser as a main bottom tab: One of the app's bottom tabs (MainActivity.kt:191-193, 340-361). Ours: a row under More / Settings opens a full-screen dialog [MorePage.kt:120-125; SettingsContent.kt:167; App.kt:1048-1053].
- [ ] `B-A2` (missing) Browser stays alive while the user visits other app pages: Tabs object kept; pages paused on leaving, resumed on return (MainActivity.kt:226-233). Ours: closing the dialog destroys the WebView [IAB onRelease; BrowserRequests.kt:6-18].
- [ ] `B-A4` (missing) History opened from Settings jumps into the browser: MainActivity.kt:271-275. Ours: no history [grep: no history in androidUi browser code].
- [ ] `B-A5` (missing) Add dialog opens over the browser and the browser stays: MainActivity.kt:327-334. Ours: `send()` dispatches and calls `onClose()`, the page, scroll and back stack are lost after every download [IAB `send()` (about :226-239)].
- [ ] `B-A6` (missing) "Open in browser" from the Add dialog for a web page link: When yt-dlp finds nothing and the link is a web page: button "Open in browser" (AddSheet.kt:140-164, 326-334) [`BrowserRequests.open` is called only from SettingsContent.kt:167 and androidApp MainActivity.kt:211].
- [ ] `B-A7` (missing) "Open in browser" from the small dialog over another app: QuickActivity.kt:47-50. Ours: no such dialog [see section J].
- [ ] `B-A8` (missing) Settings cards for the browser: Ad blocking with blocked count (MainActivity.kt:719-721), history with count (752-754), "computer view by default" switch (755-761), floating icon switch (749, 994-1023). Ours: only the "Browser" row [MorePage.kt:120-125].
- [ ] `B-A9` (partial) System Back inside the browser: Back closes find first, then goes back in page history, also from the start page (BrowserScreen.kt:99-100; Browser.kt:170-197). Ours: suspected bug: `BackHandler` is declared outside the `Dialog` while `onDismissRequest = onClose`, so system Back probably closes the whole browser instead of going back (code read, NOT verified on a device) [IAB `BackHandler` + `Dialog` (about :241-249)].

**Browser chrome: address bar, toolbar, menu**

- [ ] `B-B3` (missing) Lock icon for https: BrowserScreen.kt:172-212 [no indicator in IAB].
- [ ] `B-B4` (missing) Scheme and trailing slash hidden unless editing: BrowserScreen.kt:172-212. Ours: full URL shown [IAB onPageStarted sets raw url].
- [ ] `B-B5` (missing) Private marker in the address bar: BrowserScreen.kt:172-212 [no private mode].
- [ ] `B-B8` (partial) Back button: Bottom bar, mirrored in RTL (BrowserScreen.kt:286-306). Ours: top row; RTL mirroring of the drawn arrows not handled in the Canvas code (code read, not run) [IAB drawGlyph BACK/FORWARD].
- [ ] `B-B11` (missing) Home button: Bottom bar -> start page (BrowserScreen.kt:286-306) [none].
- [ ] `B-B13` (missing) Menu button, bottom-sheet menu with a grid: BrowserScreen.kt:286-306, 341-463. Ours: no menu at all [none].
- [ ] `B-B18` (missing) Menu: copy page link (with toast): same. Ours: only by selecting the address text [no clipboard call in IAB].
- [ ] `B-B19` (missing) Menu: share page: same [no ACTION_SEND in IAB].
- [ ] `B-B27` (missing) Menu: open in another browser: BrowserScreen.kt:452 [none].

**Tabs and private browsing**

- [ ] `B-C3` (missing) Ordinary / private filter chips with counts: BrowserScreen.kt:504-589 [none].
- [ ] `B-C4` (missing) Close one tab: picks the neighbour of the same kind: Tabs.kt:62-74 [none].
- [ ] `B-C5` (missing) Close all (keeps one ordinary tab) and close private tabs: Tabs.kt:77-85; BrowserScreen.kt:504-589 [none].
- [ ] `B-C6` (missing) Popups and new tabs from a private tab stay private: Tabs.kt:32-36 [none].
- [ ] `B-C8` (missing) Private data wiped when the last private tab closes and at app start (cookies, storage, profile deleted): Tabs.kt:29, 62-74, 88-102 [none].
- [ ] `B-C9` (missing) Private pages: no history, LOAD_NO_CACHE when there is no separate profile: Browser.kt:132, 490-496 [none].
- [ ] `B-C10` (missing) Private start page: explanation bullets, warning when cookies are shared (old WebView), search box, open private tab count and close: BrowserScreen.kt:675-728 [none].
- [ ] `B-C11` (missing) Zoom / pause / resume / destroy applied to all tabs: Tabs.kt:108-125; Browser.kt:277-287, 654-661. Ours: single view [none].
- [ ] `B-C12` (missing) Pause web pages (and their media) when leaving the browser page (only on app-page switch, not on activity background): MainActivity.kt:233; Browser.kt:277-287. Ours: no onPause / onResume for the WebView, a video may keep playing when the app goes to the background (code read, not run) [IAB has no lifecycle observer].

**History, bookmarks, start page, shortcuts**

- [ ] `B-D2` (missing) De-duplication: same as the top entry, or same URL within a day: Web.kt:91-103 [none].
- [ ] `B-D3` (missing) Title filled in when it arrives late: Web.kt:106-113; Browser.kt:508-519 [none].
- [ ] `B-D5` (missing) Delete one history entry; clear all with confirmation: BrowserScreen.kt:593-656; Web.kt:115-123 [none].
- [ ] `B-D9` (missing) Start page: blocked ads / popups counters: BrowserScreen.kt:731-772 [none].
- [ ] `B-D10` (missing) Start page: first 8 bookmarks: BrowserScreen.kt:731-772 [none].
- [ ] `B-D11` (missing) Start page is an overlay that takes part in back navigation: Browser.kt:63, 170-197 [none].
- [ ] `B-D14` (missing) Favicons fetched (apple-touch-icon, favicon.ico) and cached: Shortcuts.kt:109-139 [none].
- [ ] `B-D15` (missing) Long press on an own shortcut removes it, with confirmation: Shortcuts.kt:159, 216-227 [none].

**Page engine, identity, display**

- [ ] `B-E2` (missing) Web database setting: Browser.kt:113-133. Ours: deprecated API, little value [not set].
- [ ] `B-E3` (missing) Wide viewport + overview mode (desktop-width pages fit the screen): Browser.kt:113-133 [useWideViewPort / loadWithOverviewMode not set].
- [ ] `B-E4` (missing) Pinch zoom, no on-screen zoom buttons: Browser.kt:113-133 [builtInZoomControls not set].
- [ ] `B-E5` (missing) Mixed content compatibility mode: Browser.kt:113-133 [not set].
- [ ] `B-E13` (missing) Automatic reload when moving between a phone-view site and a computer-view site: Browser.kt:440-444 [none].
- [ ] `B-E14` (missing) Fullscreen video (custom view), system bars and bottom bar hidden (swipe to show), Back exits: Browser.kt:92, 277-287, 521-529; MainActivity.kt:261-262, 295-322. Ours: no onShowCustomView, so a page's fullscreen button does nothing (code read, not run) [grep onShowCustomView: no hits].
- [ ] `B-E15` (partial) Web pages can use their dark look (dark activity theme): res themes.xml. Ours: our activity theme is Light, pages probably never see dark (unverified) [androidApp AndroidManifest.xml:64].

**Navigation, popups, redirects, external links**

- [ ] `B-F1` (partial) A tapped link with target=_blank opens a new tab (checked against block lists when popup blocking is on): Browser.kt:536-547. Ours: loaded in the same view [IAB onCreateWindow].
- [ ] `B-F4` (missing) Setting to switch popup blocking: BrowserScreen.kt:791-857 [none].
- [ ] `B-F5` (missing) Blocks automatic cross-site redirects (page settled, no gesture, not a server redirect, site not allowed) with a notice and Open: Browser.kt:425-437, 687-695 [shouldOverrideUrlLoading only checks the scheme].
- [ ] `B-F6` (missing) about / data / blob / javascript navigations pass: Browser.kt:449. Ours: every non-http navigation is cancelled [IAB shouldOverrideUrlLoading].
- [ ] `B-F7` (missing) App links on tap (intent:, market:, tel:, mailto:) opened outside: Browser.kt:451-456, 584-600. Ours: silently do nothing [IAB (about :309-312)].
- [ ] `B-F8` (missing) magnet: links tapped in a page go to the app: Browser.kt:451-456 + manifest magnet filter. Ours: swallowed, although our app handles magnet intents from outside [IAB; androidApp AndroidManifest.xml:110-117].
- [ ] `B-F9` (missing) intent: hardening (BROWSABLE, component and selector cleared) and browser_fallback_url: Browser.kt:584-600 [none].
- [ ] `B-F10` (partial) App-scheme launches without a tap counted as blocked popups: Browser.kt:451-456. Ours: blocked (as all are), not counted or shown [IAB].
- [ ] `B-F11` (partial) window.close handled for popups tied to a tab: Browser.kt:508-510. Ours: only disposes our throw-away popup [IAB onCloseWindow].

**Finding media and downloading from a page**

- [ ] `B-G1` (partial) Sniffs every network request by extension: mp4 webm m3u8 mpd m4v mov mkv mp3 m4a aac flac ogg opus wav: Browser.kt:402-423, 626-636, 667. Ours: a script polls video / audio elements every 700 ms; direct http src only, blob players invisible [IAB finderScript (about :71-97); grep shouldInterceptRequest: no hits].
- [ ] `B-G2` (missing) HLS / DASH playlists offered from the page: included in G1. Ours: only through yt-dlp on the page URL [IAB regex excludes m3u8 / mpd].
- [ ] `B-G3` (missing) Media inside iframes (cross-origin players), with the frame as referer: request sniffing sees all frames; Browser.kt:626-636. Ours: the script returns when window is not top [IAB finderScript].
- [ ] `B-G4` (missing) Segment / noise requests skipped (googlevideo, /seg-, range=): Browser.kt:626-636. Ours: no request sniffing.
- [ ] `B-G5` (missing) Up to 40 files, de-duplicated; the sheet lists "Other files on the page" with stream / audio / video icon and type chip, the user picks one: Browser.kt:626-636; AddSheet.kt:371-402. Ours: only the first matching media element [IAB finderScript keeps one].
- [ ] `B-G8` (missing) yt-dlp fails: "no qualities, pick a file below" with the sniffed file preselected: AddSheet.kt:140-164. Ours: no sniffed list.
- [ ] `B-G11` (partial) Size from the download event used without probing again (works for one-time links): Browser.kt:604-623; AddSheet.kt:128-134. Ours: contentLength is thrown away, the request has no size field, the Add dialog asks the server again [IAB listener; ExternalDownloadBridge.kt:4-45].
- [ ] `B-G12` (missing) The link of a browser download is shown read-only: AddSheet.kt:267. Ours: URL field stays editable (code read, not run) [Add dialog URL section].
- [ ] `B-G13` (missing) blob: / data: download: clear notice "this file is made inside the page": Browser.kt:604-612. Ours: no check, the blob URL goes to the Add dialog and will fail [IAB listener].
- [ ] `B-G14` (partial) Small centred dialog for a browser download, bottom sheet for the rest: AddSheet.kt:479-501. Ours: always our Add dialog [App.kt Add dialog].
- [ ] `B-G15` (partial) "Later": add without starting: AddSheet.kt:445-467. Ours: we have scheduling; no plain "add paused" button found [AddDownloadSections.kt (about :479-579)].
- [ ] `B-G26` (partial) Typed time boxes with minus / plus: AddSheet.kt:636-710. Ours: numeric field inside a picker dialog [TimeRangePickerDialog.kt (about :464-477)].

**Ad blocking (theirs). We have none of it**

- [ ] `B-H3` (missing) Tracker lists: EasyPrivacy, uBO privacy: adblock.rs:25-55; Shield.kt:83-117.
- [ ] `B-H4` (missing) Cookie notice lists (uBO cookies, Fanboy cookiemonster): adblock.rs:25-55.
- [ ] `B-H5` (missing) Annoyance lists (uBO annoyances, Fanboy mobile notifications), off by default: adblock.rs:25-55; Shield.kt:66-70.
- [ ] `B-H6` (missing) Parallel list update, keeps the last good copy, rejects HTML or too-short answers: adblock.rs:76-111.
- [ ] `B-H7` (missing) Compiled engine cached on disk, keyed by hash: adblock.rs:128-190.
- [ ] `B-H8` (missing) Auto update every 4 days, Update button, last update time: Shield.kt:60, 74-81; BrowserScreen.kt:791-857.
- [ ] `B-H10` (missing) Redirect stand-in resources served from data: URLs: Browser.kt:383-392.
- [ ] `B-H11` (missing) A blocked top page shows a localized, RTL-aware "this page is an ad" page: Browser.kt:394-397.
- [ ] `B-H13` (missing) Generic hiding through a MutationObserver (up to 20000 elements, 250 ms debounce): Browser.kt:306-343.
- [ ] `B-H15` (missing) Per-site switch with sub-domain matching, list of allowed sites with remove: Shield.kt:71, 132-141; Browser.kt:293-297; BrowserScreen.kt:791-857.
- [ ] `B-H16` (missing) Settings toggles: ads, popups, trackers, cookie notices, annoyances: BrowserScreen.kt:791-857; Shield.kt:66-70.
- [ ] `B-H17` (missing) Counters per page and total, saved every 20 and on flush, shown in settings and start page: Shield.kt:144-162; BrowserScreen.kt:731-857.
- [ ] `B-H18` (missing) Lists status text and explanatory note in settings: BrowserScreen.kt:791-857.

**Around the browser: Custom Tab, share over other apps, bubble, Wi-Fi only, manifest**

- [ ] `B-I5` (missing) Option to turn that off (floating card setting); magnet and playlist go to the full app: QuickActivity.kt:28-54; Web.kt:165; MainActivity.kt:749, 994-1023.
- [ ] `B-I6` (partial) VIEW intents for http / https / ftp with application, video and audio types: AndroidManifest.xml:75-101. Ours: http(s) file types yes; no ftp VIEW filter seen in the lines read [androidApp AndroidManifest.xml:128-152].
- [ ] `B-I10` (missing) Bubble: snaps to a side, hides itself 60 s after finishing: Bubble.kt:126-155.
- [ ] `B-I13` (missing) Wi-Fi only: banner on the list, "waiting for Wi-Fi" on the row, a manual resume on mobile data is queued for Wi-Fi; service and bubble follow it: MainActivity.kt:426-428, 517, 551-556; WifiOnly.kt:109-117; DownloadService.kt:66; Bubble.kt:119.

#### 9e-A. The rest of the Android app: 14 missing, 34 partial

**Launch, intents, permissions**

- [ ] `A-1.2` (partial) Share label in the share sheet is "Download with Ezoo", localized (res strings.xml; manifest 75-101). Ours: no activity label of its own, the share sheet shows only the app name [AA/AndroidManifest.xml:59,65-71].
- [ ] `A-1.3` (partial) "Open with" for plain http/https/**ftp** links typed application/*, video/*, audio/* (manifest 90-100). Ours: http/https only, a fixed MIME list (no ftp scheme, not all application/*) [AA/AndroidManifest.xml:128-152].
- [ ] `A-1.6` (missing) A **.torrent file shared** (SEND application/x-bittorrent, stream) (manifest 66-70; K/MainActivity.kt:168-174). Ours: no SEND filter for it, and SEND reads only EXTRA_TEXT [AA/AndroidManifest.xml:118-125; MainActivity.kt:197-204].
- [ ] `A-1.7` (partial) A shared / opened torrent file is checked to be bencoded, up to 20 MB, else "This is not a torrent file" (K/Torrents.kt:14-53). Ours: a bad file fails at parse time with the engine's error; no explicit pre-check found [F/ui/AddDownloadTorrent.kt:71-98].
- [ ] `A-1.8` (partial) Notification permission asked; storage permission on old Android with a "storage needed" toast when refused (K/MainActivity.kt:81-86,182-188). Ours: permissions asked; no explanation message on refusal found [MainActivity.kt:237-283].
- [ ] `A-1.10` (partial) Engine start failure shown as a toast (K/MainActivity.kt:256-260). Ours: our engine needs no separate start; tool problems show in Media tools status, not a launch toast [L/presentation/dashboard/DashboardTools.kt:46-69].

**Main screen and download list**

- [ ] `A-2.2` (partial) Round "+" button opens Add, **prefilled with the link in the clipboard** (K/MainActivity.kt:281-293,496-501), labelled "Link (taken from the clipboard)" (K/AddSheet.kt:265). Ours: "+" opens an empty dialog; there is a Paste button, and an optional clipboard watcher that offers copied links [F/App.kt:366-371; F/ui/AddDownloadSections.kt:204-212; F/App.kt:124-160].
- [ ] `A-2.12` (partial) Finished line "Downloaded - size - category" (K/MainActivity.kt:516-532). Ours: state + size, no category word in the line [F/ui/TaskRows.kt:140-141].
- [ ] `A-2.13` (missing) "Waiting for Wi-Fi" and **"Waiting for internet"** row states (K/MainActivity.kt:516-532; E/manager.rs:1500-1584). Ours: no network-wait state; after 180 s without data the download fails [L/feature/http_downloader/HttpChunkWorkers.kt:190,204; HttpChunkLayout.kt:239] (roadmap: Wi-Fi: yes; internet: no).
- [ ] `A-2.15` (partial) Clip rows show "from -> to" and clip percent (K/MainActivity.kt:516-532; K/engine/Download.kt:26-29). Ours: the file name / row does not show the cut times as a status prefix (not found in the row line) [F/ui/TaskRows.kt:100-145].
- [ ] `A-2.22` (missing) A resume that fails starts the download again from zero by itself (K/MainActivity.kt:557). Ours: as automatic step: Resume retries; restart from zero is only the duplicate dialog's "Re-download" [F/ui/DuplicateDownloadDialog.kt:226-236].
- [ ] `A-2.23` (partial) Row menu "**Download again**" on failed and completed rows (K/MainActivity.kt:618-622). Ours: no such menu entry; only by adding the same link again and choosing Re-download [L/feature/row_menu/RowMenu.kt:15-40,60-86; F/ui/DuplicateDownloadDialog.kt:226-236].
- [ ] `A-2.25` (missing) Row menu "**Share file**" (system share sheet) (K/MainActivity.kt:624-627; K/Files.kt:37-54). Ours: no share of a finished file anywhere [RowMenu.kt:15-40; only ACTION_SEND use is app share (MainActivity.kt:102-109)].

**Notifications, background, network**

- [ ] `A-3.2` (missing) **"Pause all" button on the notification** (K/DownloadService.kt:129-135). Ours: the download notification has no action buttons [no addAction in DownloadNotificationManager.android.kt (only BrowserReadyService.kt:52)].
- [ ] `A-3.3` (missing) Per download **"Download finished" notification**, tap opens the file (K/DownloadService.kt:90-106,147-158). Ours: the card drops finished downloads; only playlist-done and device transfer notices exist [DownloadNotificationManager.android.kt:413-416; L/feature/queue_manager/QueueManagerRepository.kt:455-480,497-583].
- [ ] `A-3.4` (missing) Per download **"Download failed: name - reason" notification**, only for new failures (K/DownloadService.kt:90-106) [same].
- [ ] `A-3.5` (partial) Two channels the user can set separately: "Downloads in progress", "Finished downloads" (K/EzooApp.kt:46-56). Ours: one download channel (others are browser, reading) [DownloadNotificationManager.android.kt:79-93].
- [ ] `A-3.9` (partial) **Finished files announced to the media scanner** so they show in gallery / music (K/DownloadService.kt:95). Ours: no MediaScannerConnection call; relies on the system's own indexing (not verified on Android 7-10) [search for MediaScannerConnection / scanFile: none].
- [ ] `A-3.11` (missing) **Network errors wait forever** (retry every 2-10 s) and continue when the internet returns (E/manager.rs:1500-1584; E/http.rs:112). Ours: fails after 180 s without data; no later automatic retry [HttpChunkWorkers.kt:190-212; L/core/network/PieceDownloader.kt:215,508; no auto retry in QueueManagerRepository.kt].
- [ ] `A-3.12` (partial) Passing server errors retried 3-60 s, up to 60 tries, after the connection layer gave up (E/manager.rs:1500-1584). Ours: per-piece retries only inside the 180 s window; no task-level retry [HttpChunkWorkers.kt:160-215].
- [ ] `A-3.14` (missing) A non-resumable download that breaks is restarted automatically up to 3 times (E/manager.rs:1500-1584). Ours: it fails [HttpChunkWorkers.kt / HttpChunkDownloader.kt (no task-level restart found)].

**Add dialog**

- [ ] `A-4.1` (partial) Bottom sheet with drag handle on phones, dialog on wide screens (K/AddSheet.kt:479-501). Ours: a modal dialog on both; no bottom sheet with drag handle [F/ui/AddDownloadModalDialog.kt].
- [ ] `A-4.7` (partial) "This is not a download link" for other text (K/AddSheet.kt:123-126). Ours: no immediate "not a link" text found; errors come later from add / inspect [L/presentation/dashboard/DashboardAddDialogEvents.kt].
- [ ] `A-4.9` (partial) Size shown automatically for a direct file ("Size: x / Unknown") (K/AddSheet.kt:349-355). Ours: size appears after pressing "Test the link" [AddDownloadSections.kt:220-270].
- [ ] `A-4.17` (partial) "Start download" and "Later" (add paused) (K/AddSheet.kt:444-467). Ours: no "add paused" button; there is a schedule-start section instead [F/ui/AddDownloadModalDialog.kt:~579; no startPaused / addPaused code found].

**Video, audio, clips, photo posts**

- [ ] `A-5.7` (partial) AV1 offered as a separate choice (E/ytdlp.rs:614). Ours: one entry per quality and container; a Settings switch picks H.264 or AV1/VP9 [L/feature/media_extractor/MediaInspectSteps.kt:258-268].
- [ ] `A-5.16` (missing) Clip range slider with start / middle / end labels (K/AddSheet.kt:634-710). Ours: in the Add dialog: two cards that open a time dialog (our timeline is for cutting finished files) [AddDownloadMedia.kt:420-470; F/ui/TimeRangePickerDialog.kt] (roadmap: no (only "keep timeline LTR")).
- [ ] `A-5.17` (partial) Start / end boxes with -1 s / +1 s buttons and typed time (K/AddSheet.kt:712-748). Ours: time picker dialog with typed fields; no one-tap +/- 1 s beside the value in the Add dialog [TimeRangePickerDialog.kt:51-470].

**Files and folders**

- [ ] `A-9.2` (partial) Folder chosen with the system folder picker, SD card paths included, write test (K/Folders.kt:50-79). Ours: own picker with quick folders (Downloads, Documents, Movies, Music, DCIM, FetchJet) and "up"; no SD card / removable storage entry found; system picker not used [F/ui/DirectoryPickerDialog.kt:76-110; PathResolver.android.kt:364-450].
- [ ] `A-9.4` (partial) Friendly path "Storage / Download / Ezoo", "Card / ..." (K/Folders.kt:83-91). Ours: raw paths [DirectoryPickerDialog.kt].
- [ ] `A-9.5` (partial) "Back to default folder" button in Settings (K/MainActivity.kt:727-734). Ours: no one-tap reset found [F/SettingsContent.kt; F/ui/SettingsPages.kt].

**Settings**

- [ ] `A-10.7` (partial) "Not saved: x" toast when a setting cannot be stored (K/MainActivity.kt:713). Ours: no such message found for a failed settings write [L/core/settings/BehaviorSettings.kt].
- [ ] `A-10.8` (missing) yt-dlp version shown in Settings (K/MainActivity.kt:701-704,763). Ours: on Android: the tools group (yt-dlp row, status) is shown only on desktop / iOS [F/ui/FdmSettingsPanel.kt:169-172,283-286; F/ui/SettingsMediaToolsPage.kt:96-100; SA/Platform.android.kt (isJvm false)].

**Updates, What's new, support, about**

- [ ] `A-11.1` (partial) Check 8 s after start **and every 6 h while running**; cannot be turned off (K/Updater.kt:60-71). Ours: only at app start, at most every 12 h; can be turned off (kept on purpose) [L/core/update/UpdateManager.kt:123,160-170] (roadmap: "cannot be turned off" not proposed; periodic check: no).
- [ ] `A-11.3` (partial) Persistent "Install now" banner on the main screen once downloaded (K/MainActivity.kt:773-794). Ours: an update dialog and the settings / More cards; no persistent banner [F/ui/UpdateUi.kt:80-210].
- [ ] `A-11.4` (partial) **Install through PackageInstaller with no tap after the first one** (API 31+) (K/Updater.kt:121-153; manifest UPDATE_PACKAGES_WITHOUT_USER_ACTION). Ours: downloads the APK and opens the system installer each time [SA/core/update/PlatformUpdater.android.kt:37-56].
- [ ] `A-11.5` (missing) **"Tap to install version X" notification** when the app is not visible (K/Updater.kt:156-188) [no update notification code].
- [ ] `A-11.9` (missing) **"What's new" screen once after an update** (not on first install), list of 10 items, "Got it" (K/WhatsNew.kt:46-165). Ours: notes are shown only in the update dialog before installing [no last-seen-version code].
- [ ] `A-11.12` (partial) About: **author name, YouTube and Facebook buttons, "only the official sources" warning** (K/About.kt:38-98). Ours: Facebook link; no YouTube link, author credit or official-only warning [MoreLinks.kt:13-19].

**Theme, languages, text format**

- [ ] `A-12.2` (partial) **Localized size, speed and time units** ("412 of 860 MB", "left") (K/Format.kt). Ours: words translated, units stay English (MB, MB/s), isolated for RTL [F/utils/Formatters.kt:15-80].
- [ ] `A-12.3` (partial) All texts translated (K/Strings.kt). Ours: free-form engine error tails stay English [L/core/i18n/start/StepText.kt; CLAUDE.md].
- [ ] `A-12.4` (partial) Light / dark launch themes and a translucent theme for the small window (res themes.xml). Ours: one light platform theme in the manifest; no translucent window theme [AA/AndroidManifest.xml:64] (roadmap: translucent: yes (with 8.1)).

**Engine behaviour that reaches the Android user**

- [ ] `A-13.7` (partial) Repeatedly dropped connections lower the count (E/http_download.rs:702). Ours: the cap drops on 429 / 503; drops are only retried [HttpChunkWorkers.kt:188-215].
- [ ] `A-13.9` (partial) A refused request is tried again **without cookies / referer / user agent / range** (E/http.rs:564-585). Ours: the direct engine has no such variants (the media piece engine has a UA-only retry) [L/feature/http_downloader/HttpChunkUrls.kt:21-24; HttpChunkHeaders.kt; L/core/network/PieceDownloader.kt].
- [ ] `A-13.13` (partial) Follows Refresh header / meta refresh pages to the file (E/http.rs:~979-1000). Ours: meta refresh and window.location followed; no Refresh response header handling found [HttpChunkUrls.kt:36-47,80-100].
- [ ] `A-13.14` (missing) The probe answer is kept 600 s so one-time links are not spent twice (E/http.rs). Ours: not found [L/feature/http_downloader].
- [ ] `A-13.17` (partial) Zero-filled holes re-fetched for rar / zip / 7z (E/manager.rs:1873-1888,3313-3358). Ours: ZIP CRC check and re-fetch of the damaged part only [HttpIntegrity.kt; ArchiveCheck.kt].
- [ ] `A-13.18` (partial) "The server sent a page, not the media" check, temp file removed message, fsync at the end (E/manager.rs:2380-2464,3378-3399). Ours: page check yes; no sync to disk [HttpChunkDownloader.kt:182-187] (roadmap: sync: yes (section 8)).

#### 9e-D. Desktop app, engine, installers and extension: 76 missing, 72 partial

**HTTP / FTP download engine**

- [ ] `D-1.3` (partial) 32 connections default, up to 64. Ours: max 32 [CLAUDE.md MAX_CONNECTIONS = 32].
- [ ] `D-1.8` (missing) On reconnect re-reads 64 bytes before the position and compares them [no overlap compare in C/feature/http_downloader].
- [ ] `D-1.12` (missing) Temp file opened so other programs cannot delete it while writing (Windows share mode). Ours: our open shares delete [MW/platform/win/WinFiles.kt winOpenFile: FILE_SHARE_DELETE].
- [ ] `D-1.13` (partial) Temp file hidden while downloading. Ours: parts live in an app scratch folder, not next to the target [C/feature/http_downloader/HttpChunkWorkers.kt:~215-250].
- [ ] `D-1.16` (missing) Number of connections changed live on a running download [connections only chosen at start (C/feature/http_downloader/HttpChunkWorkers.kt)].
- [ ] `D-1.21` (missing) 6 dropped connections a minute: halve the count. Ours: only back-off per piece [C/feature/http_downloader/HttpChunkWorkers.kt:~200-215].
- [ ] `D-1.22` (partial) A 403 captcha page is recognised and said in a special message. Ours: only in Test the link [C/feature/http_downloader/LinkProbe.kt:44].
- [ ] `D-1.23` (missing) Network errors wait for ever ("Waiting for connection", 2..10 s). Ours: fails after 180 s with no data, no auto resume when the network returns [C/feature/http_downloader/HttpChunkWorkers.kt:~200 STALL_FAIL_MS; no reconnect watcher in C/feature/queue_manager].
- [ ] `D-1.25` (partial) Passing errors retried up to 60 stuck tries. Ours: 180 s window [HttpChunkWorkers.kt STALL_FAIL_MS].
- [ ] `D-1.26` (missing) Setting "retries" (default 10) and per queue retries of a failed download. Ours: no whole-download retry, no setting [C/feature/queue_manager/QueueManagerRepository.kt:183-300].
- [ ] `D-1.27` (missing) Non-resumable download restarted by itself up to 3 times. Ours: / UNSURE (no queue level restart found) [same].
- [ ] `D-1.28` (partial) HTTP/1.1 only, title-case headers, Host first (passes Cloudflare). Ours: HTTP/1.1 yes; header casing / order not controlled by us [C/core/network/StreamHttpClient.kt:7].
- [ ] `D-1.32` (partial) Probe fallbacks: without Range, without cookies, without Referer, with another UA. Ours: media pieces fall back to UA only headers; plain probe not all four [C/core/network/PieceDownloader.kt (retry schedule)].
- [ ] `D-1.34` (missing) The first answer is kept open and reused (single use links), 10 min, max 6. Ours: probe and pieces are separate requests [C/feature/http_downloader/HttpChunkUrls.kt].
- [ ] `D-1.35` (partial) Follows meta refresh and the Refresh header (5 hops, waits up to 10 s, keeps Set-Cookie). Ours: meta refresh and window.location in the body, no Refresh header, no wait, no cookie carry seen [C/feature/http_downloader/HttpChunkUrls.kt:~84-103].
- [ ] `D-1.40` (partial) Checksum typed by the user, MD5 / SHA1 / 256 / 384 / 512, "sha256:..", bare hex or a checksum file line. Ours: Add dialog field with MD5 / SHA-1 / SHA-256 / SHA-512, with prefix or bare hex, plus digest links and server headers; no SHA-384; a checksum file line "hex  name" looks not accepted, read from code [desktopNative/ui/pages/AddDialog.slint:654-674; C/core/util/ChecksumUtil.kt:18-39; C/feature/http_downloader/HttpIntegrity.kt].
- [ ] `D-1.41` (partial) Zero filled holes found inside packed files (zip, rar, 7z, video...) and fetched again. Ours: ZIP CRC check and refetch only [C/feature/http_downloader/ArchiveCheck.kt].
- [ ] `D-1.42` (missing) Free disk space checked before and during, including the temp drive. Ours: on native desktop (winFreeBytes defined, no caller; no disk-full preflight found) [MW/platform/win/WinFiles.kt:166].
- [ ] `D-1.43` (missing) FAT32 over 4 GB refused with a message [no FAT check anywhere].
- [ ] `D-1.44` (partial) "Temporary data disappeared (antivirus)" error; move retried while an antivirus holds the file. Ours: antivirus blocked open is detected; no move retry loop seen [MW/platform/win/WinFiles.kt winLastOpenBlockedByAntivirus].
- [ ] `D-1.45` (partial) Finished file fsynced; copy to another disk shows its own progress bar. Ours: step text, no second bar, no fsync [C/feature/http_downloader/HttpChunkFiles.kt] (roadmap: partly (sync)).
- [ ] `D-1.48` (partial) Speed limit per download, changeable while running. Ours: chosen only in the Add dialog, no change later [C/presentation/dashboard/DashboardAddDownload.kt:177; C/feature/queue_manager/QueueManagerRepository.kt:110].
- [ ] `D-1.49` (missing) Per server connection limits typed by the user [no such setting in C/core/settings].
- [ ] `D-1.50` (missing) "Connection type" low / medium / high preset [same].
- [ ] `D-1.51` (missing) Download quota (N MB per M hours), pause and auto resume, warning [no quota in C].
- [ ] `D-1.52` (missing) Custom User-Agent setting for hand added links [no setting found].
- [ ] `D-1.53` (partial) Proxy: none / system / manual + user, password, bypass list. Ours: none / HTTP / SOCKS5 with login; no "system" mode and no bypass list [C/core/network/NetworkSettings.kt:~30-45].
- [ ] `D-1.55` (partial) Site logins per site and path with wildcards. Ours: per host and sub-domains, no path [C/core/network/NetworkSettings.kt SiteLogin].

**BitTorrent**

- [ ] `D-2.4` (missing) File selection as text "1,3-5". Ours: internal format only; no user syntax [C/feature/queue_manager/TaskCache.kt:120].
- [ ] `D-2.12` (missing) DHT table persisted between runs. Ours: / UNSURE (no session state save found) [desktopNative/torrent/fjtorrent.cpp].
- [ ] `D-2.14` (partial) Share until N minutes or ratio, then forget. Ours: ratio and "disable upload"; no seeding time limit [TorrentDownloader.kt:405-436].
- [ ] `D-2.15` (missing) "Nobody shares this torrent right now" after 90 s. Ours: only "N peers (M seeds)" [TorrentDownloader.kt:447].
- [ ] `D-2.16` (missing) Connected but no data: looks for other peers by itself and says so [none found].
- [ ] `D-2.20` (partial) Add window: save folder chosen from the biggest file's category, "start now". Ours: / UNSURE (type folders exist; biggest-file rule not seen) [C/core/settings/BehaviorSettings.kt:244-260].

**Video, audio, subtitles, playlists, helper tools**

- [ ] `D-3.4` (partial) MP3 output with selectable bitrate 128 / 192 / 256 / 320 kbps (setting). Ours: mp3 and other formats; fixed quality, no bitrate setting [C/feature/media_extractor/MediaAudioConvert.kt:7-20] (roadmap: partly (preferred format)).
- [ ] `D-3.6` (partial) Quality tags SD / HD / FHD / 2K / 4K / 8K beside heights. Ours: / UNSURE [quality labels in C/presentation].
- [ ] `D-3.7` (partial) View counts and similar noise cleaned from titles. Ours: Facebook only [C/feature/media_extractor/FacebookFileName.kt].
- [ ] `D-3.9` (missing) One time tip about AV1.
- [ ] `D-3.13` (missing) Rolling auto captions de-duplicated when VTT is turned to SRT. Ours: plain ffmpeg conversion [SubtitleFiles.kt:74-91].
- [ ] `D-3.14` (partial) Standing setting "download subtitles" with language list ("ar en"), applied to browser and playlist downloads. Ours: picked per download in the dialog, no global switch seen [C/feature/media_extractor/MediaSubtitles.kt:31-55].
- [ ] `D-3.15` (partial) Subtitles only (no video), SRT or VTT, one or all languages. Ours: subtitles can be added later to a downloaded video; no subtitles-only download [C/feature/media_extractor/SubtitleFiles.kt:194].
- [ ] `D-3.17` (partial) Part: sliders on the video length. Ours: times and presets in Add dialog; timeline only for local files [desktopNative/ui/pages/AddMedia.slint; VideoCut.slint].
- [ ] `D-3.18` (partial) Part: quick (copy) or exact (re-encode) cut. Ours: two modes are "only the clip" and "full video then cut"; frame exact choice differs [C/feature/media_extractor/MediaClipCut.kt:21-30].
- [ ] `D-3.19` (partial) Part: local range proxy so only the needed bytes are downloaded. Ours: yt-dlp download sections instead [MediaClipCut.kt:21].
- [ ] `D-3.20` (missing) Part: preview before download (first minute, smallest quality) [none in C/presentation].
- [ ] `D-3.21` (missing) Play while downloading (video and audio snapshot merged, opened in the player) [no entry in C/feature/row_menu/RowMenu.kt; none in C/feature/media_player/PlayerRequests.kt].
- [ ] `D-3.26` (partial) Channel tabs handled; names listed in the user's language. Ours: channel root goes to /videos; no youtube:lang [Playlist.kt:132-165].
- [ ] `D-3.27` (missing) YouTube Kids links rewritten to youtube.com; kids videos retried with a JS engine. Ours: (kids rewrite); JS runtime always passed [none for youtubekids in C/feature/media_extractor].
- [ ] `D-3.30` (partial) Google Drive video: offers the original file. Ours: Drive file links yes; not as a quality choice [C/feature/http_downloader/GoogleDrive.kt].
- [ ] `D-3.31` (missing) yt-dlp run with --ignore-config and "--" before the link. Ours: --ignore-config not found: a user's own yt-dlp config can change results [no match in sharedLogic/src for ignore-config].
- [ ] `D-3.34` (partial) yt-dlp folder build checked against SHA2-256SUMS; updated now (menu) and daily while running. Ours: verified, update at start and by button; no periodic update while the app stays open [sharedLogic/src/nativeDesktopMain/.../MediaExtractorToolManager.nativeDesktop.kt:145].

**Batch, site grabber, import / export**

- [ ] `D-4.5` (missing) Grabber: "other sites too". Ours: same site only [C/feature/site_grabber/SiteGrabber.kt:~145 sameSite].
- [ ] `D-4.6` (missing) Grabber: "don't go to parent folders" [same].
- [ ] `D-4.7` (partial) Grabber: ready filters (images, videos, music, archives + programs, documents, all). Ours: found files grouped by type with toggles [C/presentation/dashboard/DashboardContract.kt:89-99].
- [ ] `D-4.8` (missing) Grabber: custom file types, include and exclude address patterns with * [C/feature/site_grabber/SiteGrabber.kt:29-35].
- [ ] `D-4.9` (missing) Grabber: page limit and pages at the same time (1-10) chosen by the user. Ours: as settings (fixed 60 pages, 4 parallel) [SiteGrabber.kt:29-35].
- [ ] `D-4.12` (partial) Grabber: filter box by name or address, check all / none, link text column, link text as description. Ours: select all; no text filter, no link text, no descriptions [desktopNative/ui/pages/AddLinks.slint:515].
- [ ] `D-4.13` (partial) Grabber / links window: sizes and names checked at the server, 2 per site. Ours: probes capped at 60 [SiteGrabber.kt:29-35,109].
- [ ] `D-4.15` (missing) Export list as .ef2 (IDM / Ezoo: referer, cookies, UA, name, description) and import it [no ef2 anywhere].

**Queues, scheduler, speed, when done, categories, list management**

- [ ] `D-5.6` (missing) Queue starts when the app starts. Ours: running downloads come back paused [C/feature/queue_manager/TaskCache.kt:155-160].
- [ ] `D-5.11` (missing) Per download "on completion" action (shutdown, sleep, exit, hibernate, show dialog) [session wide only (WhenDone.kt)].
- [ ] `D-5.12` (partial) Speed limiter on / off from tray and menu, "apply on startup". Ours: presets in header and Settings; nothing in tray [desktopNative/host/win/platform_win.cpp:264-303].
- [ ] `D-5.16` (partial) Sidebar: All / Unfinished / Finished, categories with counts, queues; hide categories. Ours: All / Active / Completed and types; no queues, no hide toggle [C/presentation/dashboard/DashboardContract.kt:15; desktopNative/ui/pages/Sidebar.slint:128].
- [ ] `D-5.17` (partial) Confirm before remove with "don't show again" and remembered "delete files too". Ours: confirm with checkbox; cannot be switched off; Recycle Bin instead [C/presentation/dashboard/DashboardTaskEvents.kt:37-75].
- [ ] `D-5.18` (missing) "Delete completed" (one action, with confirmation). Ours: as one action (filter Completed, select all, delete) [no clear-completed event in DashboardContract.kt].
- [ ] `D-5.19` (partial) Redownload / restart from zero of any download. Ours: only from the duplicate dialog [C/presentation/dashboard/DashboardTaskEvents.kt:115].
- [ ] `D-5.21` (missing) Change save location / name of an unfinished download [no event].
- [ ] `D-5.22` (missing) Move / rename a finished file from the list (F2), with replace [no rename / move event in DashboardContract.kt].
- [ ] `D-5.23` (missing) Change category of a download. Ours: type derived.
- [ ] `D-5.25` (missing) Description per download (typed, or the link text) [no description field in DownloadTask.kt].
- [ ] `D-5.26` (partial) Find: in name / address / referer / page, match case, whole string, F3 find next. Ours: live search of name and links; no options, no find next [C/presentation/dashboard/DashboardContract.kt:339].
- [ ] `D-5.27` (missing) Check file (SHA-256) from the row menu, any time. Ours: checksum only when typed / sent before download [C/feature/row_menu/RowMenu.kt].

**Windows, dialogs, shortcuts, tray, Windows integration, look**

- [ ] `D-6.1` (missing) "Download File Info" starts downloading while the dialog is open; Cancel discards. Ours: starts only after Start [C/presentation/dashboard/DashboardAddDownload.kt].
- [ ] `D-6.2` (partial) More links arriving queue up behind the open dialog. Ours: / UNSURE (batches become a link list; no queue of dialogs seen) [C/presentation/dashboard/DashboardViewModel.kt].
- [ ] `D-6.3` (partial) Add dialog: category, remember path, description, checksum, authorization, replace / numbered, Download Later into a queue, connections. Ours: folder, checksum, connections, speed limit, schedule; no description, no per download login, no queue [desktopNative/ui/pages/AddDialog.slint:654; DashboardContract.kt:241-250] (roadmap: partly).
- [ ] `D-6.4` (missing) "Show start dialog" can be switched off (browser downloads start at once). Ours: as a setting [no such setting in C/core/settings/BehaviorSettings.kt].
- [ ] `D-6.7` (missing) Download complete window (open, open folder, drag icon, "don't show again"); one window for a whole playlist / batch. Ours: The native desktop also shows no system notification when a single file finishes: only playlists and device transfers call SystemNotice (iOS and Android do notify) [C/feature/queue_manager/QueueManagerRepository.kt:473,560-575; sharedLogic/src/nativeDesktopMain/kotlin/com/michelle/raouf/fetch_jet/core/notification/DownloadNotificationManager.nativeDesktop.kt (completion only removes the progress entry)] (roadmap: dialog yes; missing notification no).
- [ ] `D-6.9` (missing) Taskbar button progress [no ITaskbarList3 in desktopNative/host].
- [ ] `D-6.10` (missing) Per download tray icon "next to the clock" with progress [one tray icon: desktopNative/host/win/platform_win.cpp:261] (roadmap: related (mini window)).
- [ ] `D-6.11` (partial) Tray menu: Show, Add URL, Resume all, Stop all, Speed limiter, Scheduler, Options, About, Exit. Ours: Show, When downloads finish, Close [desktopNative/host/win/platform_win.cpp:264-303].
- [ ] `D-6.12` (partial) Closing to the tray is a setting. Ours: always hides to the tray when there is one [desktopNative/host/app.cpp:461-470].
- [ ] `D-6.13` (missing) Drop .torrent files onto the window [no WM_DROPFILES / DropTarget / DroppedFile in desktopNative/host or ui] (roadmap: no (roadmap drop zone is for links)).
- [ ] `D-6.14` (missing) Drag a finished file out of the list or complete window. Ours: owner has rejected this idea; listed only for completeness.
- [ ] `D-6.15` (partial) Shortcuts: Ctrl+N / Ctrl+V add, Ctrl+B batch, Enter, Alt+Enter, F2 rename / move, Ctrl+R, Ctrl+S stop, Ctrl+O, Ctrl+E, Ctrl+C copy address, Delete, arrows with Shift, Ctrl+A, Ctrl+F / F3, F1; Arabic layout. Ours: we have Ctrl+N, R, P, O, E, F, A, Enter, Alt+Enter, arrows, PageUp / Down, Delete, Esc, F1, Arabic / Russian layouts; missing Ctrl+V add, Ctrl+B, F2, Ctrl+C copy address, F3 [desktopNative/ui/pages/Shortcuts.slint:15-31; TaskList.slint:580-700].
- [ ] `D-6.18` (missing) Row menu: "Open with..." [RowMenu.kt has no such entry].
- [ ] `D-6.19` (missing) Row menu: Play while downloading, Download a part of it, Redownload, Refresh address, Move / Rename, queue entries, Check file SHA-256. Ours: counted in rows 3.21, 5.19, 5.20, 5.22, 5.1, 5.27 [RowMenu.kt] (roadmap: partly).
- [ ] `D-6.21` (missing) Mouse drag selection of rows. Ours: / UNSURE (click, Ctrl, Shift, long press) [desktopNative/ui/pages/TaskRow.slint].
- [ ] `D-6.23` (missing) Window sizes and maximised state remembered. Ours: window opens centred [no saved size / placement in desktopNative/host or core].
- [ ] `D-6.24` (partial) Toolbar small / large, tooltips, Delete Done, Start / Stop Queue buttons. Ours: own top bar; no size option, no queue buttons [desktopNative/ui/pages/TopBar.slint].
- [ ] `D-6.25` (missing) Menu bar (Tasks, Downloads, View, Help). Ours: different design: rail and settings [desktopNative/ui/pages/Rail.slint].
- [ ] `D-6.27` (missing) Window opacity 50-100 percent.
- [ ] `D-6.28` (missing) Font size 80-150 percent and font family [no setting in ND/presenter/SettingsRows.kt].
- [ ] `D-6.29` (missing) Background picture with strength.
- [ ] `D-6.30` (partial) Software rendering by default, GPU drawing as an option. Ours: software by default; only an environment variable changes it [desktopNative/host/win/platform_win.cpp:428-429].
- [ ] `D-6.32` (partial) Single instance; a hung copy is detected and the user is offered to end it. Ours: single instance mutex; no hung copy handling seen [CreateMutexW in desktopNative/host/win/platform_win.cpp].
- [ ] `D-6.33` (partial) events.log and crash.log. Ours: app log with redaction; native crash log not seen [C/core/log/DiagnosticsLog.kt].
- [ ] `D-6.36` (partial) Clipboard monitor through the Windows listener; user's extension list, magnet, can start by itself. Ours: monitor with a video pages option; no user extension list, no "start without asking" [C/core/settings/BehaviorSettings.kt:58-63; ND/presenter/ClipboardPresenter.kt] (roadmap: listener yes (9b)).
- [ ] `D-6.37` (partial) Mark of the Web (Zone.Identifier with Referrer / HostUrl) on every download. Ours: (read from code, not tested): markFromInternet is empty on Windows; only the opt-in scan (default off) calls IAttachmentExecute Save [MW/feature/file_scan/SystemScan.mingw.kt (systemMarkFromInternet = Unit); BehaviorSettings.kt:166-167].
- [ ] `D-6.39` (missing) Double click action (open / progress or properties) as a setting [BehaviorSettings.kt].
- [ ] `D-6.40` (missing) Tip of the day (14 tips).
- [ ] `D-6.41` (missing) "What's new" window after an update. Ours: notes are shown in the update dialog before updating [C/core/update/UpdateManager.kt:294].
- [ ] `D-6.42` (missing) Support the project window (PayPal / InstaPay QR, monthly after N downloads). Ours: community links and share only [C/core/more/MoreLinks.kt].
- [ ] `D-6.43` (partial) File Properties window (change address, referer, description, authorization). Ours: read only details with copy [desktopNative/ui/pages/Details.slint] (roadmap: partly (change link)).
- [ ] `D-6.44` (partial) Friendly translated error texts, including disk space. Ours: steps translated, error tails stay English [C/core/i18n/start/StepText.kt].

**Installers, updates, release pipeline**

- [ ] `D-7.3` (partial) Installer task: start with Windows; torrent default. Ours: not in the installer; the app's first run step offers them [C/core/setup/MainDownloaderSetup.kt].
- [ ] `D-7.4` (missing) Setup asks the language (8) and hands it to the app. Ours: MSI is English only [desktopNative/packaging/product.wxs:6 Language=1033].
- [ ] `D-7.5` (partial) yt-dlp and ffmpeg inside the setup. Ours: downloaded at first run, about 240 MB per CLAUDE.md notes [desktopNative/packaging/stage.ps1].
- [ ] `D-7.6` (partial) Extension folders and the signed Firefox .xpi installed; Start menu "Browser extension folder". Ours: Chromium build staged; no Start menu entry; Firefox from store [desktopNative/packaging/stage.ps1:110-147].
- [ ] `D-7.14` (partial) Update checked at start and every few hours; installs when idle; stops after 2 failures. Ours: check at start only, when 12 h old; auto install option; no check while running [C/core/update/UpdateManager.kt:123,159-170].
- [ ] `D-7.17` (missing) CI runs engine tests and extension node tests before release. Ours: no test step in our workflow; tests are run by hand [no jvmTest / extension test in .github/workflows/build.yml].
- [ ] `D-7.18` (missing) CI audits dependencies for known vulnerabilities [no audit step in .github/workflows/build.yml].
- [ ] `D-7.20` (partial) Firefox add-on signed unlisted with a self hosted update file (firefox-updates.json, update_url). Ours: AMO listed or an .xpi attached; no self update url [.github/workflows/build.yml:795-812].

**Browser bridge and browser integration (app side)**

- [ ] `D-8.2` (missing) Two ports: known 9614 answers only presence and pairing; real port chosen at random. Ours: one fixed port 28450 [X/background.js:15-16].
- [ ] `D-8.3` (partial) Requests signed with HMAC-SHA256 and a one time nonce; the key is never sent. Ours: static token sent in a header on loopback [ND/bridge/BridgeServer.kt (token check)].
- [ ] `D-8.6` (missing) Add-in finds key and port in token.json in its own folder, no question asked. Ours: pairing asked once [X/background.js].
- [ ] `D-8.8` (partial) /ping carries the wanted add-in version and a "repair" counter. Ours: /config has the app version; no add-in version or repair [ND/bridge/BridgeServer.kt config()].
- [ ] `D-8.9` (missing) "Repair the browser add-in" from the program (add-in clears itself and reloads) [no reload / repair in X/background.js].
- [ ] `D-8.10` (missing) Unpacked add-in reloads itself when the program brought new files (version or file hash) [no runtime.reload in X/].
- [ ] `D-8.11` (missing) /check: before taking a download, the program tests it can really fetch it with the browser's sign-in; else the browser keeps it. Ours: we pause, hand over, cancel on "accepted"; a later 403 only fails the task [X/background.js takeOver; no /check in KNOWN_PATHS].
- [ ] `D-8.12` (missing) A download refused with 401 / 403 before the first byte is opened again in the browser so the add-in returns the browser's exact request; second time it stays with the browser [no browser hand back in C/feature/queue_manager].
- [ ] `D-8.15` (partial) /resolve: video qualities with a cookie list (domain, path, expiry) and the referer, returns subtitles too. Ours: GET /inspect with a cookie header and referer; no subtitle list [ND/bridge/BridgeServer.kt inspect()].
- [ ] `D-8.16` (missing) /subtitles: save only the chosen subtitle languages of a video as SRT / VTT [KNOWN_PATHS has no /subtitles].
- [ ] `D-8.20` (partial) /show, /quit, /where, /cli, /open-torrent for a second instance and the installer. Ours: /show and hand over of command line; no /quit [ND/bridge/BridgeServer.kt:218-228].

**9a. Background (capture and media finding)**

- [ ] `D-9.3` (partial) Firefox: decide from the response headers (blocking webRequest), before Firefox asks anything. Ours: decides 400 ms after the download is created [X/background.js downloads.onCreated].
- [ ] `D-9.4` (missing) Close the empty tab that was opened only for the download. Ours: only our own launch tab is closed; browsers often close it themselves, not tested [X/background.js keepLaunchTab only].
- [ ] `D-9.8` (partial) .torrent files taken only when the program is the torrent program (switch). Ours: no separate switch [shouldTake].
- [ ] `D-9.10` (partial) A download saved from the browser's PDF viewer stays in the browser. Ours: / UNSURE (PDF links without "download" are left alone; no viewer check seen in the download path) [X/content.js click handler].
- [ ] `D-9.12` (partial) Popup says why the last download stayed in the browser (small, rules, app closed, cannot fetch, form). Ours: a notification only when the app refused it [X/background.js notifyKeptInBrowser].
- [ ] `D-9.20` (missing) MP3 choice in that fallback (rate from the program: 128-320). Ours: m4a / webm audio only [X/yt-core.js].
- [ ] `D-9.21` (partial) Fallback rows show tag, codec, kbps, MKV when containers differ. Ours: tag, codec, size; no kbps [X/yt-core.js].
- [ ] `D-9.22` (missing) Subtitle languages listed with the video qualities [no "subtitle" in X/background.js, content.js, popup.js].
- [ ] `D-9.25` (partial) Menu shown on link / image for "all links" too. Ours: page and frame only [MENU.allLinks contexts].

**9b. Page button and page behaviour (content script)**

- [ ] `D-9.32` (partial) Draggable; position kept per site; snaps to the video's edges. Ours: position kept; no edge snapping seen [X/content.js buttonSpots].
- [ ] `D-9.33` (partial) Position not kept from private windows. Ours: no incognito check in our content script, so the site name is stored from a private window too [no "incognito" in X/content.js].
- [ ] `D-9.35` (missing) Help "?" panel inside the button's list [no help in X/content.js list].
- [ ] `D-9.36` (missing) Button size 50-200 percent with reset [no such setting in X/options.html].
- [ ] `D-9.37` (missing) Button see-through 20-100 percent. Ours: fixed [X/content.js style].
- [ ] `D-9.38` (missing) Button styles: small, blue, dark, light, green, icon only. Ours: follows the app's light / dark theme [fjOnTheme].
- [ ] `D-9.39` (partial) Show in full screen: a switch. Ours: no switch [X/content.js layer()].
- [ ] `D-9.41` (partial) Quality lines: container, tag SD to 8K, codec, length, kbps, size, AV1 note. Ours: label, tag, size; no kbps or AV1 note [X/content.js renderOne].
- [ ] `D-9.42` (missing) Tab "With subtitles": language and SRT / VTT, sent with any quality.
- [ ] `D-9.43` (missing) Tab "Subtitles" only: pick some or all languages, auto ones marked.
- [ ] `D-9.44` (partial) Tab "Part": from / to fields on the page, quick or exact, play the part on the page's player. Ours: arrow opens the app's Add dialog with clip on [X/content.js openClip].
- [ ] `D-9.48` (partial) Ctrl / Shift / Meta / Alt click left to the browser (new tab, new window, save). Ours: only our bypass key is checked; a Ctrl+click on a file link is taken too; read from code [X/content.js click handler].
- [ ] `D-9.50` (partial) All links of the page: anchors, img / video / audio / source / embed sources, data-* attributes, plain text addresses in the whole page, shadow DOM. Ours: no img / embed sources; plain text addresses only from a selection [X/content.js collectLinks] (roadmap: partly (download all images)).

**9c. Popup, options, packaging**

- [ ] `D-9.55` (missing) Options: app port. Ours: fixed port; the app has no port setting either [X/background.js:15].
- [ ] `D-9.56` (partial) Firefox self hosted update address (update_url). Ours: AMO, or .xpi from the release [X/manifest.firefox.json].
- [ ] `D-9.58` (partial) Node tests for background, native helper and YouTube logic, run in CI. Ours: we have several sims; not run in CI [X/test].

### 9f. Test round of everything uncommitted (2026-12-03)

- JVM tests 605 / 0; Android debug and release (R8) build; Windows native core builds.
- Windows corehost, 72 files (four at a time, timing-sensitive ones alone): all pass after the fixes below except
  `test_grab` (12 checks): it still expects 5 files on the test page, and since 2.2.0 (`6de6386`, every `srcset` size)
  the scan lists 6 (`50KB.png`). Older than this work; the test was not updated. `hidden` failed once while running in
  parallel and passed alone.
- **Fixed: a server answering a shorter range than asked failed the download** (`matchesPieceRange`, from the new
  Content-Range check): a local server capping every answer at 256 KB ended in "invalid Content-Range" after 191 s; now
  an answer that starts where asked is accepted and the rest is asked again (done in 1.1 s). A 429 with a short and
  with a one hour `Retry-After` behaves as intended.
- **Fixed: the desktop list reveal took the keyboard row** (`test_keys`, 4 failures): it now scrolls without setting it.
- A56 (debug, before the range fix): long non-Latin name and reveal, TikTok Lite share, TikTok MP3, photo post, shared
  torrent, no stuck process, no crash.
- Release APK on an offline Android 16 emulator: 9 MB download, Chinese name, a video page through yt-dlp, shared
  torrent (with a real read grant), no crash, no missing class, no process left.
- Windows window (real host, throw-away home): scrolled to the bottom, a new download brought the list back to it
  without moving the keyboard row; a Chinese link name saved decoded; the TikTok photo post showed 8 files.
- Not run: iOS, macOS, Linux, the browser extension, a 32-bit phone.

### 9g. 32-bit and Android 7 (2026-12-03, offline Android 7.0 x86 emulator)

- Tool launcher fix on 32-bit (`REL` tables, i686): the old launcher hung on a blocking exit handler, the fixed one
  returned the tool's exit code. The copied-stdio-lock hang does not happen on Android 7 (old launcher also passed).
- [x] **Android 7 fixed (2026-12-03), four places that needed a newer Android:**
  `ZipUtils` now unzips with our own `ZipReader` (commons-compress 1.28 needs Android 8; the dependency is gone, the
  release APK is about 170 KB smaller); `commons-io` calls replaced by plain Kotlin / `deleteTree` / `openAppConnection`
  (`FileTree.kt`, `RuntimeManager`, `YTDLUpdater`, `PackageBase`); `runLocalFfmpeg` no longer uses
  `Process.waitFor(timeout)` / `destroyForcibly`; the update signature check no longer uses `java.util.Base64`.
  `RedactingOutputStream` no longer calls the API 33 `toString(Charset)`. Core library desugaring was tried and removed:
  with it a finished download was gone from disk on Android 7.
- Android 7.0 x86 emulator, release APK: first start, 3 MB download, yt-dlp three times, an HLS stream with separate
  sound merged by ffmpeg (video + AAC, 5.0 s), no process left, no crash. JVM tests 605 / 0.
- A scan of our compiled classes against `api-versions.xml`: the other calls newer than API 24 are version checked or
  not reached on Android. Libraries were not scanned. Android `lint` NewApi reports nothing, but it did not see these.
- A56 (debug): the unpacked tools were deleted and unpacked again by the new `ZipUtils`: the same 1374 files with the
  same sizes, 48 symlinks with the same targets and 138 folders as before; yt-dlp listed a page, an HLS stream was
  merged by ffmpeg, no process left, no crash.
- [ ] Not run: torrent / player / trim / device sync / in-app update on Android 7, a real 32-bit ARM phone.

### 9h. Plan: faster video trim strip on Android 7.0 - 8.0 (owner asked 2026-12-03)

`VideoTrimScreen.android.kt` `scaled()`: from API 27 a small frame is asked for (`getScaledFrameAtTime`, 192x108); on
API 24-26 `getFrameAtTime` decodes the whole frame (about 8 MB for 1080p) and then scales it. **Not measured yet:** no
number says how much slower it is.

- [ ] 1. Measure first, on the Android 7 emulator and, if one turns up, a real old phone: time per tile and for the
  first full strip, memory, with a 1080p file of a few minutes. If the strip is full in about the same time as on a new
  phone, close this item.
- [ ] 2. Cheap step, only below API 27: always ask for the nearest key frame (`OPTION_CLOSEST_SYNC`, today only for long
  ranges) and fill coarse tile levels first, so something shows at once. Exact frames are still used when cutting.
- [ ] 3. If it is still slow: decode the key frames once into a small surface (`MediaCodec` / media3 frame extraction,
  check what the bundled media3 offers on API 24) instead of one full-size decode per tile.
- [ ] Done when: same file, before / after numbers on API 24; nothing changes from API 27 up (A56 check).

## 10. Photo posts from other sites (added 2026-12-03, owner asked)

2.2.1 reads photo posts from TikTok only (`TikTokPhotos.kt`: a yt-dlp plugin that reads the page data, then the
pictures and music show as a list of files). Each site keeps its pictures its own way, so there is no one switch for
all sites: each site needs its own reading and can break when the site changes. Comes after the download reliability
work; it does not change that order. **None of the sites below was tried yet.**

- [ ] For each site, first check with a real public post what the bundled yt-dlp returns for a picture-only post and
  whether it needs a login (cookies); write the result here before coding.
  - [x] Instagram (single picture, carousel, photos and videos mixed) - **done on Android (2026-12-06)**. Checked
    first: the plain page of a post is an empty shell for a visitor without a login (no `og:image`, no post data), so
    the `og:image` fallback in `MediaPageScraping.kt` can't help, and yt-dlp's `InstagramBaseIE._extract_product_media`
    builds each item from `video_versions` only, so a picture ended as "No video formats found". Instagram's own answer
    does list `image_versions2`. `InstagramPosts.kt`: our yt-dlp plugin `fetchjet_instagram_post.py` (installed next to
    the TikTok one) wraps `_extract_product`; a post with any picture becomes a list of files (largest picture, best
    video of each item) flagged `fetchjet_photo_post`, so the TikTok list, texts and file downloads are reused. A post of
    videos only still goes through yt-dlp's own code. A `/p/` link is read as a list first (`isInstagramPostUrl`), and a
    single video falls back to the normal quality list. Plugin logic checked offline on made-up carousel data (picture,
    video, picture: 3 items, best picture and best video chosen); jvmTest `InstagramPostsTest`. A56 (debug): the owner
    opened a real post link and it worked. Not run: a video-only `/p/` post after the change, Windows, iOS (needs a
    Mac), macOS, Linux, the browser extension. It patches yt-dlp's private `_extract_product`, so a yt-dlp update can
    break it.
  - Add dialog changes made while doing this (all engines, Android only so far): "Test the link" in Media now reports
    from the video inspection (OK + title, or the real reason) instead of probing the page as a file; a failed
    inspection shows the real yt-dlp reason without its bug-report text (`DownloadErrorClassifier.plainMediaReason`);
    when the site needs a login (`mediaNeedsSignIn`; Instagram "no video formats" counts) or a Direct test returns 401
    or a `.torrent` link needs one, a "Credential settings" button opens the site-login card and closes itself and
    re-checks once a login is saved. **iOS code written, not built or run (needs the Mac):** `AddSignInButton` /
    `AddSignInSheet` in `AddKit.swift` (the existing `SettingsLoginsCard` in a sheet; it closes when a login is
    saved and the check runs again), `AddFailureCard.signInSite` used by the media and torrent cards, the button
    under "Test the link" in `AddSections.swift`, and the yt-dlp error line kept in `lastYtDlpError` (iosMain) so
    the real reason shows. To check on the Mac: Instagram post link in Media (list of files), a link that needs a
    login (button shows, sheet closes after sign-in, check repeats), "Test the link" in Media.
  - Native desktop (done 2026-12-06, no in-app browser yet, so user name + password only): the "Credential
    settings" button sits under "Test the link" whenever the check says the site wants a login
    (`AddDto.signInSite`); it opens a popup like the Android card (`SignInPopup` in `AddDialog.slint`: site, user,
    password, Cancel / Add; Add is off until a user name is typed; Esc or a click outside closes it; actions
    `ToggleSignIn`, `SetSignInUser`, `SetSignInPassword`, `SaveSignIn`). It has no list of saved logins and no browser
    button (Settings > Network has the list). Add saves the login
    (`NetworkSettings.saveLogin`), clears the form and runs the check again. The password is only held in the
    presenter until saved, never in a DTO. `gen.py` run; `fjcore.dll` and the Slint UI build; corehost
    `test_signin.py` (new: a Direct link answering 401 shows the button, the form opens, saving a login makes the
    re-run check pass, a link without a login need shows no button) 10 checks pass; `test_add.py` 33 and
    `test_addname.py` 17 pass. Not run: the Media / Torrent paths on desktop (they use the same shared state),
    the real window, Linux.
  - **Test round, 2026-12-06 (all run here, nothing on the owner's data):**
    - jvmTest, the whole `sharedLogic` set: 100 suites, 627 tests, 0 failures. New: `MediaSignInTest` (yt-dlp login
      wording, bug-report text and `[Site] id:` tag removal, the Media test answers, the sign-in site without the
      default port), `InstagramPostsTest`.
    - Desktop core with the fake yt-dlp (`test_signin.py`, now 16 checks: the Direct 401 flow and a Media link that
      needs a sign-in: plain text, button for the video site, saving a login runs the inspection again, a plain
      "not available" failure shows its reason with no tag and no button), `test_media.py` 31, `test_add.py` 33,
      `test_addname.py` 17: all pass. The fake yt-dlp got a `needlogin` link (`fake_ytdlp.cpp`, rebuilt).
    - Desktop picture of the Add dialog (`shots_signin.py`, the `shot` tool): the button sits under "Test the link"
      and opens the form (user, password, Add). Found by this: the button was at the bottom of the dialog, far from
      the error, so it moved up; and a Slint component must be declared before it is used.
    - A56, Debug build only (not the real app): Direct link answering 401 through `adb reverse` to the local test
      server: "Test the link" says the server asks for a login (401), the "Credential settings" button shows, the
      card opens with the site filled in, user and password typed, Add closes the card by itself and the check
      repeats: "OK · 1.0 KB · resumable", button gone. The Instagram post (the owner's own sign-in kept in the Debug
      app) lists "Photo post · 10 files · 10 selected" with JPG rows; "Test the link" on it says the same. Found by
      this: it said "Playlist · 10 videos" for a photo post, fixed to use the photo wording.
    - Found by the tests and fixed: a yt-dlp message with a site tag but no id (`[generic] Unable...`) kept its tag.
    - The owner then picked an Instagram post and a TikTok photo post on the phone himself, saw both as lists and
      downloaded them: all fine (his check, 2026-12-06).
    - Download Engine / "Find files on this page" were shown on the desktop for a link that names a file, and hidden
      on Android by a list of endings written inside the Android dialog. The rule is now one shared function
      (`PageLinks.namesAFile`, used by `engineChoiceShown` and `grabShape`); the Android copy is removed; jvmTest
      `NamesAFileTest` checks every ending the Android list had. Picture of the real Windows window after it: the
      section is gone for a `.bin` link.
    - Windows, real EXE (built fresh: the first "UI built" check had read an old `build.log`, `build.cmd` must be run
      as `.uild.cmd` from the folder): `tests/host/test_shell.py` 8 checks pass (start with a link, bridge, second
      instance); picture of the real window on a hidden desktop with the sign-in popup (`deskrun --script`).
    - Linux in WSL (Ubuntu): `linkDebugSharedLinuxX64` built (about 5 MB of Linux klibs had to be downloaded: the
      offline cache lacked them), the host (Slint) built, the fake yt-dlp rebuilt. corehost: `test_signin` 16,
      `test_media` 31, `test_add` 33, `test_addname` 17 (with `FETCHJET_TORRENT_DLL` set), `test_links` 22: all
      pass. `test_signin` waits for the second inspection now (a fixed 3 s was too short on Linux). Not run: a window
      picture on Linux.
    - Torrent with a login (desktop core, local server, Windows and Linux): `test_signin_torrent.py` (fresh core, 5
      checks): a `.torrent` link that answers 401 says "Sign-in is required to download this file." and offers the
      site's button; with the saved login the file is fetched (the .torrent download uses the saved site logins). A
      first run failed only because the same core had already saved that login. Found by it: a file that is not a
      torrent showed "expected digit in bencoded string"; it shows the existing "Failed to parse torrent metadata"
      now. Note: a link is a torrent only when it ends with `.torrent` (a query after it makes it a Direct link).
    - Media with a login on the phone: covered by the owner's Instagram sign-in (his own check) and `test_signin.py`
      (fake yt-dlp `needlogin`).
    - "Find files on this page" checks what the server will hand over (2026-12-06, owner found it on a Suno page: the
      listed MP4 failed with "The server refused a..." after Download). After the scan every found file (the first
      150) gets a ranged HEAD / GET (`PageFetcher.check`, `FileCheck`); files that answer 401 / 407 (sign-in),
      403 (refused) or 404 / 410 (gone) are taken out of the list, and the note says how many and why
      (`grabNeedLogin`, `grabFilesRefused`, 15 languages). For the 401 ones `SiteGrabUi.signInSite` shows the
      "Credential settings" button (Android `GrabCard`, desktop popup); saving a login runs the page scan again.
      Tests: corehost `test_grab_access.py` (page `/site/gated.html` with an open, a 403 and a 401 file; 8 checks)
    - [x] Sites yt-dlp will never support (Suno, Udio, DRM services; 72 patterns from its own `unsupported.py`, list
      generated by `tools/gen-refused-sites.py` into `RefusedSites.kt`) are refused at once, no network: "Find files
      on this page", "Test the link" and the Media inspection all give the same plain message (DRM: "protected").
      Tests: jvm `RefusedSitesTest`; corehost `test_refused_site.py` (6 checks, fake yt-dlp installed). Windows:
      `test_grab` 75, `test_grab_access` 8, `test_signin` 16, `test_media` 31, `test_add` 33, `test_links` 22 pass.
      The "Retry Inspection" button is gone for these sites (Android, desktop `retryHidden`, iOS unbuilt); installed on the A56.
      on Windows and Linux. Not done: iOS (the button; low priority), a real Suno page (it may answer the check with
      200 and refuse only the real GET: not checked, the scan page needs the network), the 404 / 410 wording (it
      says "refused").
    - `test_grab.py` was stale (it failed 12 checks before this work): it expected one picture of a `srcset`, and
      `PageLinks.allOf` (2.2.0, 27 Nov) lists every candidate, so `50KB.png` shows up next to `300KB.png`. The test
      follows the code now (6 files on depth 1, 7 and 8 on the next levels, Images 3): 75 checks pass on Windows and
      Linux. If listing every `srcset` picture is not wanted, the rule is the thing to change, not the test.
    - Not run: a real login-needing .torrent link on the phone, iOS / iPad (low priority, needs the Mac).
    - **macOS, 2026-12-06 (Mac session, commit `985da72`, scratch home and local test server only, no
      `~/.fetch_jet`, no internet):**
      - Built: `:sharedLogic:compileKotlinMacosArm64`, `:desktopNativeCore:linkDebugSharedMacosArm64` (both
        `-Pfetchjet.nativeDesktop=true`), the fake yt-dlp (`tests/fakes/build.sh`), the Slint host with
        `-DFJ_CORE_KIND=debugShared` in `desktopNative/build-mac-dbg` (not in git).
      - corehost, all pass with the expected counts: `test_signin` 16, `test_signin_torrent` 5 (with
        `FETCHJET_TORRENT_DLL` set to `libfjtorrent.dylib`), `test_grab_access` 8, `test_grab` 75, `test_add` 33,
        `test_addname` 17, `test_links` 22, `test_media` 31. Earlier files: `test_download` 29, `test_launch` 33,
        `test_devices` 43 pass. `test_home` 41 and `test_settings` 101 pass only without `FETCHJET_TORRENT_DLL`
        (with it set, 1 and 8 checks fail because they expect the torrent backend to be missing: not a bug).
      - Real macOS window, steps 1-7 of the handoff: (1) 401 link: red "The server asks for a login (401)", the
        "Credential settings" button, no Download Engine / "Find files" section. (2) popup centered with the site,
        user name, password, Cancel, Add; Add is off until a user name is typed. (3) `site` / `pw`, Add: popup closes
        by itself, check repeats "OK · 1.0 KB · resumable", button gone. (4) `/site/gated.html`: first scan lists 1
        file, note says one needs a sign-in and one is refused, button shown; after `gate` / `pw` the scan repeats
        and lists 2 of 2, only the refused note left. (5) light theme and Arabic: popup centered, nothing clipped,
        mirrored (title and fields right-aligned, buttons swapped). (6) Cmd+Q (menu Quit) and start again: language,
        theme and the saved login (127.0.0.1, user `gate`) are there in Settings > Network; one login per site, so
        the second one replaced `site`. (7) `logs/app.log` has no error lines, no `native-crash.log`.
      - Not checked: Esc and a click outside the popup (a key sent to a background window did not close it; this is
        most likely the test tool, not the app, so it stays open for the owner to press by hand), Return in the
        password field, dark theme popup with Arabic. The passwords were typed by the owner (the tool cannot fill a
        password field).
      - No code changed on the Mac.
  - [ ] X (Twitter)
  - [ ] Pinterest
  - [ ] Reddit (single picture and gallery). Deferred 2026-12-06: Reddit blocks yt-dlp and app requests ("blocked by network security"); see PLAN.md Step 20.
  - [x] YouTube Community posts with images. The owner confirmed that FetchJet displayed and downloaded the images from a real Community post (2026-12-06). The shared yt-dlp plugin routes `/post/` links to the existing photo-post file list. The Android Debug build and JVM tests passed, along with offline extraction checks for single-image and multi-image posts, an alternate renderer, protocol-relative image URLs, and exclusion of video thumbnails.
    - Mixed posts also list attached or explicitly linked YouTube videos alongside photos. Videos use the media engine. Offline tests cover image-only, mixed, video-only, and text-only posts. The owner's mixed post still needs a live retest.
- [ ] For each site that can be read: reuse the TikTok flow (`MediaPlaylist.photoPost`, the same list and texts), link
  detection in the app and the extension (`VIDEO_PAGE`), picture file types from the real answer (not always `.jpg`).
- [ ] Done when: a real post of each added site downloads all its pictures on Windows and Android, and a post that
  can't be read says why. Name in the release notes only the sites that passed.

## 11. X posts and the media size bug (2026-12-06)

- [x] X picture posts: yt-dlp answers "No video could be found" for them; plugin `XPosts.kt` (written next to the TikTok and Instagram ones by `EjsCachePlugin.kt`) reads them as a list; X links (`x.com`, `twitter.com`, `mobile.twitter.com`) are read as a list first (`isXPostUrl`). Test: `tools/test-x-post-plugin.py` (8), jvm `XPostsTest`.
- [x] Bug found on the A56 (owner): an X video hung at 84% and then fell back to yt-dlp after 192 s ("own engine failed: No data for 192s · HTTP 416"). Cause: yt-dlp's `filesize_approx` (431 KB) was passed to the piece downloader as the exact length while the real file was 373,772 bytes, so it asked for bytes past the end. Fix: `ResolvedStream.sizeExact`; an estimate is no longer used as the length (`MediaOwnEngine.kt`, `DirectMediaResolver.kt`), the server is asked. Checked on the A56 debug build: the stuck task finished, file 373,772 bytes, no 416. Shared code, so it also covers iOS and desktop (not run there).

