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
