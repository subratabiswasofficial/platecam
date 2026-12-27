# Working on PlateCam

Context for AI coding tools, and people, new to this code. What the app does for its user is in
[README.md](README.md); this file covers what the code doesn't say by itself.

PlateCam turns a spare Android phone in front of a 3D printer into a camera server. The phone runs for days,
usually on a charger, so **staying alive, staying cool and not leaking the video** matter more than new features.

## Build

JDK 17 and the Android SDK (compileSdk 37). Kotlin, Jetpack Compose, CameraX. One module, `app`.

```
gradlew :app:assembleRelease
```

- The result is `app/build/outputs/apk/release/app-release.apk`: minified, and signed with the local debug key.
  A build from another computer has another key, so it won't install over an existing copy.
- `PlateCam.apk` in the root is the download users get. After a release, copy the new APK over it and raise
  `versionCode` and `versionName` in `app/build.gradle.kts`.
- There are no automated tests. Try changes on a device or emulator; see "Check before you finish".

## Map (`app/src/main/java/com/platecam/`)

| File | Role |
| --- | --- |
| `PlateCam.kt` | App-wide state as `StateFlow`s, saved in preferences: `config`, `share`, `openLink`, `on`, `status` |
| `StreamService.kt` | The foreground service. Owns the camera, both servers, the heat governor and a one-second `tick()` that publishes `status` |
| `YuvJpegEncoder.kt` | Camera YUV to upright JPEG, with no bitmaps and reused buffers |
| `FrameHub.kt` | Latest-frame-wins hand-over from encoder to viewers, and the count of who wants frames |
| `MjpegServer.kt` | The **open link**: web viewer, stream, snapshot, status and control, with no password |
| `ShareServer.kt`, `DigestAuth.kt` | **Share to Workbench**: stream and snapshot behind HTTP Digest login |
| `WifiAddress.kt`, `NetUtils.kt` | This phone's Wi-Fi address; all addresses, including Tailscale |
| `ShareAlerts.kt` | Alerts, the `Watchdog` alarm, and the receiver for reboots, updates and kills |
| `MainActivity.kt` | Permissions, keeping the screen on, dimming |
| `ui/` | `App.kt` (tabs, dim screen), `CameraScreen.kt`, `ViewersScreen.kt`, `SettingsScreen.kt`, `Components.kt`, `Theme.kt`, `Icons.kt`, `Phone.kt` (battery, Wi-Fi, clipboard) |

`app/src/main/assets/index.html` is the web viewer.

How a picture travels: CameraX `ImageAnalysis` -> `StreamService.analyze` -> `YuvJpegEncoder` -> `FrameHub` -> servers and
the preview. The preview shows the same JPEGs that viewers get, on purpose.

## Rules to keep

**Privacy**
- `ShareServer` listens on the phone's Wi-Fi address only. Never bind it to all interfaces, and add no cloud relay or port forwarding.
- Both of its paths answer 401 without a valid Digest login. Usernames and passwords are letters and numbers only.
- `/api/status` needs no password. Never put the login, the share address or the list of viewers in it. That is why
  `ShareConfig` is separate from `StreamConfig`.
- Don't log the login. Copy the full address only with `copySecret`, which hides it from Android's clipboard preview.

**Workbench feed** (another app depends on it)
- `multipart/x-mixed-replace; boundary=frame`, with `Content-Type` and `Content-Length` before each JPEG.
- 1280x720 or smaller, about 10 pictures a second, never more than 5 seconds without one, upright pixels, no embedded thumbnail.
- Port: the first free one from 8080, always skipping the open link's own port. So it is normally 8081.
- At least two viewers at once. Slow viewers skip frames; they never hold up the camera.

**Running for days**
- No allocations per frame in the encoder, and no work for frames nobody wants.
- The camera closes when nobody watches (45 s for the open link, 10 s for sharing alone) and reopens on demand.
- The camera must stay a `camera` foreground service. Android doesn't let an app reopen the camera from the background
  after a kill or reboot, so PlateCam alerts the user instead. Don't try to restart it silently.
- `PlateCam.on` means "the user wants the camera on" and outlives the process. That is how a kill is told apart from Stop.
- Keep `targetSdk` at 36 or lower unless you also add the `ACCESS_LOCAL_NETWORK` permission that 37 needs.

**Screens**
- `design-review/screens/` holds the approved design. Orange (`Accent`) is only for the one main action on a page and the ruler's needle.
- Use the text styles and `pal` colours from `Theme.kt`, never one-off values. Everything works in light and dark, upright and
  sideways, and with large text. Touch targets are at least 48 dp.
- Text fields keep their text in `TextFieldState`. An older version lost letters when they were typed quickly.
- Write for someone who isn't technical: short, plain words that say what to do next.
- `design-review/features.json` lists what the app can do. A redesign must keep all of it.

## Known problem: phones that close the app

OnePlus closes PlateCam a few minutes after the screen is locked, even with a foreground service and with battery limits off.
On a OnePlus with Android 15 (unplugged) it took 3 to 5 minutes. The log names the phone's own cleaner, `com.oplus.athena`:

```
adb shell dumpsys activity exit-info com.platecam     # description=o-kill(...)
adb logcat -d -b events | grep am_kill
```

This is **not solved** for a locked phone. What exists: "Keep the screen on" holds PlateCam in front with a black screen
(it ran 7 minutes that way in the same test), `GuideScreen` lists the phone settings to change, and `Watchdog` raises
an alert after a kill. Still to test: whether those settings, or being on a charger, stop it when the phone is locked.

## Check before you finish

1. The release build works, not only debug: it is minified.
2. The open link's `/stream` and `/snapshot.jpg` work, and the Workbench feed gives 401 without a login and 200 with one.
3. **Stop** closes both ports and frees the camera (`adb shell dumpsys media.camera`).
4. Changed screens look right in light, dark, sideways and at font scale 1.5.
5. The README still matches the app.

`node design-review/review.mjs <screens folder> <report folder>` checks the HTML designs for size, contrast and missing
features. It needs Edge or Chrome, and it doesn't check the app itself.

Never commit real passwords, home network addresses or device names. This repository is public.
