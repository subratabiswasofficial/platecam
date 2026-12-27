# PlateCam

Turn a spare Android phone into a 24/7 print-bed camera. The phone runs its own
small web server and streams MJPEG over Wi-Fi, and over Tailscale from anywhere.
No login needed, plus an optional password-protected feed for the Workbench app.

**Ready-to-install APK:** `PlateCam.apk` (about 1.9 MB, Android 8.0+).

## Setup

1. Copy `PlateCam.apk` to the phone and install it (allow "install unknown apps" when asked).
2. Open PlateCam and tap **Start camera**. Grant the camera and notification permissions.
3. The start screen lists anything that could end a long print's video: no Wi-Fi, no charger, or battery
   limits. Tap a warning to fix it.
4. Install **Tailscale** on the phone and on your other devices, and sign in to the same account.
   The **Viewers** tab then shows a `100.x.y.z:8080` address you can open from anywhere.
5. Put the phone in front of the plate, rear camera facing the bed, plugged into a charger.
6. **Leave PlateCam open and don't press the power button.** After a minute it turns the screen black by
   itself. Double-tap to wake it.

## If the phone closes PlateCam

OnePlus, Oppo, Xiaomi, Samsung and some other phones close apps after the screen locks, even an app that is
streaming with battery limits off. No app can switch that off by itself. PlateCam does this instead:

* **Keep the screen on** (Settings, on by default) keeps PlateCam in front with a black screen, so the
  phone doesn't lock itself while you stream.
* **Settings > Run in the background** lists the phone settings to change.
* If PlateCam is closed anyway, you get an alert, usually within 10 minutes, with a **Start again** button.
  PlateCam also starts again when you open it, and says when it was closed.

## The three tabs

* **Camera:** the whole picture as viewers see it, with zoom, brightness, focus, lamp and front/back camera.
  Tap the picture to lock focus there, hold for auto focus. **Stop** ends every feed, and asks first if
  someone is watching.
* **Viewers:** who may watch (**Share to Workbench** with a password, **Open link** without one), the
  addresses, and who is watching now.
* **Settings:** picture, heat protection, sleep, port, and the phone's temperature and battery.

The app follows the phone's light or dark theme and also works with the phone on its side.

## URLs of the open link (replace the IP with your phone's address)

| What | URL |
| --- | --- |
| Web viewer | `http://PHONE:8080/` |
| MJPEG stream | `http://PHONE:8080/stream` |
| Snapshot | `http://PHONE:8080/snapshot.jpg` |
| mjpg-streamer style (OctoPrint, Mainsail, Fluidd, Home Assistant) | `/?action=stream` and `/?action=snapshot` |
| Status JSON | `/api/status` |
| Control | `/api/control?torch=1`, `zoom=0..1`, `exposure=-n..n`, `focus=x,y` or `focus=auto`, `fps=`, `quality=`, `resolution=480p/720p/1080p`, `camera=front/back` |

The web viewer supports tap to focus, light, zoom, exposure, view rotation, snapshot
download and fullscreen. Keyboard shortcuts: F fullscreen, S snapshot, T light,
R rotate, A auto focus.

## Share to Workbench

A separate, password-protected feed for the Workbench app, reachable on your Wi-Fi only.

1. In the **Viewers** tab, turn on **Share to Workbench**.
2. Choose a username and password (letters and numbers) and tap **Save login**.
3. Tap **Copy address** and paste the address into Workbench. It looks like
   `http://USERNAME:PASSWORD@192.168.x.x:8081/stream`.

* `GET /stream` is MJPEG (`multipart/x-mixed-replace; boundary=frame`) at about 10 fps, up to 1280x720
  (720x1280 when the phone is upright). `GET /snapshot.jpg` is the newest picture. Both need HTTP Digest login.
* **Port:** the first free one from 8080 up, skipping the port set for PlateCam's own viewer (8080 by default),
  so it is normally **8081**. That keeps the address the same whichever you switch on first.
* **Wi-Fi only:** it listens on the phone's Wi-Fi address, not on mobile data or Tailscale.
* **It is separate from the open link**, which has no password. Turn **Open link** off if you want only
  password-protected video. **Stop** on the Camera tab ends both.
* With no viewers the camera turns off after 10 seconds and wakes when Workbench connects.
* PlateCam sends an alert if sharing stops, for example when Wi-Fi drops or the phone restarts. After a
  restart, open PlateCam once to resume; Android doesn't let apps reopen the camera by themselves.
* When the phone overheats, thermal protection lowers this feed too (to 5 fps, or 2 fps at worst).
* Digest login hides the password, but the video itself is not encrypted. Don't forward this port to the internet.

## Built for a phone that is always charging

* **Native YUV to JPEG pipeline.** No RGB conversion and no per-frame bitmaps. Rotation and the
  timestamp are applied during the single copy pass, and every buffer is reused, so the GC stays quiet
  for days. JPEG encoding runs in SIMD-accelerated libjpeg-turbo.
* **Sensor runs only as fast as you stream.** The camera's auto-exposure frame-rate range is locked
  to your chosen fps, so the image signal processor doesn't produce 30 fps that are then thrown away.
* **Camera standby.** With no viewers for 45 s the camera sensor turns off completely. The server
  keeps listening, and the first viewer or snapshot wakes it in about a second.
* **Encode only on demand.** With no viewers the app encodes 1 fps (so snapshots stay fresh) instead
  of the full frame rate.
* **Thermal governor.** Reads Android's thermal status and the battery temperature. At 41 °C it caps
  the stream at 10 fps, at 44 °C at 5 fps / 720p, and at 47 °C at 2 fps / 480p. It steps back up one
  level per minute once the phone has cooled.
* **Stable networking.** A partial wake lock and a Wi-Fi low-latency lock keep the stream from
  stuttering with the screen off.
* **Dim mode.** Black screen at minimum brightness with slowly drifting text: no glare on the
  print and no OLED burn-in.
* **Battery tip:** turn on your phone's own charge limit or battery protection (about 80 %).
  That matters more for battery lifespan than anything an app can do.

## Building from source

Requires JDK 17 and the Android SDK (compileSdk 37).

```
gradlew assembleRelease
```

Output: `app/build/outputs/apk/release/app-release.apk` (signed with the local debug key for sideloading).
