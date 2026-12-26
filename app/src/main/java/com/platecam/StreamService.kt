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
import org.json.JSONObject

class StreamService : LifecycleService(), MjpegServer.Handler {

    companion object {
        private const val TAG = "PlateCam"
        private const val CHANNEL = "stream"
        private const val NOTIF_ID = 42
        private const val ACTION_STOP = "com.platecam.STOP"
        private const val STANDBY_AFTER_MS = 45_000L
        private const val IDLE_INTERVAL_MS = 1_000L
        private const val THERMAL_COOLDOWN_MS = 60_000L

        @Volatile var instance: StreamService? = null
            private set

        fun start(ctx: Context) =
            ContextCompat.startForegroundService(ctx, Intent(ctx, StreamService::class.java))

        fun stop(ctx: Context) {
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
    private var server: MjpegServer? = null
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
    private var lastEncodeAt = 0L
    private val frameCounter = AtomicInteger()
    private var lastTickAt = 0L
    private var lastBytes = 0L
    private var notifKey = ""

    // Thermal governor.
    @Volatile private var tier = ThermalTier.NORMAL
    private var lowerSince = 0L
    @Volatile private var eff = Effective(Resolution.HD, 15, 70)

    override fun onCreate() {
        super.onCreate()
        power = getSystemService(PowerManager::class.java)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (started) return START_NOT_STICKY
        started = true
        try {
            goForeground()
        } catch (t: Throwable) {
            Log.e(TAG, "startForeground failed", t)
            PlateCam.status.value = StreamStatus(error = "Could not start: ${t.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        instance = this
        startedAt = System.currentTimeMillis()
        lastDemandAt = SystemClock.elapsedRealtime()
        lastTickAt = lastDemandAt
        eff = effective(PlateCam.config.value)
        acquireLocks()
        startServer(PlateCam.config.value.port)
        updateOrientationListener(PlateCam.config.value)
        FrameHub.demandListener = {
            main.post {
                lastDemandAt = SystemClock.elapsedRealtime()
                if (started && !cameraActive && provider != null) { error = null; bindCamera() }
            }
        }
        startCamera()
        lifecycleScope.launch { PlateCam.config.collect { onConfig(it) } }
        lifecycleScope.launch {
            while (isActive) { tick(); delay(1_000) }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        instance = null
        started = false
        FrameHub.demandListener = null
        orientationListener?.disable()
        server?.stop()
        server = null
        runCatching { provider?.unbindAll() }
        encodeExecutor.shutdown()
        runCatching { wakeLock?.release() }
        wifiLocks.forEach { runCatching { it.release() } }
        FrameHub.clear()
        PlateCam.status.value = StreamStatus(running = false)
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
        ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(0), type)
    }

    private fun buildNotification(clients: Int) = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_stat_cam)
        .setColor(0xFFFF7A1A.toInt())
        .setContentTitle(if (cameraActive) "Streaming live" else "Standing by, camera asleep")
        .setContentText(NetUtils.primaryUrl(server?.port ?: PlateCam.config.value.port) ?: "Waiting for network…")
        .setSubText(if (clients > 0) "$clients watching" else null)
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

    private fun refreshNotification(clients: Int, force: Boolean = false) {
        val key = "$clients|$cameraActive|${NetUtils.primaryUrl(server?.port ?: 0)}"
        if (!force && key == notifKey) return
        notifKey = key
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(clients)) }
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

    private fun startServer(port: Int) {
        server?.stop()
        server = null
        try {
            server = MjpegServer(applicationContext, port, this).also { it.start() }
            if (error?.startsWith("Port") == true) error = null
        } catch (e: IOException) {
            error = "Port $port is busy. Pick another port."
        }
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
                error = "Camera unavailable: ${t.message}"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun bindCamera() {
        val p = provider ?: return
        if (!started) return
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
            cameraActive = false
            camera = null
            analysis = null
            boundKey = null
            error = t.message ?: "Camera failed to start"
        }
        refreshNotification(FrameHub.streamClients.get(), force = true)
    }

    private fun unbindCamera() {
        runCatching { provider?.unbindAll() }
        camera = null
        analysis = null
        cameraActive = false
        boundKey = null
        refreshNotification(FrameHub.streamClients.get(), force = true)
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
            val e = eff
            val interval = if (FrameHub.hasDemand()) 1000L / e.fps.coerceIn(1, 60) else IDLE_INTERVAL_MS
            if (now - lastEncodeAt < interval * 3 / 4) return // drop without touching pixels
            lastEncodeAt = now
            val rot = image.imageInfo.rotationDegrees
            lastRotationDegrees = rot
            val out = encoder.encode(image, rot, e.quality, PlateCam.config.value.timestamp)
            FrameHub.publish(out.jpeg, out.width, out.height)
            frameCounter.incrementAndGet()
        } catch (t: Throwable) {
            Log.w(TAG, "encode failed", t)
        } finally {
            image.close()
        }
    }

    // ---------------------------------------------------------------- governor

    private fun effective(cfg: StreamConfig): Effective {
        if (!cfg.thermalGuard) return Effective(cfg.resolution, cfg.fps, cfg.quality)
        return when (tier) {
            ThermalTier.NORMAL -> Effective(cfg.resolution, cfg.fps, cfg.quality)
            ThermalTier.WARM -> Effective(cfg.resolution, minOf(cfg.fps, 10), maxOf(40, cfg.quality - 10))
            ThermalTier.HOT -> Effective(minOf(cfg.resolution, Resolution.HD), minOf(cfg.fps, 5), minOf(cfg.quality, 60))
            ThermalTier.CRITICAL -> Effective(Resolution.SD, minOf(cfg.fps, 2), minOf(cfg.quality, 50))
        }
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
        if (server?.port != cfg.port) startServer(cfg.port)
        updateOrientationListener(cfg)
        applyRotation()
    }

    private fun tick() {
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

        if (provider != null) {
            if (cameraActive && BindKey(cfg.front, e.resolution, e.fps) != boundKey) bindCamera()
            val demand = FrameHub.hasDemand()
            if (demand) lastDemandAt = now
            if (cfg.standby && cameraActive && !demand && now - lastDemandAt > STANDBY_AFTER_MS) unbindCamera()
            if (!cameraActive && error == null && (demand || !cfg.standby)) bindCamera()
        }

        val cam = camera
        val zoom = cam?.cameraInfo?.zoomState?.value
        val exp = cam?.cameraInfo?.exposureState
        val frame = FrameHub.latest
        val clients = FrameHub.streamClients.get()
        PlateCam.status.value = StreamStatus(
            running = true,
            cameraActive = cameraActive,
            fps = if (cameraActive) fps else 0f,
            width = frame?.width ?: 0,
            height = frame?.height ?: 0,
            clients = clients,
            kbps = kbps,
            startedAt = startedAt,
            torch = cam?.cameraInfo?.torchState?.value == TorchState.ON,
            hasFlash = cam?.cameraInfo?.hasFlashUnit() == true,
            zoomRatio = zoom?.zoomRatio ?: 1f,
            minZoom = zoom?.minZoomRatio ?: 1f,
            maxZoom = zoom?.maxZoomRatio ?: 1f,
            linearZoom = zoom?.linearZoom ?: wantLinearZoom,
            exposure = exp?.exposureCompensationIndex ?: wantExposure,
            exposureMin = exp?.exposureCompensationRange?.lower ?: 0,
            exposureMax = exp?.exposureCompensationRange?.upper ?: 0,
            focusLocked = focusLocked,
            battery = level,
            charging = charging,
            tempC = tempC,
            thermal = tier,
            effectiveFps = e.fps,
            effectiveQuality = e.quality,
            effectiveResolution = e.resolution.label,
            port = server?.port ?: 0,
            error = error,
        )
        refreshNotification(clients)
    }

    // ---------------------------------------------------------------- controls (any thread)

    fun setTorch(on: Boolean) {
        wantTorch = on
        camera?.let { if (it.cameraInfo.hasFlashUnit()) it.cameraControl.enableTorch(on) }
        PlateCam.status.value = PlateCam.status.value.copy(torch = on)
    }

    fun setLinearZoom(v: Float) {
        wantLinearZoom = v.coerceIn(0f, 1f)
        camera?.cameraControl?.setLinearZoom(wantLinearZoom)
        PlateCam.status.value = PlateCam.status.value.copy(linearZoom = wantLinearZoom)
    }

    fun setExposure(index: Int) {
        val cam = camera
        val es = cam?.cameraInfo?.exposureState
        wantExposure = if (es != null && es.isExposureCompensationSupported) {
            index.coerceIn(es.exposureCompensationRange.lower, es.exposureCompensationRange.upper)
        } else index
        if (es?.isExposureCompensationSupported == true) cam.cameraControl.setExposureCompensationIndex(wantExposure)
        PlateCam.status.value = PlateCam.status.value.copy(exposure = wantExposure)
    }

    /** Tap-to-focus. [dx],[dy] are 0..1 in the upright, streamed image. Locks focus there. */
    fun focusAt(dx: Float, dy: Float) {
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

    fun focusAuto() {
        camera?.cameraControl?.cancelFocusAndMetering()
        focusLocked = false
        PlateCam.status.value = PlateCam.status.value.copy(focusLocked = false)
    }

    // ---------------------------------------------------------------- HTTP handler

    override fun statusJson(): JSONObject = PlateCam.status.value.toJson(PlateCam.config.value)

    override fun control(params: Map<String, String>): JSONObject {
        fun flag(v: String) = v == "1" || v.equals("true", true) || v.equals("on", true)
        params["torch"]?.let { setTorch(flag(it)) }
        params["zoom"]?.toFloatOrNull()?.let { setLinearZoom(it) }
        params["exposure"]?.toIntOrNull()?.let { setExposure(it) }
        params["focus"]?.let { f ->
            if (f == "auto") focusAuto()
            else {
                val xy = f.split(',').mapNotNull { it.trim().toFloatOrNull() }
                if (xy.size == 2) focusAt(xy[0], xy[1])
            }
        }
        val fps = params["fps"]?.toIntOrNull()?.coerceIn(1, 30)
        val quality = params["quality"]?.toIntOrNull()?.coerceIn(30, 95)
        val res = params["resolution"]?.let { r -> Resolution.entries.firstOrNull { it.label.equals(r, true) || it.name.equals(r, true) } }
        val front = params["camera"]?.let { it.equals("front", true) }
        val ts = params["timestamp"]?.let { flag(it) }
        val orient = params["orientation"]?.let { o -> Orientation.entries.firstOrNull { it.name.equals(o, true) } }
        if (fps != null || quality != null || res != null || front != null || ts != null || orient != null) {
            PlateCam.update {
                it.copy(
                    fps = fps ?: it.fps,
                    quality = quality ?: it.quality,
                    resolution = res ?: it.resolution,
                    front = front ?: it.front,
                    timestamp = ts ?: it.timestamp,
                    orientation = orient ?: it.orientation,
                )
            }
        }
        return statusJson()
    }
}
