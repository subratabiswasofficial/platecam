package com.platecam

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.camera.core.TorchState
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class StreamService : LifecycleService(), WorkbenchServer.Handler, CameraControls {

    companion object {
        private const val TAG = "PlateCam"
        private const val CHANNEL = "stream"
        private const val NOTIF_ID = 42
        private const val ACTION_STOP = "com.platecam.STOP"
        private const val STANDBY_AFTER_MS = 10_000L
        private const val IDLE_INTERVAL_MS = 1_000L
        private const val THERMAL_COOLDOWN_MS = 60_000L
        // The first one is where versions up to 1.2 shared with Workbench, so a saved address still works.
        private val PORTS = 8081..8099
        private const val CAMERA_RETRY_MS = 10_000L
        private const val CAMERA_STALLED_MS = 10_000L
        private const val ALERT_AFTER_MS = 8_000L
        private const val SHOW_AFTER_MS = 3_000L // don't flash a warning while things start up
        private const val ALIVE_EVERY_MS = 120_000L

        @Volatile var instance: StreamService? = null
            private set

        /** Turns the camera on, so that Workbench can watch and control it. */
        fun start(ctx: Context) {
            PlateCam.setOn(true)
            ContextCompat.startForegroundService(ctx, Intent(ctx, StreamService::class.java))
        }

        /** Turns everything off. The login is remembered for the next start. */
        fun stop(ctx: Context) {
            PlateCam.setOn(false)
            Watchdog.cancel(ctx)
            ctx.stopService(Intent(ctx, StreamService::class.java))
        }
    }

    private data class Effective(val resolution: Resolution, val fps: Int, val quality: Int)
    private data class BindKey(val front: Boolean, val resolution: Resolution, val fps: Int)

    private val main = Handler(Looper.getMainLooper())
    private val encodeExecutor = Executors.newSingleThreadExecutor { r ->
        Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY); r.run() }, "platecam-encoder")
    }
    private val encoder = YuvJpegEncoder()
    private lateinit var power: PowerManager

    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var analysis: ImageAnalysis? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val wifiLocks = mutableListOf<WifiManager.WifiLock>()
    private var orientationListener: OrientationEventListener? = null

    private var started = false
    private var startedAt = 0L
    @Volatile private var cameraActive = false
    private var boundKey: BindKey? = null
    private var lastDemandAt = 0L
    @Volatile private var error: String? = null

    // Desired camera controls; re-applied after a re-bind or after standby.
    @Volatile private var wantTorch = false
    @Volatile private var wantLinearZoom = 0f
    @Volatile private var wantExposure = 0
    @Volatile private var focusLocked = false

    @Volatile private var deviceRotation = Surface.ROTATION_0
    @Volatile private var lastRotationDegrees = 0

    // Encoder pacing and stats (encoder thread / main thread).
    private val pace = Pace()
    private val frameCounter = AtomicInteger()
    private var lastTickAt = 0L
    private var lastBytes = 0L
    private var notifKey = ""

    // Thermal governor.
    @Volatile private var tier = ThermalTier.NORMAL
    private var lowerSince = 0L
    @Volatile private var eff = Effective(Resolution.SD, 20, 70)

    // Serving Workbench (main thread unless noted).
    private lateinit var wifi: OwnAddress
    private lateinit var tailscale: OwnAddress
    private var server: WorkbenchServer? = null
    private var awayServer: WorkbenchServer? = null
    private val home = HomeNetwork()
    private val homeCameras = HomeCameras(home, { PlateCam.homeCameras.value }, PlateCam::setHomeCameras)
    private var serverError: String? = null
    private var problemSince = 0L
    private var alerted = false
    @Volatile private var lastImageAt = 0L
    private var bindFailed = false
    private var lastBindAt = 0L
    private var lastAliveAt = 0L

    override fun onCreate() {
        super.onCreate()
        power = getSystemService(PowerManager::class.java)
        wifi = OwnAddress(this, OwnAddress.Kind.WIFI, main) { updateServers() }
        tailscale = OwnAddress(this, OwnAddress.Kind.TAILSCALE, main) { updateServers() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) {
            PlateCam.setOn(false)
            Watchdog.cancel(this)
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent == null) {
            // The phone killed PlateCam and Android brought the service back. Since Android 11 a
            // service started this way gets no camera, so onDestroy tells the user instead.
            if (!PlateCam.on.value || Build.VERSION.SDK_INT >= 30 || runCatching { goForeground() }.isFailure) {
                stopSelf()
                return START_NOT_STICKY
            }
        }
        try {
            goForeground()
        } catch (t: Throwable) {
            Log.e(TAG, "startForeground failed", t)
            if (!started) {
                PlateCam.status.value = StreamStatus(error = "Could not start: ${t.message}")
                stopSelf()
                return START_NOT_STICKY
            }
        }
        PlateCam.setOn(true) // also when started from the "Start again" button of an alert
        if (!started) begin()
        // Sticky, so that a kill is noticed.
        return START_STICKY
    }

    private fun begin() {
        started = true
        instance = this
        startedAt = System.currentTimeMillis()
        lastDemandAt = SystemClock.elapsedRealtime()
        lastTickAt = lastDemandAt
        eff = effective(PlateCam.config.value)
        Alerts.clear(this)
        acquireLocks()
        updateOrientationListener(PlateCam.config.value)
        FrameHub.demandListener = {
            main.post {
                lastDemandAt = SystemClock.elapsedRealtime()
                if (started && !cameraActive && provider != null && isCameraOn) { error = null; bindCamera() }
            }
        }
        startCamera()
        wifi.start()
        tailscale.start()
        lifecycleScope.launch { PlateCam.config.collect { onConfig(it) } }
        lifecycleScope.launch { PlateCam.login.collect { updateServers() } }
        lifecycleScope.launch { PlateCam.away.collect { updateServers() } }
        lifecycleScope.launch { PlateCam.sendHome.collect { updateServers() } }
        lifecycleScope.launch { PlateCam.offAt.collect { onPower() } }
        lifecycleScope.launch {
            while (isActive) { tick(); delay(1_000) }
        }
    }

    override fun onDestroy() {
        instance = null
        started = false
        wifi.stop()
        tailscale.stop()
        FrameHub.demandListener = null
        orientationListener?.disable()
        server?.stop()
        server = null
        awayServer?.stop()
        awayServer = null
        homeCameras.stop()
        runCatching { provider?.unbindAll() }
        encodeExecutor.shutdown()
        runCatching { wakeLock?.release() }
        wifiLocks.forEach { runCatching { it.release() } }
        FrameHub.clear()
        PlateCam.status.value = StreamStatus(error = PlateCam.status.value.error.takeIf { startedAt == 0L })
        Watchdog.cancel(this)
        if (PlateCam.on.value) Alerts.stopped(this) else Alerts.clear(this)
        super.onDestroy()
    }

    // ---------------------------------------------------------------- setup

    private fun goForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Live stream", NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
                description = "Shown while PlateCam is serving the camera"
            }
        )
        val type = if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA else 0
        ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(false), type)
    }

    private fun buildNotification(watched: Boolean) = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_stat_cam)
        .setColor(0xFFF26100.toInt())
        .setContentTitle(
            when {
                !isCameraOn -> "Camera off, ready for Workbench"
                !cameraActive -> "Camera asleep, ready for Workbench"
                watched -> "Workbench is watching"
                else -> "Camera on"
            }
        )
        .setContentText(
            server?.let { if (awayServer != null) "On this Wi-Fi and your Tailscale" else "On this Wi-Fi only · ${it.host}:${it.port}" } ?: "Waiting for Wi-Fi…"
        )
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .setContentIntent(
            PendingIntent.getActivity(
                this, 0, Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        )
        .addAction(
            0, "Stop",
            PendingIntent.getService(
                this, 1, Intent(this, StreamService::class.java).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        )
        .build()

    private fun refreshNotification(force: Boolean = false) {
        val watched = FrameHub.isWatched()
        val key = "$watched|$cameraActive|$isCameraOn|${server?.host}:${server?.port}|${awayServer != null}"
        if (!force && key == notifKey) return
        notifKey = key
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(watched)) }
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireLocks() {
        // CPU stays awake so the server answers even with the screen off.
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PlateCam:stream").apply {
            setReferenceCounted(false); acquire()
        }
        // Stop the Wi-Fi radio from napping between frames (the phone is on the charger).
        val wifi = applicationContext.getSystemService(WifiManager::class.java) ?: return
        @Suppress("DEPRECATION")
        runCatching { wifiLocks += wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "PlateCam:wifi") }
        if (Build.VERSION.SDK_INT >= 29) {
            runCatching { wifiLocks += wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "PlateCam:wifi-ll") }
        }
        wifiLocks.forEach { it.setReferenceCounted(false); runCatching { it.acquire() } }
    }

    /** Opens, moves or closes both servers to match the login, the addresses and the user's wish. Cheap when nothing changed. */
    private fun updateServers() {
        if (!started) return
        val ip = wifi.current
        home.ownAddress = ip
        server = serve(server, ip)
        serverError = if (ip != null && server == null) "Could not open a port between ${PORTS.first} and ${PORTS.last}." else null
        // Without Wi-Fi, Tailscale would send the video over mobile data.
        awayServer = serve(awayServer, tailscale.current.takeIf { ip != null && PlateCam.away.value })
        homeCameras.update(awayServer?.host?.takeIf { PlateCam.sendHome.value })
    }

    /** The server for this address: the current one if it still fits, a new one, or none. */
    private fun serve(cur: WorkbenchServer?, ip: String?): WorkbenchServer? {
        val login = PlateCam.login.value
        if (ip != null && cur != null && cur.isRunning && cur.host == ip && cur.login === login) return cur
        cur?.stop()
        if (ip == null) return null
        for (port in PORTS) {
            try {
                return WorkbenchServer(ip, port, login, this).also { it.start() }
            } catch (e: IOException) {
                Log.w(TAG, "port $port: ${e.message}")
            }
        }
        return null
    }

    private fun problem(now: Long): String? = when {
        wifi.current == null -> "Wi-Fi is disconnected."
        server?.isRunning != true -> serverError ?: "Workbench can’t connect."
        !FrameHub.isWatched() || !isCameraOn -> null
        bindFailed -> "The camera could not be opened."
        cameraActive && now - lastImageAt > CAMERA_STALLED_MS -> "The camera stopped sending pictures. Another app may be using it."
        else -> null
    }

    /** Alerts once when Workbench has had no picture for a few seconds, and withdraws it on recovery. */
    private fun checkProblem(now: Long): String? {
        val problem = problem(now)
        if (problem == null) {
            problemSince = 0L
            if (alerted) { alerted = false; Alerts.clear(this) }
        } else {
            if (problemSince == 0L) problemSince = now
            if (!alerted && now - problemSince > ALERT_AFTER_MS) {
                alerted = true
                Alerts.show(this, "Workbench lost the picture", "$problem PlateCam keeps trying.")
            }
        }
        return problem
    }

    private fun updateOrientationListener(cfg: StreamConfig) {
        // Only run the accelerometer when Auto orientation actually needs it.
        if (cfg.orientation != Orientation.AUTO) {
            orientationListener?.disable()
            return
        }
        val l = orientationListener ?: object : OrientationEventListener(this, SensorManager.SENSOR_DELAY_NORMAL) {
            override fun onOrientationChanged(o: Int) {
                if (o == ORIENTATION_UNKNOWN) return
                val m = (o + 45) % 90
                if (m < 10 || m > 80) return // dead-band near sector edges, no flip-flopping
                val r = when (o) {
                    in 45..134 -> Surface.ROTATION_270
                    in 135..224 -> Surface.ROTATION_180
                    in 225..314 -> Surface.ROTATION_90
                    else -> Surface.ROTATION_0
                }
                if (r != deviceRotation) { deviceRotation = r; applyRotation() }
            }
        }.also { orientationListener = it }
        if (l.canDetectOrientation()) l.enable()
    }

    private fun targetRotation(cfg: StreamConfig) = when (cfg.orientation) {
        Orientation.AUTO -> deviceRotation
        Orientation.R0 -> Surface.ROTATION_0
        Orientation.R90 -> Surface.ROTATION_90
        Orientation.R180 -> Surface.ROTATION_180
        Orientation.R270 -> Surface.ROTATION_270
    }

    private fun applyRotation() {
        analysis?.targetRotation = targetRotation(PlateCam.config.value)
    }

    // ---------------------------------------------------------------- camera

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                provider = future.get()
                bindCamera()
            } catch (t: Throwable) {
                bindFailed = true
                error = "Camera unavailable: ${t.message}"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun bindCamera() {
        val p = provider ?: return
        if (!started || !isCameraOn) return
        lastBindAt = SystemClock.elapsedRealtime()
        lastImageAt = lastBindAt
        val cfg = PlateCam.config.value
        val e = effective(cfg)
        eff = e
        val selector = if (cfg.front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        try {
            p.unbindAll()
            val info = selector.filter(p.availableCameraInfos).firstOrNull()
                ?: throw IllegalStateException(if (cfg.front) "This phone has no front camera" else "No back camera found")

            val builder = ImageAnalysis.Builder()
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setAspectRatioStrategy(
                            if (e.resolution.wide) AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
                            else AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
                        )
                        .setResolutionStrategy(
                            ResolutionStrategy(
                                Size(e.resolution.width, e.resolution.height),
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
                            )
                        )
                        .build()
                )
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                .setTargetRotation(targetRotation(cfg))

            // Run the sensor no faster than we stream: fewer readouts = less ISP work and heat.
            pickFpsRange(info, e.fps)?.let {
                Camera2Interop.Extender(builder).setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it)
            }

            val a = builder.build()
            a.setAnalyzer(encodeExecutor, ::analyze)
            val cam = p.bindToLifecycle(this, selector, a)
            analysis = a
            camera = cam
            cameraActive = true
            bindFailed = false
            focusLocked = false
            error = null
            boundKey = BindKey(cfg.front, e.resolution, e.fps)
            lastDemandAt = SystemClock.elapsedRealtime()

            if (wantTorch && cam.cameraInfo.hasFlashUnit()) cam.cameraControl.enableTorch(true)
            if (wantLinearZoom > 0f) cam.cameraControl.setLinearZoom(wantLinearZoom)
            val es = cam.cameraInfo.exposureState
            if (wantExposure != 0 && es.isExposureCompensationSupported) {
                cam.cameraControl.setExposureCompensationIndex(wantExposure.coerceIn(es.exposureCompensationRange.lower, es.exposureCompensationRange.upper))
            }
        } catch (t: Throwable) {
            Log.e(TAG, "bind failed", t)
            bindFailed = true
            cameraActive = false
            camera = null
            analysis = null
            boundKey = null
            error = t.message ?: "Camera failed to start"
        }
        refreshNotification(force = true)
    }

    private fun unbindCamera() {
        runCatching { provider?.unbindAll() }
        camera = null
        analysis = null
        cameraActive = false
        boundKey = null
        refreshNotification(force = true)
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun pickFpsRange(info: CameraInfo, fps: Int): Range<Int>? = runCatching {
        val ranges = Camera2CameraInfo.from(info)
            .getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?: return null
        // Lowest ceiling that still reaches the target; a low floor lets AE use longer
        // exposures in a dim enclosure instead of cranking up noisy gain.
        ranges.filter { it.upper >= fps }.minWithOrNull(compareBy<Range<Int>>({ it.upper }, { it.lower }))
    }.getOrNull()

    private fun analyze(image: ImageProxy) {
        try {
            val now = SystemClock.elapsedRealtime()
            lastImageAt = now
            val e = eff
            // With nobody watching, one picture a second is enough to have a fresh one ready.
            val step = if (FrameHub.hasDemand()) 1000L / e.fps.coerceIn(1, 60) else IDLE_INTERVAL_MS
            if (!pace.isDue(now, step)) return // drop without touching pixels
            pace.used(now, step)
            val rot = image.imageInfo.rotationDegrees
            lastRotationDegrees = rot
            encoder.load(image, rot, PlateCam.config.value.timestamp)
            encoder.jpeg(e.quality).let { FrameHub.publish(it.jpeg, it.width, it.height) }
            frameCounter.incrementAndGet()
        } catch (t: Throwable) {
            Log.w(TAG, "encode failed", t)
        } finally {
            image.close()
        }
    }

    // ---------------------------------------------------------------- governor

    private fun effective(cfg: StreamConfig): Effective {
        val t = if (cfg.thermalGuard) tier else ThermalTier.NORMAL
        val cap = when (t) {
            ThermalTier.NORMAL -> Int.MAX_VALUE
            ThermalTier.WARM -> 10
            ThermalTier.HOT -> 5
            ThermalTier.CRITICAL -> 2
        }
        return Effective(
            resolution = when (t) {
                ThermalTier.NORMAL, ThermalTier.WARM -> cfg.resolution
                ThermalTier.HOT -> minOf(cfg.resolution, Resolution.HD)
                ThermalTier.CRITICAL -> Resolution.SD
            },
            fps = minOf(cfg.fps, cap),
            quality = when (t) {
                ThermalTier.NORMAL -> cfg.quality
                ThermalTier.WARM -> maxOf(40, cfg.quality - 10)
                ThermalTier.HOT -> minOf(cfg.quality, 60)
                ThermalTier.CRITICAL -> minOf(cfg.quality, 50)
            },
        )
    }

    private fun updateThermal(tempC: Float, now: Long) {
        val bySensor = if (Build.VERSION.SDK_INT >= 29) {
            when (power.currentThermalStatus) {
                PowerManager.THERMAL_STATUS_NONE, PowerManager.THERMAL_STATUS_LIGHT -> ThermalTier.NORMAL
                PowerManager.THERMAL_STATUS_MODERATE -> ThermalTier.WARM
                PowerManager.THERMAL_STATUS_SEVERE -> ThermalTier.HOT
                else -> ThermalTier.CRITICAL
            }
        } else ThermalTier.NORMAL
        // Battery temperature matters most for a phone that never leaves the charger.
        val byBattery = when {
            tempC <= 0f -> ThermalTier.NORMAL
            tempC >= 47f -> ThermalTier.CRITICAL
            tempC >= 44f -> ThermalTier.HOT
            tempC >= 41f -> ThermalTier.WARM
            else -> ThermalTier.NORMAL
        }
        val target = maxOf(bySensor, byBattery)
        when {
            target > tier -> { tier = target; lowerSince = 0L } // heat up immediately
            target < tier -> {                                  // cool down slowly, one step at a time
                if (lowerSince == 0L) lowerSince = now
                else if (now - lowerSince > THERMAL_COOLDOWN_MS) {
                    tier = ThermalTier.entries[tier.ordinal - 1]
                    lowerSince = now
                }
            }
            else -> lowerSince = 0L
        }
    }

    // ---------------------------------------------------------------- loop

    private fun onConfig(cfg: StreamConfig) {
        if (!started) return
        val e = effective(cfg)
        eff = e
        if (provider != null) {
            if (cameraActive && BindKey(cfg.front, e.resolution, e.fps) != boundKey) bindCamera()
            else if (!cameraActive && error != null) { error = null; bindCamera() }
        }
        updateOrientationListener(cfg)
        applyRotation()
    }

    private fun tick() {
        if (!started) return
        val now = SystemClock.elapsedRealtime()
        val dt = (now - lastTickAt).coerceAtLeast(1L)
        lastTickAt = now
        val fps = frameCounter.getAndSet(0) * 1000f / dt
        val bytes = FrameHub.bytesSent.get()
        val kbps = (bytes - lastBytes) * 8f / dt
        lastBytes = bytes

        val bi = ContextCompat.registerReceiver(
            this, null, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED
        )
        val level = bi?.let {
            val l = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val s = it.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (l >= 0 && s > 0) l * 100 / s else -1
        } ?: -1
        val tempC = (bi?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
        val charging = (bi?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0

        val cfg = PlateCam.config.value
        updateThermal(tempC, now)
        val e = effective(cfg)
        eff = e

        if (provider != null && isCameraOn) {
            if (cameraActive && BindKey(cfg.front, e.resolution, e.fps) != boundKey) bindCamera()
            val demand = FrameHub.hasDemand()
            if (demand) lastDemandAt = now
            if (cfg.standby && cameraActive && !demand && now - lastDemandAt > STANDBY_AFTER_MS) unbindCamera()
            if (!cameraActive && error == null && (demand || !cfg.standby)) bindCamera()
            else if (bindFailed && FrameHub.isWatched() && now - lastBindAt > CAMERA_RETRY_MS) bindCamera()
        }

        updateServers()
        server?.dropStalled()
        awayServer?.dropStalled()
        homeCameras.tick()
        if (now - lastAliveAt > ALIVE_EVERY_MS) {
            lastAliveAt = now
            PlateCam.stillAlive()
            Watchdog.arm(this)
        }
        val problem = checkProblem(now)

        val cam = camera
        val zoom = cam?.cameraInfo?.zoomState?.value
        val exp = cam?.cameraInfo?.exposureState
        val frame = FrameHub.latest
        PlateCam.status.value = StreamStatus(
            active = true,
            cameraActive = cameraActive,
            fps = if (cameraActive) fps else 0f,
            width = frame?.width ?: 0,
            height = frame?.height ?: 0,
            kbps = kbps,
            startedAt = startedAt,
            torch = cam?.cameraInfo?.torchState?.value == TorchState.ON,
            hasFlash = cam?.cameraInfo?.hasFlashUnit() == true,
            zoomRatio = zoom?.zoomRatio ?: 1f,
            minZoom = zoom?.minZoomRatio ?: 1f,
            maxZoom = zoom?.maxZoomRatio ?: 1f,
            exposure = exp?.exposureCompensationIndex ?: wantExposure,
            exposureMin = exp?.exposureCompensationRange?.lower ?: 0,
            exposureMax = exp?.exposureCompensationRange?.upper ?: 0,
            focusLocked = focusLocked,
            battery = level,
            charging = charging,
            tempC = tempC,
            thermal = tier,
            effectiveFps = e.fps,
            error = error,
            host = server?.takeIf { it.isRunning }?.host,
            port = server?.port ?: 0,
            awayHost = awayServer?.takeIf { it.isRunning }?.host,
            awayPort = awayServer?.port ?: 0,
            problem = problem.takeIf { now - problemSince > SHOW_AFTER_MS },
            problemAt = System.currentTimeMillis() - (now - problemSince),
            wifiLost = wifi.current == null,
            homeCameras = homeCameras.status(),
            watchedSince = FrameHub.viewers.values.minOrNull() ?: 0L,
        )
        refreshNotification()
    }

    // ---------------------------------------------------------------- controls (any thread)

    override val isCameraOn get() = PlateCam.offAt.value == 0L

    override fun setPower(on: Boolean) {
        val wasOn = isCameraOn
        PlateCam.setCamera(on)
        // Asked to turn on what is on already: the last try failed, perhaps because another app had the camera.
        if (on && wasOn && error != null) main.post { if (started) retryCamera() }
    }

    /** Lets go of the camera, or takes it again. Main thread. */
    private fun onPower() {
        if (!started) return
        if (isCameraOn) {
            if (!cameraActive && provider != null) { error = null; bindCamera() }
        } else {
            wantTorch = false
            error = null
            bindFailed = false
            unbindCamera()
            FrameHub.clear() // The last picture must not pass for a live one.
        }
        tick()
    }

    override fun setTorch(on: Boolean) {
        wantTorch = on
        camera?.let { if (it.cameraInfo.hasFlashUnit()) it.cameraControl.enableTorch(on) }
        PlateCam.status.value = PlateCam.status.value.copy(torch = on)
    }

    override fun setZoomRatio(ratio: Float) {
        val z = camera?.cameraInfo?.zoomState?.value ?: return
        if (z.maxZoomRatio <= z.minZoomRatio) return
        val r = ratio.coerceIn(z.minZoomRatio, z.maxZoomRatio)
        // CameraX's linear zoom runs along the field of view, which is 1/ratio.
        wantLinearZoom = ((1 / r - 1 / z.minZoomRatio) / (1 / z.maxZoomRatio - 1 / z.minZoomRatio)).coerceIn(0f, 1f)
        camera?.cameraControl?.setLinearZoom(wantLinearZoom)
        PlateCam.status.value = PlateCam.status.value.copy(zoomRatio = r)
    }

    /** After an error the user has done something about, such as closing another camera app. */
    fun retryCamera() {
        error = null
        if (provider != null) bindCamera() else startCamera()
        tick()
    }

    override fun setExposure(index: Int) {
        val cam = camera
        val es = cam?.cameraInfo?.exposureState
        wantExposure = if (es != null && es.isExposureCompensationSupported) {
            index.coerceIn(es.exposureCompensationRange.lower, es.exposureCompensationRange.upper)
        } else index
        if (es?.isExposureCompensationSupported == true) cam.cameraControl.setExposureCompensationIndex(wantExposure)
        PlateCam.status.value = PlateCam.status.value.copy(exposure = wantExposure)
    }

    /** Tap-to-focus. [dx],[dy] are 0..1 in the upright, streamed image. Locks focus there. */
    override fun focusAt(dx: Float, dy: Float) {
        val a = analysis ?: return
        val cam = camera ?: return
        val x = dx.coerceIn(0f, 1f)
        val y = dy.coerceIn(0f, 1f)
        // Undo our rotation to get back to sensor-buffer coordinates.
        val (bx, by) = when (lastRotationDegrees) {
            90 -> y to 1f - x
            180 -> 1f - x to 1f - y
            270 -> 1f - y to x
            else -> x to y
        }
        val point = SurfaceOrientedMeteringPointFactory(1f, 1f, a).createPoint(bx, by)
        val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
            .disableAutoCancel()
            .build()
        cam.cameraControl.startFocusAndMetering(action)
        focusLocked = true
        PlateCam.status.value = PlateCam.status.value.copy(focusLocked = true)
    }

    override fun focusAuto() {
        camera?.cameraControl?.cancelFocusAndMetering()
        focusLocked = false
        PlateCam.status.value = PlateCam.status.value.copy(focusLocked = false)
    }

    // ---------------------------------------------------------------- Workbench (HTTP threads)

    /** A login changed a moment ago still has to be connected. */
    override fun onWatched(login: Login) { if (login === PlateCam.login.value) PlateCam.setLinked() }

    override fun status(): String {
        val cfg = PlateCam.config.value
        return Remote.json(PlateCam.status.value.copy(effectiveFps = effective(cfg).fps), cfg, isCameraOn, BuildConfig.VERSION_NAME)
    }

    override fun homeCamera(params: Map<String, String>): String {
        val id = params["id"].orEmpty()
        if (params["remove"] == "1") { homeCameras.remove(id); return Remote.homeCamera("removed") }
        if (!PlateCam.sendHome.value) return Remote.homeCamera("off")
        if (awayServer?.isRunning != true) return Remote.homeCamera("home")
        val camera = HomeCamera.of(id, params["name"], params["address"]) ?: return Remote.homeCamera("unreachable")
        val (answer, port) = homeCameras.add(camera)
        return when (answer) {
            HomeCameras.Answer.READY -> Remote.homeCamera("ready", port)
            HomeCameras.Answer.UNREACHABLE -> Remote.homeCamera("unreachable")
            HomeCameras.Answer.REFUSED -> Remote.homeCamera("refused")
        }
    }

    override fun control(params: Map<String, String>): String {
        Remote.apply(this, params)
        PlateCam.update { Remote.change(it, params) }
        return status()
    }
}
