package com.platecam

import android.os.SystemClock
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * The server that the Workbench app watches and controls this camera through. Everything needs the login.
 *
 *  GET  /stream        MJPEG, boundary "frame"
 *  GET  /snapshot.jpg  newest picture
 *  GET  /api/status    what [Remote] tells, as JSON
 *  POST /api/control   changes something, with the parameters [Remote] knows in the query; answers with the new status
 *  POST /api/home-camera   passes an ESP32 camera on (id, name, address) or stops that (id, remove=1); see [HomeCameras]
 *
 * It listens on one address: the phone's own on Wi-Fi, or the one from Tailscale. It answers only
 * peers from that same network.
 */
class WorkbenchServer(val host: String, val port: Int, val login: Login, private val handler: Handler) {

    interface Handler {
        /** Workbench is really watching, with this login. */
        fun onWatched(login: Login)
        fun status(): String
        fun control(params: Map<String, String>): String
        /** May take a few seconds, because it looks for the camera. */
        fun homeCamera(params: Map<String, String>): String
        /** False while the camera is turned off, though PlateCam runs. */
        val isCameraOn: Boolean
    }

    private class Client(val socket: Socket) {
        /** When the current write began, or 0 while nothing is being written. */
        @Volatile var writingSince = 0L
    }

    private val auth = DigestAuth(login.user, login.pass)
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "platecam-http").apply { isDaemon = true } }
    private val clients = ConcurrentHashMap.newKeySet<Client>()
    private var serverSocket: ServerSocket? = null

    @Volatile var isRunning = false
        private set

    @Throws(IOException::class)
    fun start() {
        val ss = ServerSocket()
        try {
            ss.reuseAddress = true
            ss.bind(InetSocketAddress(InetAddress.getByName(host), port), 16)
        } catch (e: IOException) {
            runCatching { ss.close() }
            throw e
        }
        serverSocket = ss
        isRunning = true
        thread(name = "platecam-http-accept", isDaemon = true) {
            while (isRunning) {
                val s = try { ss.accept() } catch (_: IOException) { break }
                if (clients.size >= MAX_CONNECTIONS || !isNear(s.inetAddress)) { runCatching { s.close() }; continue }
                val c = Client(s)
                clients += c
                try { pool.execute { serve(c) } } catch (_: Exception) { clients -= c; runCatching { s.close() } }
            }
            isRunning = false
            runCatching { ss.close() }
        }
    }

    fun stop() {
        isRunning = false
        runCatching { serverSocket?.close() }
        clients.forEach { runCatching { it.socket.close() } }
        FrameHub.clear() // wakes stream threads waiting for a picture
        pool.shutdownNow()
    }

    /** Drops viewers that vanished mid-picture, so they can't keep the camera on. Call regularly. */
    fun dropStalled() {
        val now = SystemClock.elapsedRealtime()
        clients.forEach { c ->
            val since = c.writingSince
            if (since != 0L && now - since > WRITE_TIMEOUT_MS) runCatching { c.socket.close() }
        }
    }

    private val away = isTailscale(InetAddress.getByName(host))
    private fun isNear(a: InetAddress?) = a != null &&
        if (away) isTailscale(a) else a.isSiteLocalAddress || a.isLinkLocalAddress || a.isLoopbackAddress

    private fun serve(c: Client) {
        val s = c.socket
        try {
            s.soTimeout = 10_000
            s.tcpNoDelay = true
            // A small send buffer, so a slow viewer skips pictures instead of falling behind.
            s.sendBufferSize = 128 * 1024
            val input = s.getInputStream().buffered(4096)
            val requestLine = readLine(input) ?: return
            var authorization: String? = null
            var headers = 0
            while (true) {
                val line = readLine(input) ?: return
                if (line.isEmpty()) break
                if (++headers > 100) return
                if (line.startsWith("authorization:", ignoreCase = true)) authorization = line.substringAfter(':').trim()
            }
            val parts = requestLine.split(' ')
            if (parts.size < 2) return
            val (method, target) = parts

            when (val r = auth.check(method, target, authorization)) {
                DigestAuth.Result.OK -> Unit
                else -> {
                    respond(c, "401 Unauthorized", "text/plain", "Login required".toByteArray(),
                        "WWW-Authenticate: ${auth.challenge(stale = r == DigestAuth.Result.STALE)}\r\n")
                    return
                }
            }
            val path = target.substringBefore('?')
            val needs = if (path in CHANGES) "POST" else "GET"
            when {
                path !in PATHS -> respond(c, "404 Not Found", "text/plain", "Not found".toByteArray())
                method != needs -> respond(c, "405 Method Not Allowed", "text/plain", "$needs only".toByteArray(), "Allow: $needs\r\n")
                !handler.isCameraOn && path in PICTURES -> respond(c, "503 Service Unavailable", "text/plain", "Camera is off".toByteArray())
                path == "/stream" -> stream(c)
                path == "/snapshot.jpg" -> snapshot(c)
                path == "/api/status" -> json(c, handler.status())
                path == "/api/home-camera" -> json(c, handler.homeCamera(query(target)))
                else -> json(c, handler.control(query(target)))
            }
        } catch (_: Exception) {
            // viewer went away
        } finally {
            clients -= c
            runCatching { s.close() }
        }
    }

    private fun stream(c: Client) {
        FrameHub.viewerJoined(c)
        try {
            var frame = firstFrame()
            if (frame == null) { cameraNotReady(c); return }
            write(c) {
                it.write(
                    ("HTTP/1.1 200 OK\r\n" +
                        "Content-Type: multipart/x-mixed-replace; boundary=frame\r\n" +
                        "Cache-Control: no-store\r\n" +
                        "Connection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1)
                )
            }
            handler.onWatched(login)
            while (isRunning && handler.isCameraOn) {
                val f = frame ?: return
                write(c) {
                    it.write("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: ${f.jpeg.size}\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                    it.write(f.jpeg)
                    it.write(CRLF)
                }
                FrameHub.bytesSent.addAndGet(f.jpeg.size.toLong())
                // While the camera restarts, repeat the last picture so viewers don't time out.
                // If it stays silent, hang up rather than show a frozen print as live.
                frame = FrameHub.awaitNewer(f.seq, REPEAT_AFTER_MS)
                    ?: f.takeIf { System.currentTimeMillis() - it.time < GIVE_UP_AFTER_MS }
            }
        } finally {
            FrameHub.viewerLeft(c)
        }
    }

    private fun snapshot(c: Client) {
        FrameHub.poke()
        val f = firstFrame()
        if (f == null) { cameraNotReady(c); return }
        FrameHub.bytesSent.addAndGet(f.jpeg.size.toLong())
        respond(c, "200 OK", "image/jpeg", f.jpeg)
    }

    private fun firstFrame() = FrameHub.awaitFresh(maxAgeMs = 1_000, timeoutMs = 4_500)

    private fun cameraNotReady(c: Client) =
        respond(c, "503 Service Unavailable", "text/plain", "Camera is not ready, try again".toByteArray(), "Retry-After: 2\r\n")

    private fun json(c: Client, body: String) = respond(c, "200 OK", "application/json; charset=utf-8", body.toByteArray())

    private fun query(target: String): Map<String, String> =
        target.substringAfter('?', "").split('&').filter { '=' in it }.associate { it.substringBefore('=') to decode(it.substringAfter('=')) }

    private fun decode(s: String) = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

    private fun respond(c: Client, status: String, type: String, body: ByteArray, extra: String = "") = write(c) {
        it.write(
            ("HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\n" +
                "Cache-Control: no-store\r\n${extra}Connection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1)
        )
        it.write(body)
    }

    private inline fun write(c: Client, block: (OutputStream) -> Unit) {
        c.writingSince = SystemClock.elapsedRealtime()
        block(c.socket.getOutputStream())
        c.writingSince = 0L
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val ch = input.read()
            if (ch == -1 || sb.length > 4096) return null
            if (ch == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(ch.toChar())
        }
    }

    companion object {
        private val PICTURES = setOf("/stream", "/snapshot.jpg")
        private val CHANGES = setOf("/api/control", "/api/home-camera")
        private val PATHS = PICTURES + CHANGES + "/api/status"
        private const val MAX_CONNECTIONS = 16
        private const val WRITE_TIMEOUT_MS = 10_000L
        private const val REPEAT_AFTER_MS = 2_000L
        private const val GIVE_UP_AFTER_MS = 20_000L
        private val CRLF = "\r\n".toByteArray()
    }
}

/** Tailscale gives every device an address from 100.64.0.0 to 100.127.255.255. */
fun isTailscale(a: InetAddress): Boolean {
    val b = a.address
    return b.size == 4 && b[0].toInt() == 100 && (b[1].toInt() and 0xC0) == 64
}
