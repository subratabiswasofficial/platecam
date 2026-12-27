package com.platecam

import android.os.SystemClock
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/** An ESP32 camera on this Wi-Fi that Workbench wants to see while away. Its password never comes here. */
data class HomeCamera(val id: String, val name: String, val address: String, val port: Int = 0) {
    val host get() = address.substringBefore(':')
    val hostPort get() = address.substringAfter(':', "80").toInt()

    companion object {
        private val ID = Regex("[A-Za-z0-9-]{1,40}")
        private val ADDRESS = Regex("[A-Za-z0-9]([A-Za-z0-9.-]{0,250}[A-Za-z0-9])?(:[0-9]{1,5})?")

        /** Null unless everything is usable, whoever it came from. */
        fun of(id: String?, name: String?, address: String?, port: Int = 0): HomeCamera? {
            if (id == null || address == null || !ID.matches(id) || !ADDRESS.matches(address)) return null
            if (address.substringAfter(':', "80").toInt() !in 1..65535) return null
            val clean = name.orEmpty().filterNot(Char::isISOControl).trim().take(40).ifEmpty { "Camera" }
            return HomeCamera(id, clean, address, port)
        }

        fun write(all: List<HomeCamera>) = all.joinToString("\n") { "${it.id}\t${it.address}\t${it.port}\t${it.name}" }
        fun read(text: String) = text.lines().mapNotNull { line ->
            val p = line.split('\t', limit = 4)
            if (p.size == 4) of(p[0], p[3], p[1], p[2].toIntOrNull() ?: 0) else null
        }
    }
}

/** How a [HomeCamera] is doing, for this phone's own screen. */
data class HomeCameraStatus(val name: String, val state: State) {
    enum class State { CHECKING, READY, WATCHED, LOST }
}

/** The home network, as seen from this phone. */
interface Lan {
    /** The device's address on the home network, or null. May take a few seconds. */
    fun find(host: String): InetAddress?
    fun connect(to: InetSocketAddress, timeoutMs: Int): Socket
}

/**
 * Passes ESP32 cameras on to Workbench while the iPhone is away from home. Each camera gets its own port on
 * this phone's Tailscale address, and everything that arrives there goes to the camera untouched. So the
 * camera itself checks its username and password, and this phone never learns them.
 *
 * Only cameras running Workbench's own ESP32 program are passed on, recognised by the login they ask for.
 * Anything else on the home network stays out of reach.
 */
class HomeCameras(
    private val lan: Lan,
    private val load: () -> List<HomeCamera>,
    private val save: (List<HomeCamera>) -> Unit,
    private val isNear: (InetAddress) -> Boolean = ::isTailscale,
) {
    enum class Answer { READY, UNREACHABLE, REFUSED }

    private val doors = LinkedHashMap<String, Door>()
    private var host: String? = null
    private val checker = Executors.newSingleThreadExecutor { r -> Thread(r, "platecam-home-check").apply { isDaemon = true } }
    private val checking = AtomicBoolean()
    private var checkedAt = 0L

    /** Opens, moves or closes the ports. [host] is this phone's Tailscale address, or null to close them all. */
    @Synchronized fun update(host: String?) {
        val wanted = if (host == null) emptyList() else load()
        val stale = doors.filter { (id, door) -> !door.isRunning || host != this.host || wanted.none { it.id == id && it.address == door.camera.address } }
        stale.forEach { (id, door) -> door.stop(); doors -= id }
        this.host = host
        if (host == null) return
        for (camera in wanted) if (camera.id !in doors) open(host, camera)?.let { doors[camera.id] = it }
    }

    private fun open(host: String, camera: HomeCamera): Door? {
        val taken = load().filter { it.id != camera.id }.map { it.port }
        // The port it had before comes first, so that Workbench needn't learn a new one.
        for (port in listOf(camera.port).filter { it in PORTS } + PORTS.filter { it !in taken }) {
            try {
                val door = Door(host, camera.copy(port = port)).also { it.start() }
                if (port != camera.port) save(load().map { if (it.id == camera.id) it.copy(port = port) else it })
                return door
            } catch (_: IOException) { /* The next one, then. */ }
        }
        return null
    }

    /** Workbench wants to see this camera. Answers with the port once the camera itself has answered. Blocks. */
    fun add(camera: HomeCamera): Pair<Answer, Int> {
        val known = load().firstOrNull { it.id == camera.id }
        if (known?.address != camera.address) {
            if (known == null && load().size >= MAX_CAMERAS) return Answer.REFUSED to 0
            // One that can't be reached isn't kept, so a typing mistake leaves nothing behind.
            if (find(camera) == null) return Answer.UNREACHABLE to 0
        }
        val door = synchronized(this) {
            val port = known?.port ?: 0
            save(load().filter { it.id != camera.id } + camera.copy(port = port))
            update(host)
            doors[camera.id]
        } ?: return Answer.REFUSED to 0
        door.name = camera.name
        return if (door.target() != null) Answer.READY to door.camera.port else Answer.UNREACHABLE to 0
    }

    @Synchronized fun remove(id: String) {
        save(load().filter { it.id != id })
        update(host)
    }

    @Synchronized fun status() = doors.values.map { HomeCameraStatus(it.name, it.state()) }

    /** Drops vanished viewers and looks now and then whether the cameras are still there. Call regularly. */
    fun tick() {
        val now = SystemClock.elapsedRealtime()
        val open = synchronized(this) { doors.values.toList() }
        open.forEach { it.dropStalled(now) }
        if (open.isEmpty() || now - checkedAt < CHECK_EVERY_MS || !checking.compareAndSet(false, true)) return
        checkedAt = now
        checker.execute { try { open.forEach { if (it.state() != HomeCameraStatus.State.WATCHED) it.target(fresh = true) } } finally { checking.set(false) } }
    }

    fun stop() {
        update(null)
        checker.shutdownNow()
    }

    /** Where the camera is, if it answers and asks for a login the way Workbench's ESP32 program does. */
    private fun find(camera: HomeCamera): InetSocketAddress? = runCatching {
        val at = InetSocketAddress(lan.find(camera.host) ?: return null, camera.hostPort)
        lan.connect(at, CONNECT_MS).use { s ->
            s.soTimeout = CONNECT_MS
            s.getOutputStream().write("GET /stream HTTP/1.1\r\nHost: ${camera.address}\r\nConnection: close\r\n\r\n".toByteArray())
            val head = StringBuilder()
            val buffer = ByteArray(1024)
            while ("\r\n\r\n" !in head && head.length < 4096) {
                val n = s.getInputStream().read(buffer)
                if (n < 0) break
                head.append(String(buffer, 0, n, Charsets.ISO_8859_1))
            }
            at.takeIf { head.startsWith("HTTP/1.1 401") && "Digest realm=\"$REALM\"" in head }
        }
    }.getOrNull()

    /** One camera's port. */
    private inner class Door(private val host: String, val camera: HomeCamera) {
        inner class Visit(val viewer: Socket, val camera: Socket) {
            val since = SystemClock.elapsedRealtime()
            val passed = AtomicLong()
            /** When the current write to the viewer began, or 0. */
            @Volatile var writingSince = 0L
            fun end() { runCatching { viewer.close() }; runCatching { camera.close() } }
        }

        @Volatile var name = camera.name
        @Volatile var isRunning = false
            private set
        @Volatile private var known: InetSocketAddress? = null
        @Volatile private var knownAt = 0L
        @Volatile private var isChecked = false
        private var socket: ServerSocket? = null
        private val visits = ConcurrentHashMap.newKeySet<Visit>()
        /** Connections that are open or being opened. */
        private val busy = ConcurrentHashMap.newKeySet<Socket>()
        private val pool = Executors.newCachedThreadPool { r -> Thread(r, "platecam-home").apply { isDaemon = true } }

        fun start() {
            val ss = ServerSocket()
            try {
                ss.reuseAddress = true
                ss.bind(InetSocketAddress(InetAddress.getByName(host), camera.port), 8)
            } catch (e: IOException) {
                runCatching { ss.close() }
                pool.shutdownNow()
                throw e
            }
            socket = ss
            isRunning = true
            thread(name = "platecam-home-accept", isDaemon = true) {
                while (isRunning) {
                    val s = try { ss.accept() } catch (_: IOException) { break }
                    if (busy.size >= MAX_VISITS || !isNear(s.inetAddress)) { runCatching { s.close() }; continue }
                    busy += s
                    try { pool.execute { serve(s) } } catch (_: Exception) { busy -= s; runCatching { s.close() } }
                }
                isRunning = false
                runCatching { ss.close() }
            }
        }

        fun stop() {
            isRunning = false
            runCatching { socket?.close() }
            visits.forEach(Visit::end)
            busy.forEach { runCatching { it.close() } }
            pool.shutdownNow()
        }

        fun state(): HomeCameraStatus.State {
            val now = SystemClock.elapsedRealtime()
            return when {
                visits.any { now - it.since > 1_000 && it.passed.get() > WATCHING_BYTES } -> HomeCameraStatus.State.WATCHED
                !isChecked -> HomeCameraStatus.State.CHECKING
                known != null -> HomeCameraStatus.State.READY
                else -> HomeCameraStatus.State.LOST
            }
        }

        /** The camera's address, checked a moment ago. Blocks while it checks again. */
        @Synchronized fun target(fresh: Boolean = false): InetSocketAddress? {
            val now = SystemClock.elapsedRealtime()
            if (known == null || fresh || now - knownAt > TRUST_MS) {
                known = find(camera)
                knownAt = SystemClock.elapsedRealtime()
                isChecked = true
            }
            return known
        }

        private fun serve(viewer: Socket) {
            var visit: Visit? = null
            try {
                viewer.tcpNoDelay = true
                // Small buffers, so on a slow connection the camera skips pictures instead of falling behind.
                viewer.sendBufferSize = 64 * 1024
                val target = connect()
                if (target == null) {
                    viewer.getOutputStream().write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    return
                }
                val v = Visit(viewer, target).also { visit = it; visits += it }
                if (!isRunning) return
                target.tcpNoDelay = true
                target.soTimeout = SILENCE_MS
                pool.execute { try { copy(viewer, target) } catch (_: Exception) {} finally { v.end() } }
                val out = viewer.getOutputStream()
                val input = target.getInputStream()
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    v.writingSince = SystemClock.elapsedRealtime()
                    out.write(buffer, 0, n)
                    v.writingSince = 0L
                    v.passed.addAndGet(n.toLong())
                }
            } catch (_: Exception) {
                // One of the two went away.
            } finally {
                visit?.let { visits -= it; it.end() }
                busy -= viewer
                runCatching { viewer.close() }
            }
        }

        private fun connect(): Socket? {
            // The router may have given the camera another address since.
            for (fresh in listOf(false, true)) {
                val at = target(fresh) ?: continue
                try { return lan.connect(at, CONNECT_MS) } catch (_: IOException) { /* Look for it again. */ }
            }
            return null
        }

        private fun copy(from: Socket, to: Socket) {
            val buffer = ByteArray(4096)
            while (true) {
                val n = from.getInputStream().read(buffer)
                if (n < 0) return
                to.getOutputStream().write(buffer, 0, n)
            }
        }

        fun dropStalled(now: Long) = visits.forEach { v ->
            val since = v.writingSince
            if (since != 0L && now - since > WRITE_TIMEOUT_MS) v.end()
        }
    }

    companion object {
        /** What the ESP32 program calls itself when it asks for its login. */
        const val REALM = "Workbench Camera"
        /** Apart from the ports of [WorkbenchServer]. */
        val PORTS = 8101..8119
        const val MAX_CAMERAS = 8
        private const val MAX_VISITS = 8
        private const val CONNECT_MS = 3_000
        private const val SILENCE_MS = 30_000
        private const val WRITE_TIMEOUT_MS = 10_000L
        private const val TRUST_MS = 60_000L
        private const val CHECK_EVERY_MS = 30_000L
        private const val WATCHING_BYTES = 32 * 1024
    }
}
