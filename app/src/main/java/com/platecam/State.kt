package com.platecam

import java.security.SecureRandom

enum class Resolution(val label: String, val width: Int, val height: Int, val wide: Boolean) {
    SD("480p", 640, 480, false),
    HD("720p", 1280, 720, true),
    FHD("1080p", 1920, 1080, true),
}

enum class Orientation(val label: String) { AUTO("Auto"), R0("0°"), R90("90°"), R180("180°"), R270("270°") }

enum class ThermalTier(val label: String) { NORMAL("Cool"), WARM("Warm"), HOT("Hot"), CRITICAL("Critical") }

data class StreamConfig(
    val front: Boolean = false,
    val resolution: Resolution = Resolution.SD,
    val fps: Int = 20,
    val quality: Int = 70,
    val orientation: Orientation = Orientation.AUTO,
    val timestamp: Boolean = true,
    /** Lower fps / quality / resolution automatically when the phone heats up. */
    val thermalGuard: Boolean = true,
    /** Power the camera sensor down when nobody is watching. */
    val standby: Boolean = true,
    /** While the app is open and streaming, dim the screen instead of letting the phone lock itself. */
    val keepAwake: Boolean = true,
) {
    companion object {
        val RATES = listOf(5, 10, 15, 20, 30)
    }
}

/** What Workbench logs in with. Kept apart from [StreamConfig] so it can't leak into the status it reads. */
class Login(val user: String, val pass: String) {
    companion object {
        const val MAX = 32
        fun allowed(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9'
        fun isValid(s: String) = s.isNotEmpty() && s.length <= MAX && s.all(::allowed)

        /** Letters and numbers that can't be mistaken for each other when they are typed over. */
        private const val CLEAR = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"

        fun random(): Login {
            val r = SecureRandom()
            return Login("bench", String(CharArray(12) { CLEAR[r.nextInt(CLEAR.length)] }))
        }
    }

    /** What the code on the Workbench page says. */
    fun link(host: String, port: Int) = "platecam://$user:$pass@$host:$port"
}

data class StreamStatus(
    /** The service is up. */
    val active: Boolean = false,
    val cameraActive: Boolean = false,
    val fps: Float = 0f,
    val width: Int = 0,
    val height: Int = 0,
    val kbps: Float = 0f,
    val startedAt: Long = 0L,
    val torch: Boolean = false,
    val hasFlash: Boolean = false,
    val zoomRatio: Float = 1f,
    val minZoom: Float = 1f,
    val maxZoom: Float = 1f,
    val exposure: Int = 0,
    val exposureMin: Int = 0,
    val exposureMax: Int = 0,
    val focusLocked: Boolean = false,
    val battery: Int = -1,
    val charging: Boolean = false,
    val tempC: Float = 0f,
    val thermal: ThermalTier = ThermalTier.NORMAL,
    val effectiveFps: Int = 0,
    val error: String? = null,
    /** Where Workbench can reach this phone right now, or null. */
    val host: String? = null,
    val port: Int = 0,
    /** The same through Tailscale, or null while that is off. */
    val awayHost: String? = null,
    val awayPort: Int = 0,
    /** Why Workbench gets no picture, once that has lasted a few seconds. */
    val problem: String? = null,
    val problemAt: Long = 0L,
    val wifiLost: Boolean = false,
    /** The ESP32 cameras that Workbench may see through this phone. Empty while they can't be passed on. */
    val homeCameras: List<HomeCameraStatus> = emptyList(),
    /** When the picture Workbench is watching began, or 0 while it isn't watching. */
    val watchedSince: Long = 0L,
) {
    val watched get() = watchedSince > 0L
}
