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
| `PlateCam.kt` | App-wide state as `StateFlow`s, saved in preferences: `config`, `login`, `linked`, `away`, `sendHome`, `homeCameras`, `offAt`, `on`, `status` |
| `State.kt` | The kinds of state: `StreamConfig`, `Login`, `StreamStatus` and their choices |
| `StreamService.kt` | The foreground service. Owns the camera, the server, the heat governor and a one-second `tick()` that publishes `status` |
| `YuvJpegEncoder.kt` | Camera YUV to upright JPEG, with no bitmaps and reused buffers |
| `Pace.kt` | Which frames to take, so the speed is right whatever the sensor does |
| `FrameHub.kt` | Latest-frame-wins hand-over from encoder to viewers, and who wants frames |
| `WorkbenchServer.kt`, `DigestAuth.kt` | The only server: stream, snapshot, status and control, all behind HTTP Digest login |
| `Remote.kt` | What Workbench can change and what the status tells it |
| `HomeCameras.kt` | Passes ESP32 home cameras on to Workbench: one port each on the Tailscale address, bytes untouched |
| `HomeNetwork.kt` | The home Wi-Fi: finds `.local` names and connects from the Wi-Fi address. Don't bind to the `Network`: Tailscale forbids it (EPERM) |
| `Qr.kt` | Draws the code that Workbench scans: `platecam://user:password@address:port` |
| `OwnAddress.kt` | This phone's own address on Wi-Fi, and on Tailscale |
| `Alerts.kt` | Alerts, the `Watchdog` alarm, and the receiver for reboots, updates and kills |
| `MainActivity.kt` | Permissions, keeping the screen on, dimming |
| `ui/` | `App.kt` (tabs, dim screen), `CameraScreen.kt`, `WorkbenchScreen.kt` (code, login), `SettingsScreen.kt`, `Components.kt`, `Theme.kt`, `Icons.kt`, `Phone.kt` (battery, Wi-Fi) |

How a picture travels: CameraX `ImageAnalysis` -> `StreamService.analyze` -> `YuvJpegEncoder` -> `FrameHub` -> server and
the preview. The preview shows the same JPEGs that Workbench gets, on purpose.

## Rules to keep

**Privacy**
- The Workbench iPhone app is the only client. Add no stream, page or address that works without the login.
- `WorkbenchServer` listens on one address and answers only peers from that network. There is one for the phone's Wi-Fi address and,
  only if the user turned on "Watch away from home", one for its Tailscale address (100.64.0.0/10 on a VPN). Both close without Wi-Fi.
  Never bind to all interfaces, and add no cloud relay, router port forwarding or other VPN.
- `HomeCameras` is the one thing that reaches further than this phone. Keep it narrow: only while the user has "Send home cameras" on,
  only on the Tailscale address (ports 8101 to 8119), only for cameras Workbench asked for behind the login, only on the home
  network, and only if what answers there asks for the ESP32 program's own login (`REALM`). The ESP32 checks its password itself.
  This phone must never ask for it, see it or store it, and must not change what passes through.
- Every path answers 401 without a valid Digest login. Usernames and passwords are letters and numbers only.
- Never put the login or who is watching in `/api/status`. That is why `Login` is separate from `StreamConfig`.
- Don't log the login, and don't log the text of the code: it contains the password.

**What Workbench depends on** (changing any of this breaks the iPhone app)
- `/stream` is `multipart/x-mixed-replace; boundary=frame`, with `Content-Type` and `Content-Length` before each JPEG.
  Upright pixels, no embedded thumbnail, never more than 5 seconds without a picture.
- The names and values in `Remote.kt`, and the shape of the code's text. Adding a field is safe; renaming one isn't.
- `power` in the status and in `/api/control`: 0 lets go of the camera while PlateCam and its server keep running, 1 takes it again.
  Meanwhile `/stream` and `/snapshot.jpg` answer 503 at once.
- `/api/home-camera` answers `state`: `ready` (with `port`), `off`, `home`, `unreachable`, `refused` or `removed`.
- Changes need POST. Values PlateCam doesn't understand are ignored.
- Port: the first free one from 8081.
- At least two connections at once: Workbench opens a new one before it lets go of the old. Slow ones skip frames; they never hold up the camera.
- Settings are changed from both phones, so the screens here must follow `config` and never keep a copy.

**Running for days**
- No allocations per frame in the encoder, and no work for frames nobody wants.
- The camera closes when nobody watches (after 10 s) and reopens on demand.
- The camera must stay a `camera` foreground service. Android doesn't let an app reopen the camera from the background
  after a kill or reboot, so PlateCam alerts the user instead. Don't try to restart it silently.
- `PlateCam.offAt` means Workbench turned only the camera off. The service stays, because it couldn't come back by itself. Nothing
  may open the camera or raise a camera alert until it's 0 again.
- `PlateCam.on` means "the user wants PlateCam running" and outlives the process. That is how a kill is told apart from Stop.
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
2. `/stream`, `/snapshot.jpg` and `/api/status` give 401 without a login and 200 with one, and `/api/control` changes the camera.
3. With "Watch away from home" on, the same holds at the Tailscale address; off, that address refuses connections.
   With "Send home cameras" on, an ESP32 camera shows in Workbench away from home; off, its port is closed.
4. **Stop** closes the port and frees the camera (`adb shell dumpsys media.camera`).
5. Changed screens look right in light, dark, sideways and at font scale 1.5.
6. The README still matches the app.

`node design-review/review.mjs <screens folder> <report folder>` checks the HTML designs for size, contrast and missing
features. It needs Edge or Chrome, and it doesn't check the app itself.

Never commit real passwords, home network addresses or device names. This repository is public.
