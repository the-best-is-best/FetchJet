# BR-6 private browsing acceptance

BR-6 remains open. The private window is one blank HTTPS tab opened from iOS Browser settings. Search provider, zoom and the attachment review preference come from normal settings. Back navigation exists only inside that WebView. Closing the window, backgrounding the app or losing the web content process ends the session. Closing the window normally returns to settings. There is no private bookmark editor, history chooser, media scan, external-open action, replacement flow or popup exception. A site, keyboard, explicitly copied text and network observers are outside the storage guarantee.

On iOS, a new [nonpersistent website data store](https://developer.apple.com/documentation/webkit/wkwebsitedatastore/nonpersistent%28%29) is required before rendering. The app checks the store, cookie store, initial data records and cookies. It never reuses a private view on a new session. It requests asynchronous deletion on teardown and never deletes normal data. App history and the download review boundary are separately enforced. On Android the current [WebView](https://developer.android.com/reference/android/webkit/WebView) has no supported private constructor. [ProfileStore deletion](https://developer.android.com/reference/androidx/webkit/ProfileStore#deleteProfile(java.lang.String)) can reject loaded or live profiles and leave pending disk cleanup. Android shows an explanation under Restore. Keep private browsing unavailable until a supported ephemeral renderer passes the same checks.

## Portable replay

Use a clean test account on a build machine with the localization submodule, Python Playwright, Chromium and WebKit installed. Set CHROMIUM_BIN if using system Chromium. The Python fixture intercepts synthetic HTTPS requests in Playwright. No real website or account is needed.

```sh
export FJ_PRIVATE_DIR="$(mktemp -d)"
python tests/browser/private_fixture.py
bash gradlew :sharedLogic:jvmTest -Pfetchjet.nativeDesktop=true --no-configuration-cache --tests '*PrivateBrowserTest' --rerun
```

The fixture checks storage and captures a tapped same-origin GET in each engine. Chromium receives an attachment and cancels the download. The Linux WebKit fixture intercepts the GET with 204 because mocked attachment download events are unreliable there. The JVM replay feeds source, target and method into the shared policy. Without the environment variable it uses synthetic inputs. No native delegate or device process runs in these tests.

## Device gate for a future isolated debug install

Use a disposable debug app with a distinct bundle ID, no production data, no real credentials and a controlled HTTPS origin with a valid trusted certificate. Keep normal restoration and attachment review on. Serve the following as /check with no third-party content and Cache-Control: no-store. The endpoint /report.pdf must return HTTP 200, a tiny dummy PDF, Content-Type: application/pdf and Content-Disposition: attachment for both URLs. Include a request inspector that reports **only booleans** for Cookie, Referer and Authorization presence. Disable raw access logging. Use these markers only in the isolated fixture.

```html
<meta charset="utf-8">
<button onclick="seed('NORMAL_41')">Normal</button>
<button onclick="seed('PRIVATE_52')">Private</button>
<pre id="state"></pre>
<a href="/report.pdf?ticket=FJ_PRIVATE_EXPORT_93">Sensitive URL</a>
<a href="/report.pdf">Public URL</a>
<script>
function show() {
  document.getElementById('state').textContent =
    JSON.stringify([document.cookie, localStorage.getItem('fixture')])
}
function seed(marker) {
  document.cookie = 'fixture=' + marker + '; Secure; Path=/; SameSite=Strict; Max-Age=3600'
  localStorage.setItem('fixture', marker)
  show()
}
show()
</script>
```

1. In the ordinary browser, navigate to /check, tap Normal and reload. Verify the normal cookie and localStorage marker. Add a second ordinary page and bookmark. Record the active tab, scroll position, previous pages and sign-in indicator based on the normal cookie.
2. In browser settings open Private browsing. Verify a blank address. Navigate to the same /check and verify both markers are absent. Tap Private and reload. Check both private markers. Visit /check?source=FJ_PRIVATE_SOURCE_72, then another private-only path that serves the fixture without a query. Check Back. Close the only private tab. Verify the normal session, bookmark, history and sign-in are unchanged. Open a new private session and verify both markers, private pages, Back list and typed address are gone. Repeat using a swipe dismissal and backgrounding. Verify the app switcher hides the private page.
3. Repeat with fresh markers. While the private page is in the foreground, terminate **only this disposable debug app** from the debugger without the normal close callback. Relaunch. Verify ordinary tabs and sign-in restore, no private tab or private history appears, and a new private session sees neither marker. Repeat after web content process loss. Test a late response after dismissing the private sheet. No callback may reopen it or start a task.
4. From the marked private source tap Sensitive URL. No review, transfer, fallback, task or pending retry should appear. Search the debug app's decoded saved state, queue including partial and completed tasks, browser history, normal bookmarks, remembered URL, logs and console for the query marker and private source. Verify no occurrence. Inspect decoded metadata even when stored encrypted. Reload and repeat after interruption. An initial private WebView request to the origin may carry that session's own cookie and referrer. It must never cause a second request from the downloader.
5. Tap Public URL. Read the full file URL and warning that the normal URL, task and file can survive closing. Cancel and check no dispatch. Tap again and explicitly open normal review. Verify the private session ends, only the exact file URL transfers, and no task starts automatically. Cancel the normal dialog and check no browser fallback or private page reopens. Repeat and explicitly save the dummy file. The regular task and file may persist. Verify no source URL, cookie, referer, authorization, captured headers, private filename hint, query marker or private history appears in metadata or logs. Check the **downloader** requests separately from the initial WebView GET. Repeat with saved test credentials for this origin and confirm handoff is blocked.
6. Try a different port, redirect, popup, HTTP downgrade, invalid certificate, denied media permission, attachment offers disabled and a stale offer after navigation. No bypass or implicit task is acceptable. Recheck English, Arabic RTL, large text and VoiceOver on the native UI. Record OS, WebKit build, device and results before closing BR-6.
