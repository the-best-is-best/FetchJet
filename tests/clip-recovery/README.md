# Clip recovery regression checks

Run from the repository root. Use an isolated test home with an existing local FFmpeg binary. The HLS requests use two local loopback servers and synthetic credentials. No existing task cache is needed.

```powershell
.\gradlew.bat --offline --no-configuration-cache :sharedLogic:jvmTest --tests '*ClipRegressionTest'
.\gradlew.bat --offline --no-configuration-cache -I tests/clip-recovery/host.init.gradle :androidUi:testAndroidHostTest --tests '*ClipActionLifetimeProbe'
```

The host probe uses the Android Compose runtime with default values for Android framework calls. It dispatches the real recovery button event to a simulated screen owner, then disposes the button composition while work is suspended. The two controls verify the screen lifetime and reproduce cancellation for a direct button launch. This isolates the scope lifetime. It does not render TaskDetails. The JVM cancellation tests separately exercise the downloader, including recovery of a legacy task.

## Device checks

Use an isolated English-language test instance with local media tools available. Stage a synthetic retained MP4 in the task temp directory with its original clip start, end and byte count. Restore a paused media task with the corresponding retained state after process restart. Open its details so that Check saved clip is visible. Use a fresh task for each flow.

| Flow | Source and local section from ClipCutTest | Retained state |
| --- | --- | --- |
| bounded | silentFractionalSection, 30000/1001 fps and silent Opus, 1 to 6 seconds | BOUNDED |
| trim | silentRetainedClipRecovery, 30 fps with three B frames, 2.5 to 8.5 seconds | TRIM_READY |

Set APP_ID to the installed test bundle ID. For example, the Android debug ID is com.michelle.raouf.fetch_jet.debug.

```powershell
maestro test -e APP_ID=$env:APP_ID tests/clip-recovery/bounded.yaml
maestro test -e APP_ID=$env:APP_ID tests/clip-recovery/trim.yaml
```

Both flows tap Check only. A timeout before the second action indicates that the recovery transition needs investigation. Only after that action appears can a missing warning or measured timing be attributed to presentation. Inspect the full details screen for offscreen text before diagnosing a failed visibility assertion. The flows do not launch the app, clear data, save or trim a clip.
