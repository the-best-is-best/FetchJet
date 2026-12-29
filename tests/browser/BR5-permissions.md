# BR-5 · Page permissions

From More → Browser or Add Download → Browser, open the sliders and find Site permissions. Load a trusted HTTPS page first. Request each necessary app permission explicitly, then choose Allow for this page and confirm the resource and exact origin. Return to the page and retry the action. Requesting more system permissions can suspend the app and reset earlier page selections. Grant system access first. A WebView can remember a denial until a new user gesture or fresh load. If needed, reload first, allow again, then tap on the site.

Access is off initially and lives only in the normal renderer. A tab change, new document, app interruption, dismissal, clearing tabs or revocation ends the decision. Revoke all page permissions resets even unused choices. Once a grant reached the engine, leaving or revoking ends the renderer. This can interrupt navigation and lose unsaved forms. Retry follows existing safe tab restoration, without replaying the attempted navigation or submitting a download. Nonrestorable URLs may need re-entry. A site can keep information it already received.

Reset does not erase site storage, cookies, app history, popup or desktop exceptions, system permissions or downloaded files. Clearing tabs still preserves cookies and site preferences. Use system settings to revoke app access. No page decision is serialized. The private session has no normal permission object. Revoke active page permissions before opening a private window.

## Supported surface

- Android hands only explicitly selected video and audio resources to [PermissionRequest](https://developer.android.com/reference/android/webkit/PermissionRequest). Unknown, mixed unsupported and duplicate sets fail as a whole. The app requests only approximate location and uses a [nonretained callback](https://developer.android.com/reference/android/webkit/GeolocationPermissions.Callback). Android supplies the origin and no requesting frame identity. A same-origin frame shares the page origin. No claim of frame isolation or control of sensors outside those APIs.
- iOS checks the main frame, both security origins and native authorization in [WKUIDelegate](https://developer.apple.com/documentation/webkit/wkuidelegate). Media capture and motion requests are denied in private and sign-in views. The ordinary view denies motion. The app adds no location usage string or location prompt. WKUIDelegate has no matching public geolocation decision hook, so the page shows location as unavailable. No private selectors or injected JavaScript permission substitutes. System file choosers and OS prompts outside these delegates are outside this control.
- Both platforms answer WebView requests synchronously. A site never launches the app permission prompt. The separate OS result changes no page permission. Native controls must recheck authorization at point of use. The WebView may internally reuse a grant within its lifetime. Confirm termination and indicators on devices before release.

## Portable verification

Use disposable test directories with the localization submodule, Chromium and Python Playwright available. The fixture uses intercepted HTTPS URLs, synthetic camera and audio, and coordinates 0,0. It does not visit a live site or record media.

```sh
export FJ_SITE_DIR="$(mktemp -d)"
python tests/browser/permissions_fixture.py
bash gradlew :sharedLogic:jvmTest -Pfetchjet.nativeDesktop=true --no-configuration-cache --rerun --tests '*Browser*' --tests '*CapturedHeadersTest'
```

The Chromium checks exercise actual page APIs with Playwright permissions. The JVM suite replays the trace through BrowserRequests, BrowserTabs and BrowserSiteAccess. Neither simulates a native WebView lifecycle. PermissionAdapterCheck.java is an optional Java 21 source launcher test. Give it a classpath containing the compiled Android browser Kotlin classes, JVM shared logic, Kotlin and Ktor dependencies, AndroidX classes and Robolectric android-all. Run `java -cp "$CP" tests/browser/PermissionAdapterCheck.java`. It sends synthetic PermissionRequest instances into the actual Android adapter and shared decision logic.

## Native gate

Use an isolated debug app with synthetic data and a trusted HTTPS fixture at two ports and a sibling host. Do not log URLs, media or coordinates. Serve buttons for audio, video, both, location and stop, with a second page, a cross-origin frame and a same-origin frame. Use virtual test devices or a controlled test bench for media. Display only stream active/ended and permission success/failure.

1. Test both entry points. Before any consent, requests must fail without automatic OS prompts or download review. Check HTTP, invalid TLS, a redirect, a changed port and the sibling frame. No grant may transfer.
2. Explicitly deny OS access, repeat after denial, then allow app access. A separate site decision must still be required. Cancel the origin confirmation, then allow only camera. Audio and combined requests must fail. Allow microphone separately, then retry both. On Android test approximate location with repeated requests, denial, reset and the system location switch off. On iOS verify the unsupported row and no app location request.
3. Navigate, switch tabs, change the URL, interrupt the app, simulate process loss, and clear tabs while a confirmation or OS result is pending. Verify stale results cannot allow access. With an active stream, revoke and check the camera/microphone indicator stops and location watches end. Test dismissal, background, explicit retry, tab restoration and relaunch. Check for renderer teardown crashes, unwanted downloads and replay of sensitive or submitted URLs.
4. Verify cookies, bookmarks, ordinary sign-in and popup choices survive reset. Repeat in an iOS private window after normal access. No normal grants, persistent store or authentication fallback may appear. Repeat the [private checks](BR6.md). Android private mode remains unavailable.
5. Verify English, Arabic and Persian at large sizes, full origin display, TalkBack and VoiceOver, including request, deny, revoke and retry. Verify the system purpose strings in the built iOS bundle. Record OS and renderer versions. BR-5 stays open until native and blocking-list work is verified.
