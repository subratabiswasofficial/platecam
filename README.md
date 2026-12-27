# PlateCam

Turn a spare Android phone into a 24/7 print-bed camera for the **Workbench** iPhone app. Workbench shows
the live picture and controls the camera: on and off, light, zoom, brightness, focus, resolution, frame rate, rotation.
It can also bring your ESP32 home cameras to Workbench while you're away.
Nothing else can watch: everything needs a login, and it works on your own Wi-Fi, plus your Tailscale if you turn that on.

**Ready-to-install APK:** `PlateCam.apk` (about 1.9 MB, Android 8.0+).

## Setup

1. Copy `PlateCam.apk` to the phone and install it (allow "install unknown apps" when asked).
2. Open PlateCam and tap **Start camera**. Grant the camera and notification permissions.
3. The start screen lists anything that could end a long print's video: no Wi-Fi, no charger, or battery
   limits. Tap a warning to fix it.
4. Put the phone in front of the plate, rear camera facing the bed, plugged into a charger.
5. On the iPhone, on the same Wi-Fi, open Workbench, then **3D Printer**, and scan the code on PlateCam's
   **Workbench** tab. You can also type in the address, username and password shown under it.
6. **Leave PlateCam open and don't press the power button.** After a minute it turns the screen black by
   itself. Double-tap to wake it.

**Coming from version 1.2?** Uninstall it first: this download has a new signature, so Android won't install it over the old one.
That deletes the old settings and login, so scan the code in Workbench again. The stream without a password
and the web page are gone. The picture starts at 640 x 480, 20 per second.

## Watch away from home

1. Install **Tailscale** on this phone and on the iPhone, sign in to the same account and connect both.
2. In PlateCam's **Workbench** tab, turn on **Watch away from home**. The code then holds this phone's Tailscale address.
3. Scan it once in Workbench. That address works at home too, as long as both phones have Tailscale on.

* To keep Tailscale connected on this phone, turn on **Always-on VPN** for it in Android's VPN settings.
* The video uses mobile data on the iPhone: at 640 x 480 and 20 per second, roughly 1.5 to 3.5 GB an hour. A lower frame rate uses less.
* A phone runs one VPN at a time, so Tailscale can't be on together with another one.

## See your home cameras away from home

This phone can pass Workbench's **ESP32 cameras** on, because it's at home and on your Tailscale.

1. Set up **Watch away from home** above.
2. Turn on **Send home cameras** under it. It's off until you do.
3. In Workbench, open a home camera and turn on **Watch away from home** there.

* The camera still checks its own username and password. PlateCam never gets them and saves no video.
* Each camera gets a port from 8101 to 8119 on this phone's Tailscale address. Only your Tailscale devices reach it, not the internet.
* It works while the printer camera is off, but not after **Stop**. Up to eight cameras.
* At home, Workbench goes straight to the camera.

## If the phone closes PlateCam

OnePlus, Oppo, Xiaomi, Samsung and some other phones close apps after the screen locks, even an app that is
streaming with battery limits off. No app can switch that off by itself. PlateCam does this instead:

* **Keep the screen on** (Settings, on by default) keeps PlateCam in front with a black screen, so the
  phone doesn't lock itself while you stream.
* **Settings > Run in the background** lists the phone settings to change.
* If PlateCam is closed anyway, you get an alert, usually within 10 minutes, with a **Start again** button.
  PlateCam also starts again when you open it, and says when it was closed.

## The three tabs

* **Camera:** the whole picture as Workbench gets it, with zoom, brightness, focus, lamp and front/back camera.
  Tap the picture to lock focus there, hold for auto focus. **Stop** turns the camera off, and asks first if
  Workbench is watching. When Workbench turned the camera off, **Turn on camera** is here too.
* **Workbench:** the code to scan, whether Workbench is watching, **Watch away from home**, **Send home cameras** and **Change login**. A new login disconnects
  Workbench until you scan the new code.
* **Settings:** picture, heat protection, sleep, and the phone's temperature and battery.

The app follows the phone's light or dark theme and also works with the phone on its side.

## What Workbench uses

The address is `http://PHONE:8081`, or the next free port up to 8099. Every request needs HTTP Digest login.

| What | Request |
| --- | --- |
| Live picture, MJPEG (`multipart/x-mixed-replace; boundary=frame`) | `GET /stream` |
| Newest picture | `GET /snapshot.jpg` |
| Status and what this phone can do, as JSON | `GET /api/status` |
| Change something; answers with the new status | `POST /api/control?...` |
| Pass an ESP32 camera on, or stop that | `POST /api/home-camera?id=...&name=...&address=...` or `id=...&remove=1` |

`/api/control` takes `power=0` or `1` (camera off or on), `torch=1`, `zoom=1.4` (times), `exposure=-2`, `focus=x,y` (0 to 1) or `focus=auto`,
`fps=5/10/15/20/30`, `resolution=480p/720p/1080p`, `camera=front/back`, `orientation=AUTO/R0/R90/R180/R270` and
`timestamp=1`.

* **Where it listens:** on the phone's Wi-Fi address and, with **Watch away from home** on, its Tailscale address. Never on
  mobile data or another VPN, and only while the phone is on Wi-Fi. Each answers only devices from its own network.
* Workbench can turn the camera off and on while PlateCam runs. It can't start PlateCam after **Stop**, a restart or a kill. Android only allows that on the phone itself.
* PlateCam sends an alert if the video stops, for example when Wi-Fi drops or the phone restarts.
* The login itself is never sent as plain text, but the video isn't encrypted. Don't forward this port to the internet.

## Built for a phone that is always charging

* **Native YUV to JPEG pipeline.** No RGB conversion and no per-frame bitmaps. Rotation and the
  timestamp are applied during the single copy pass, and every buffer is reused, so the GC stays quiet
  for days. JPEG encoding runs in SIMD-accelerated libjpeg-turbo.
* **Sensor runs only as fast as you stream.** The camera's auto-exposure frame-rate range is locked
  to your chosen fps, so the image signal processor doesn't produce 30 fps that are then thrown away.
* **Camera standby.** With nobody watching for 10 s the camera sensor turns off completely. The server
  keeps listening, and Workbench wakes it in about a second.
* **Encode only on demand.** With nobody watching the app encodes 1 fps (so snapshots stay fresh) instead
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
