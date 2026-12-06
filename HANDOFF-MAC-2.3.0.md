# Handoff for the Mac session: test the 2.3.0 changes on macOS

Suggested session name: **FetchJet macOS 2.3.0 test**

Branch `release-2.3.0` (pull it; latest commit `d25c3d6` when this was written). The macOS app is the native
desktop app (Kotlin/Native core + Slint UI + `host/mac/platform_mac.mm`), the same shared code as Windows and
Linux. Windows and Linux were tested already (below), the Mac part is the host, the window and macOS-only
calls. **iOS and iPad have very low priority; leave them unless something here needs them.**

Rules for this session: use a scratch home, never the owner's `~/.fetch_jet`; set `FETCHJET_NO_USAGE_PING=1`
and `FETCHJET_NO_AUTO_DOWNLOADS=1` for every run; use the local test server only (no real downloads, the
internet is expensive); no Co-Authored-By or "Generated with" lines in commits; the owner reads results in
`ROADMAP-2.3.0.md`. Automated Cmd+V does not paste into the macOS app: use the Paste button or press Cmd+V by hand.

## What changed (only what matters for the Mac)

1. **Sign-in step in the Add dialog** (native desktop, no in-app browser, user name + password only). When a
   link's check says the site wants a login (Direct link answering 401, a Media link whose yt-dlp error says
   sign in, a `.torrent` link answering 401, or files found on a page that answer 401) a "Credential settings"
   button shows under "Test the link". It opens a popup (`SignInPopup` in `ui/pages/AddDialog.slint`): site, user,
   password, Cancel / Add. Add saves the login, closes the popup and the check runs again by itself.
2. **Media**: "Test the link" answers from the video inspection; yt-dlp's real error is shown without its
   bug-report text.
3. **Find files on this page** leaves out files the server will not hand over (401 / 403 / 404 / 410) and says
   how many and why; for the 401 ones the sign-in button shows and saving a login runs the scan again.
4. **Download Engine / "Find files" are hidden for a link that names a file** (one shared rule,
   `PageLinks.namesAFile`), as on Android.
5. Instagram post lists (a yt-dlp plugin written next to the TikTok one) and a plainer error for a file that is
   not a torrent.

New strings: `grabNeedLogin`, `grabFilesRefused` (15 languages). `gen.py` was run; generated files are committed.

## Build (from the repository root)

```
./gradlew :sharedLogic:compileKotlinMacosArm64 -Pfetchjet.nativeDesktop=true
./gradlew :desktopNativeCore:linkDebugSharedMacosArm64 -Pfetchjet.nativeDesktop=true
bash desktopNative/tests/fakes/build.sh                 # fake yt-dlp (it has a new "needlogin" link)
# host (Slint): as in desktopNative/README.md / packaging/mac/make-dmg.sh, with -DFJ_CORE_KIND=debugShared
# torrent library for test_signin_torrent.py: desktopNative/torrent/build-mac.sh, then FETCHJET_TORRENT_DLL=<path>
bash desktopNative/tools/testserver/servers.sh start    # local HTTP test server on 18200
```

## Tests to run (corehost, Python 3) and what Windows and Linux got

```
python3 desktopNative/tests/corehost/<name>.py
```

| Test | Expected checks | What it covers |
|---|---|---|
| `test_signin.py` | 16 | Direct 401 flow; Media link that needs sign-in (fake yt-dlp); a plain "not available" failure |
| `test_signin_torrent.py` | 5 | `.torrent` link answering 401; needs `FETCHJET_TORRENT_DLL`; fresh core on purpose |
| `test_grab_access.py` | 8 | page `/site/gated.html`: 401 and 403 files left out, sign-in, files come back |
| `test_grab.py` | 75 | page scan (updated for every `srcset` picture) |
| `test_refused_site.py` | 6 | Suno / DRM link refused at once (needs the fake yt-dlp built) |
| `test_add.py` | 33 | Add dialog |
| `test_addname.py` | 17 | file names (torrent parts need `FETCHJET_TORRENT_DLL`) |
| `test_links.py` | 22 | link list |
| `test_media.py` | 31 | media inspection with the fake yt-dlp |

Also run what the Mac session ran before (`test_download.py`, `test_home.py`, `test_settings.py`,
`test_launch.py`, `test_devices.py`) to see that nothing else moved. Windows and Linux (WSL) passed every row
above; `shots_signin.py` takes pictures of the sign-in step if the `shot` tool exists on the Mac.

## Check by hand in the real macOS window (this is the part nobody could run)

Start the test server, then run the app with a scratch home (`--home`, `--downloads`, `--no-auto-downloads`):

1. Add dialog (the Add download button): paste `http://127.0.0.1:18200/file/1KB.bin?auth=site:pw&key=mac1`,
   press **Test the link**. Expect: red "The server asks for a login (401)", the **Credential settings** button
   under it, and **no** Download Engine / "Find files" section (it is a file link).
2. Press the button: a popup with the site (`http://127.0.0.1:18200`), User name, Password, Cancel, Add. Add is off
   until a user name is typed. Esc and a click outside close it. Return in the password field adds the login when a user name is typed.
3. Type `site` / `pw`, Add: the popup closes by itself and the check repeats: "OK · 1.0 KB · resumable", button gone.
4. Paste `http://127.0.0.1:18200/site/gated.html` (use the Paste button), press **Find files on this page**:
   only the open file stays; the note says one file needs a sign-in and one is refused; the button shows. Save a
   login `gate` / `pw`: the scan repeats and the third file is listed.
5. Window look: popup centered, text not clipped, the dialog scrolls, light and dark theme, and with the
   language set to Arabic (right-to-left: the popup and the button row mirror).
6. Quit with Cmd+Q, start again: the saved login is listed in Settings > Network (Keychain-wrapped secret).
7. No crash entries in the scratch home's `logs/app.log` (and no `native-crash.log`) for these steps.

## Report back

Write the results in `ROADMAP-2.3.0.md` (the "Test round" list in section 10), what failed with the output, and
what was not run. Commit and push to `release-2.3.0`.
