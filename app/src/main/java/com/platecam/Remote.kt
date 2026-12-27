package com.platecam

/** The camera controls that Workbench may use. */
interface CameraControls {
    /** Off lets go of the camera, while PlateCam keeps running so that it can be turned on again. */
    fun setPower(on: Boolean)
    fun setTorch(on: Boolean)
    fun setZoomRatio(ratio: Float)
    fun setExposure(index: Int)
    fun focusAt(dx: Float, dy: Float)
    fun focusAuto()
}

/** What Workbench can change from the iPhone, and what it is told. Anything it doesn't understand is ignored. */
object Remote {
    private fun flag(v: String) = v == "1" || v.equals("true", true) || v.equals("on", true)

    /** The settings that stay: picture, camera, rotation, date and time. */
    fun change(cfg: StreamConfig, params: Map<String, String>): StreamConfig = cfg.copy(
        fps = params["fps"]?.toIntOrNull()?.takeIf { it in StreamConfig.RATES } ?: cfg.fps,
        resolution = params["resolution"]?.let { r -> Resolution.entries.firstOrNull { it.label == r } } ?: cfg.resolution,
        front = params["camera"]?.let { it == "front" } ?: cfg.front,
        orientation = params["orientation"]?.let { o -> Orientation.entries.firstOrNull { it.name == o } } ?: cfg.orientation,
        timestamp = params["timestamp"]?.let(::flag) ?: cfg.timestamp,
    )

    /** The controls that act on the camera itself. */
    fun apply(camera: CameraControls, params: Map<String, String>) {
        params["power"]?.let { camera.setPower(flag(it)) }
        params["torch"]?.let { camera.setTorch(flag(it)) }
        params["zoom"]?.toFloatOrNull()?.takeIf { it.isFinite() }?.let(camera::setZoomRatio)
        params["exposure"]?.toIntOrNull()?.let(camera::setExposure)
        params["focus"]?.let { f ->
            if (f == "auto") return@let camera.focusAuto()
            val xy = f.split(',').mapNotNull { it.trim().toFloatOrNull()?.takeIf { v -> v.isFinite() } }
            if (xy.size == 2) camera.focusAt(xy[0], xy[1])
        }
    }

    /** Never put the login, or anything about who is watching, in here. */
    fun json(st: StreamStatus, cfg: StreamConfig, isOn: Boolean, version: String): String = obj(
        "app" to "PlateCam",
        "version" to version,
        "power" to isOn,
        "cameraActive" to st.cameraActive,
        "torch" to st.torch,
        "hasFlash" to st.hasFlash,
        "zoom" to st.zoomRatio,
        "minZoom" to st.minZoom,
        "maxZoom" to st.maxZoom,
        "exposure" to st.exposure,
        "exposureMin" to st.exposureMin,
        "exposureMax" to st.exposureMax,
        "focusLocked" to st.focusLocked,
        "battery" to st.battery,
        "charging" to st.charging,
        "tempC" to st.tempC,
        "thermal" to st.thermal.name.lowercase(),
        "fps" to cfg.fps,
        "effectiveFps" to st.effectiveFps,
        "rates" to StreamConfig.RATES,
        "resolution" to cfg.resolution.label,
        "resolutions" to Resolution.entries.map { Raw(obj("name" to it.label, "width" to it.width, "height" to it.height)) },
        "camera" to if (cfg.front) "front" else "back",
        "orientation" to cfg.orientation.name,
        "timestamp" to cfg.timestamp,
        "error" to st.error,
    )

    /** What Workbench hears after asking for a home camera: where it is, or why not. */
    fun homeCamera(state: String, port: Int = 0): String = if (port > 0) obj("state" to state, "port" to port) else obj("state" to state)

    private class Raw(val text: String)

    private fun obj(vararg pairs: Pair<String, Any?>) = pairs.joinToString(",", "{", "}") { (k, v) -> "\"$k\":${write(v)}" }

    private fun write(v: Any?): String = when (v) {
        null -> "null"
        is Raw -> v.text
        is Float -> if (v.isFinite()) v.toString() else "0"
        is Number, is Boolean -> v.toString()
        is List<*> -> v.joinToString(",", "[", "]") { write(it) }
        else -> v.toString().map { c ->
            when {
                c == '"' || c == '\\' -> "\\$c"
                c < ' ' -> "\\u%04x".format(c.code)
                else -> c.toString()
            }
        }.joinToString("", "\"", "\"")
    }
}
