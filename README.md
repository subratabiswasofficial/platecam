# PlateCam

Turn a spare Android phone into a 24/7 print-bed camera. The phone runs its own
small web server and streams MJPEG over Wi-Fi, and over Tailscale from anywhere.
No login needed.

**Ready-to-install APK:** `PlateCam.apk` (about 1.9 MB, Android 8.0+).

## Setup

1. Copy `PlateCam.apk` to the phone and install it (allow "install unknown apps" when asked).
2. Open PlateCam and tap **Start streaming**. Grant the camera and notification permissions.
3. Tap **Allow** on the "Keep running in the background" card so Android never pauses the stream.
4. Install **Tailscale** on the phone and on your other devices, and sign in to the same account.
   PlateCam then shows a `100.x.y.z:8080` address you can open from anywhere.
5. Put the phone in front of the plate, rear camera facing the bed, plugged into a charger.
   You can lock the screen: streaming continues in the background.

## URLs (replace the IP with your phone's address)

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
