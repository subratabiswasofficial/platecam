package com.platecam

import android.app.Application
import android.app.ActivityManager
import android.app.ApplicationExitInfo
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
    /** While the app is open and streaming, dim the screen instead of letting the phone lock itself. */
    val keepAwake: Boolean = true,
)

/** "Share to Workbench" settings. Kept apart from [StreamConfig] so the login can't leak into the open status API. */
class ShareConfig(val enabled: Boolean = false, val user: String = "", val pass: String = "") {
    val hasLogin get() = isValid(user) && isValid(pass)

    companion object {
        const val MAX = 32
        fun allowed(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9'
        fun isValid(s: String) = s.isNotEmpty() && s.length <= MAX && s.all(::allowed)
    }
}

/** A device that is receiving video right now. */
data class Viewer(val address: String, val since: Long, val workbench: Boolean)

data class StreamStatus(
    /** The service is up, whoever may watch. */
    val active: Boolean = false,
    /** The open link is being served. */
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
    /** "Share to Workbench" is switched on and the service is running. */
    val sharing: Boolean = false,
    /** Address the share server is listening on right now, or null while it is not reachable. */
    val shareHost: String? = null,
    val sharePort: Int = 0,
    val shareClients: Int = 0,
    val shareProblem: String? = null,
    val shareProblemAt: Long = 0L,
    val wifiLost: Boolean = false,
    /** Kept out of the open status API: viewers don't get to see each other. */
    val viewers: List<Viewer> = emptyList(),
) {
    val watching get() = clients + shareClients
}

object PlateCam {
    private lateinit var prefs: SharedPreferences
    val config = MutableStateFlow(StreamConfig())
    val status = MutableStateFlow(StreamStatus())
    /** Who may watch: Workbench with a login, and the open link without one. */
    val share = MutableStateFlow(ShareConfig())
    val openLink = MutableStateFlow(true)
    /** The user wants the camera on. Outlives the process, so a kill can be told apart from Stop. */
    val on = MutableStateFlow(false)
    /** When the phone last closed PlateCam against the user's wish, or 0. */
    val killedAt = MutableStateFlow(0L)
    /** The user has been through the steps that stop this phone from closing the app. */
    val guideDone = MutableStateFlow(false)

    /** Brands known to close even foreground services some minutes after the screen goes off. */
    val fussyPhone: Boolean = Build.MANUFACTURER.lowercase() in
        setOf("oneplus", "oppo", "realme", "xiaomi", "redmi", "poco", "vivo", "huawei", "honor", "samsung")
    val oplusPhone: Boolean = Build.MANUFACTURER.lowercase() in setOf("oneplus", "oppo", "realme")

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
            keepAwake = prefs.getBoolean("keepAwake", d.keepAwake),
        )
        share.value = ShareConfig(
            enabled = prefs.getBoolean("shareEnabled", false),
            user = prefs.getString("shareUser", null).orEmpty(),
            pass = prefs.getString("sharePass", null).orEmpty(),
        )
        // Someone who only shared with a password must not find an open stream after updating.
        openLink.value = prefs.getBoolean("openLink", !share.value.enabled)
        // Decided once: turning sharing on later must not change it at the next launch.
        if (!prefs.contains("openLink")) setOpenLink(openLink.value)
        // Before 1.2 the Workbench switch was the only thing that survived a restart.
        on.value = prefs.getBoolean("on", share.value.enabled)
        guideDone.value = prefs.getBoolean("guideDone", false)
        killedAt.value = prefs.getLong("killedAt", 0L)
        if (on.value) noteKill(ctx)
    }

    /** The camera was meant to be on, yet the process is new: was it the phone that closed it? */
    private fun noteKill(ctx: Context) {
        if (Build.VERSION.SDK_INT < 30) return
        val last = runCatching {
            ctx.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(ctx.packageName, 0, 1).firstOrNull()
        }.getOrNull() ?: return
        val byPhone = last.reason == ApplicationExitInfo.REASON_OTHER || last.reason == ApplicationExitInfo.REASON_LOW_MEMORY ||
            last.reason == ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE || last.reason == ApplicationExitInfo.REASON_SIGNALED
        // An older entry belongs to an earlier session, not to this one.
        if (!byPhone || last.timestamp < prefs.getLong("aliveAt", 0L)) return
        killedAt.value = last.timestamp
        guideDone.value = false
        prefs.edit { putLong("killedAt", last.timestamp); putBoolean("guideDone", false) }
    }

    fun setOn(v: Boolean) {
        on.value = v
        prefs.edit { putBoolean("on", v); putLong("aliveAt", System.currentTimeMillis()) }
        if (!v) setKillSeen()
    }

    fun stillAlive() = prefs.edit { putLong("aliveAt", System.currentTimeMillis()) }

    fun setOpenLink(v: Boolean) {
        openLink.value = v
        prefs.edit { putBoolean("openLink", v) }
    }

    fun setGuideDone() {
        guideDone.value = true
        prefs.edit { putBoolean("guideDone", true) }
        setKillSeen()
    }

    fun setKillSeen() {
        killedAt.value = 0L
        prefs.edit { putLong("killedAt", 0L) }
    }

    fun setShare(enabled: Boolean = share.value.enabled, user: String = share.value.user, pass: String = share.value.pass) {
        share.value = ShareConfig(enabled, user, pass)
        prefs.edit {
            putBoolean("shareEnabled", enabled)
            putString("shareUser", user)
            putString("sharePass", pass)
        }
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
            putBoolean("keepAwake", c.keepAwake)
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
