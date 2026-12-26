package com.platecam

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.updateAndGet
import org.json.JSONObject

class PlateCamApp : Application() {
    override fun onCreate() {
        super.onCreate()
        PlateCam.init(this)
    }
}

enum class Resolution(val label: String, val width: Int, val height: Int, val wide: Boolean) {
    SD("480p", 640, 480, false),
    HD("720p", 1280, 720, true),
    FHD("1080p", 1920, 1080, true),
}

enum class Orientation(val label: String) { AUTO("Auto"), R0("0°"), R90("90°"), R180("180°"), R270("270°") }

enum class ThermalTier(val label: String) { NORMAL("Cool"), WARM("Warm"), HOT("Hot"), CRITICAL("Critical") }

data class StreamConfig(
    val front: Boolean = false,
    val resolution: Resolution = Resolution.HD,
    val fps: Int = 15,
    val quality: Int = 70,
    val orientation: Orientation = Orientation.AUTO,
    val port: Int = 8080,
    val timestamp: Boolean = true,
    /** Lower fps / quality / resolution automatically when the phone heats up. */
    val thermalGuard: Boolean = true,
    /** Power the camera sensor down when nobody is watching. */
    val standby: Boolean = true,
)

data class StreamStatus(
    val running: Boolean = false,
    val cameraActive: Boolean = false,
    val fps: Float = 0f,
    val width: Int = 0,
    val height: Int = 0,
    val clients: Int = 0,
    val kbps: Float = 0f,
    val startedAt: Long = 0L,
    val torch: Boolean = false,
    val hasFlash: Boolean = false,
    val zoomRatio: Float = 1f,
    val minZoom: Float = 1f,
    val maxZoom: Float = 1f,
    val linearZoom: Float = 0f,
    val exposure: Int = 0,
    val exposureMin: Int = 0,
    val exposureMax: Int = 0,
    val focusLocked: Boolean = false,
    val battery: Int = -1,
    val charging: Boolean = false,
    val tempC: Float = 0f,
    val thermal: ThermalTier = ThermalTier.NORMAL,
    val effectiveFps: Int = 0,
    val effectiveQuality: Int = 0,
    val effectiveResolution: String = "",
    val port: Int = 0,
    val error: String? = null,
)

object PlateCam {
    private lateinit var prefs: SharedPreferences
    val config = MutableStateFlow(StreamConfig())
    val status = MutableStateFlow(StreamStatus())

    fun init(ctx: Context) {
        prefs = ctx.getSharedPreferences("platecam", Context.MODE_PRIVATE)
        val d = StreamConfig()
        config.value = StreamConfig(
            front = prefs.getBoolean("front", d.front),
            resolution = enumOr(prefs.getString("resolution", null), d.resolution),
            fps = prefs.getInt("fps", d.fps),
            quality = prefs.getInt("quality", d.quality),
            orientation = enumOr(prefs.getString("orientation", null), d.orientation),
            port = prefs.getInt("port", d.port),
            timestamp = prefs.getBoolean("timestamp", d.timestamp),
            thermalGuard = prefs.getBoolean("thermalGuard", d.thermalGuard),
            standby = prefs.getBoolean("standby", d.standby),
        )
    }

    fun update(block: (StreamConfig) -> StreamConfig) {
        val c = config.updateAndGet(block)
        prefs.edit {
            putBoolean("front", c.front)
            putString("resolution", c.resolution.name)
            putInt("fps", c.fps)
            putInt("quality", c.quality)
            putString("orientation", c.orientation.name)
            putInt("port", c.port)
            putBoolean("timestamp", c.timestamp)
            putBoolean("thermalGuard", c.thermalGuard)
            putBoolean("standby", c.standby)
        }
    }

    private inline fun <reified T : Enum<T>> enumOr(name: String?, fallback: T): T =
        name?.let { n -> enumValues<T>().firstOrNull { it.name == n } } ?: fallback
}

fun StreamStatus.toJson(cfg: StreamConfig): JSONObject = JSONObject().apply {
    put("running", running)
    put("cameraActive", cameraActive)
    put("fps", (fps * 10).toInt() / 10.0)
    put("width", width)
    put("height", height)
    put("clients", clients)
    put("kbps", kbps.toInt())
    put("uptimeSec", if (startedAt > 0) (System.currentTimeMillis() - startedAt) / 1000 else 0)
    put("torch", torch)
    put("hasFlash", hasFlash)
    put("zoom", zoomRatio.toDouble())
    put("minZoom", minZoom.toDouble())
    put("maxZoom", maxZoom.toDouble())
    put("linearZoom", linearZoom.toDouble())
    put("exposure", exposure)
    put("exposureMin", exposureMin)
    put("exposureMax", exposureMax)
    put("focusLocked", focusLocked)
    put("battery", battery)
    put("charging", charging)
    put("tempC", tempC.toDouble())
    put("thermal", thermal.name.lowercase())
    put("thermalLabel", thermal.label)
    put("targetFps", cfg.fps)
    put("effectiveFps", effectiveFps)
    put("quality", cfg.quality)
    put("effectiveQuality", effectiveQuality)
    put("resolution", cfg.resolution.label)
    put("effectiveResolution", effectiveResolution)
    put("camera", if (cfg.front) "front" else "back")
    put("orientation", cfg.orientation.name)
    put("timestamp", cfg.timestamp)
    put("thermalGuard", cfg.thermalGuard)
    put("standby", cfg.standby)
    put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
    put("error", error ?: JSONObject.NULL)
}
