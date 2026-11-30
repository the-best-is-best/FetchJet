# FetchJet 2.3.0: work list

Written 2026-11-29 (owner's decision), after a look at Prism Download Manager (`FortoGraphy/prism-download-manager`,
Rust + Tauri, MIT; read from its README and source, the app itself was not run).
Legend: [x] done and tested as said, [ ] not done or not tested yet.

## 1. Hugging Face models [ ]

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
- [ ] Release notes `release-notes/2.3.0/` (15 languages).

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
