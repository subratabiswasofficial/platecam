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

class PlateCamApp : Application() {
    override fun onCreate() {
        super.onCreate()
        PlateCam.init(this)
    }
}

object PlateCam {
    private lateinit var prefs: SharedPreferences
    val config = MutableStateFlow(StreamConfig())
    val status = MutableStateFlow(StreamStatus())
    /** What Workbench must know to watch and control this camera. There is always one. */
    val login = MutableStateFlow(Login("", ""))
    /** Workbench has connected with the current login. */
    val linked = MutableStateFlow(false)
    /** Workbench may also connect through Tailscale. */
    val away = MutableStateFlow(false)
    /** Workbench may see the ESP32 cameras at home through this phone. */
    val sendHome = MutableStateFlow(false)
    /** The ones it asked for. */
    val homeCameras = MutableStateFlow(emptyList<HomeCamera>())
    /** When Workbench turned the camera off, or 0. PlateCam keeps running, so that it can be turned on again. */
    val offAt = MutableStateFlow(0L)
    /** The user wants PlateCam running. Outlives the process, so a kill can be told apart from Stop. */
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
            fps = prefs.getInt("fps", d.fps).takeIf { it in StreamConfig.RATES } ?: d.fps,
            quality = prefs.getInt("quality", d.quality),
            orientation = enumOr(prefs.getString("orientation", null), d.orientation),
            timestamp = prefs.getBoolean("timestamp", d.timestamp),
            thermalGuard = prefs.getBoolean("thermalGuard", d.thermalGuard),
            standby = prefs.getBoolean("standby", d.standby),
            keepAwake = prefs.getBoolean("keepAwake", d.keepAwake),
        )
        val user = prefs.getString("shareUser", null).orEmpty()
        val pass = prefs.getString("sharePass", null).orEmpty()
        if (Login.isValid(user) && Login.isValid(pass)) login.value = Login(user, pass) else setLogin(Login.random())
        linked.value = prefs.getBoolean("linked", false)
        away.value = prefs.getBoolean("away", false)
        sendHome.value = prefs.getBoolean("sendHome", false)
        homeCameras.value = HomeCamera.read(prefs.getString("homeCameras", null).orEmpty())
        offAt.value = prefs.getLong("offAt", 0L)
        if (prefs.contains("openLink")) forgetOpenLink()
        on.value = prefs.getBoolean("on", false)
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

    /** Turns only the camera off or on, while PlateCam keeps running. */
    fun setCamera(on: Boolean) {
        if (on == (offAt.value == 0L)) return
        offAt.value = if (on) 0L else System.currentTimeMillis()
        prefs.edit { putLong("offAt", offAt.value) }
    }

    fun stillAlive() = prefs.edit { putLong("aliveAt", System.currentTimeMillis()) }

    fun setGuideDone() {
        guideDone.value = true
        prefs.edit { putBoolean("guideDone", true) }
        setKillSeen()
    }

    fun setKillSeen() {
        killedAt.value = 0L
        prefs.edit { putLong("killedAt", 0L) }
    }

    /** Workbench has to be connected again afterwards. */
    fun setLogin(v: Login) {
        login.value = v
        linked.value = false
        prefs.edit {
            putString("shareUser", v.user)
            putString("sharePass", v.pass)
            putBoolean("linked", false)
        }
    }

    fun setLinked() {
        if (linked.value) return
        linked.value = true
        prefs.edit { putBoolean("linked", true) }
    }

    fun setAway(v: Boolean) {
        away.value = v
        prefs.edit { putBoolean("away", v) }
    }

    fun setSendHome(v: Boolean) {
        sendHome.value = v
        prefs.edit { putBoolean("sendHome", v) }
    }

    fun setHomeCameras(v: List<HomeCamera>) {
        homeCameras.value = v
        prefs.edit { putString("homeCameras", HomeCamera.write(v)) }
    }

    /**
     * Up to 1.2 there was also a stream without a password, with its own picture settings, while Workbench
     * always got 640x480 at 20. Now there is one picture, so it starts as the one Workbench had.
     */
    private fun forgetOpenLink() {
        val d = StreamConfig()
        update { it.copy(resolution = d.resolution, fps = d.fps) }
        prefs.edit { listOf("openLink", "port", "shareEnabled").forEach(::remove) }
    }

    fun update(block: (StreamConfig) -> StreamConfig) {
        val c = config.updateAndGet(block)
        prefs.edit {
            putBoolean("front", c.front)
            putString("resolution", c.resolution.name)
            putInt("fps", c.fps)
            putInt("quality", c.quality)
            putString("orientation", c.orientation.name)
            putBoolean("timestamp", c.timestamp)
            putBoolean("thermalGuard", c.thermalGuard)
            putBoolean("standby", c.standby)
            putBoolean("keepAwake", c.keepAwake)
        }
    }

    private inline fun <reified T : Enum<T>> enumOr(name: String?, fallback: T): T =
        name?.let { n -> enumValues<T>().firstOrNull { it.name == n } } ?: fallback
}
