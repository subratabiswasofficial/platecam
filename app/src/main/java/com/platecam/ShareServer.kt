package com.platecam

import android.os.SystemClock
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * The password-protected server behind "Share to Workbench".
 *
 *  GET /stream        MJPEG, boundary "frame"
 *  GET /snapshot.jpg  newest picture
 *
 * It listens on the phone's Wi-Fi address only (not mobile data, not a VPN) and answers
 * private-network peers only. It is separate from [MjpegServer], which has no login.
 */
class ShareServer(val host: String, val port: Int, user: String, pass: String) {

    private class Client(val socket: Socket) {
        /** When the current write began, or 0 while nothing is being written. */
        @Volatile var writingSince = 0L
    }

    private val auth = DigestAuth(user, pass)
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "platecam-share").apply { isDaemon = true } }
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
        thread(name = "platecam-share-accept", isDaemon = true) {
            while (isRunning) {
                val s = try { ss.accept() } catch (_: IOException) { break }
                if (clients.size >= MAX_CONNECTIONS || !isLocal(s.inetAddress)) { runCatching { s.close() }; continue }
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
        FrameHub.share.clear() // wakes stream threads waiting for a picture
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

    private fun isLocal(a: InetAddress?) = a != null && (a.isSiteLocalAddress || a.isLinkLocalAddress || a.isLoopbackAddress)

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
            if (method != "GET") {
                respond(c, "405 Method Not Allowed", "text/plain", "GET only".toByteArray(), "Allow: GET\r\n")
                return
            }
            when (target.substringBefore('?')) {
                "/stream" -> stream(c)
                "/snapshot.jpg" -> snapshot(c)
                else -> respond(c, "404 Not Found", "text/plain", "Not found".toByteArray())
            }
        } catch (_: Exception) {
            // viewer went away
        } finally {
            clients -= c
            runCatching { s.close() }
        }
    }

    private fun stream(c: Client) {
        FrameHub.shareJoined()
        FrameHub.viewers[c] = Viewer(c.socket.inetAddress?.hostAddress.orEmpty(), System.currentTimeMillis(), workbench = true)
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
            while (isRunning) {
                val f = frame ?: return
                write(c) {
                    it.write("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: ${f.jpeg.size}\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                    it.write(f.jpeg)
                    it.write(CRLF)
                }
                FrameHub.bytesSent.addAndGet(f.jpeg.size.toLong())
                // While the camera restarts, repeat the last picture so viewers don't time out.
                // If it stays silent, hang up rather than show a frozen print as live.
                frame = FrameHub.share.awaitNewer(f.seq, REPEAT_AFTER_MS)
                    ?: f.takeIf { System.currentTimeMillis() - it.time < GIVE_UP_AFTER_MS }
            }
        } finally {
            FrameHub.viewers.remove(c)
            FrameHub.shareLeft()
        }
    }

    private fun snapshot(c: Client) {
        FrameHub.pokeShare()
        val f = firstFrame()
        if (f == null) { cameraNotReady(c); return }
        FrameHub.bytesSent.addAndGet(f.jpeg.size.toLong())
        respond(c, "200 OK", "image/jpeg", f.jpeg)
    }

    private fun firstFrame() = FrameHub.share.awaitFresh(maxAgeMs = 1_000, timeoutMs = 4_500)

    private fun cameraNotReady(c: Client) =
        respond(c, "503 Service Unavailable", "text/plain", "Camera is not ready, try again".toByteArray(), "Retry-After: 2\r\n")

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
        private const val MAX_CONNECTIONS = 16
        private const val WRITE_TIMEOUT_MS = 10_000L
        private const val REPEAT_AFTER_MS = 2_000L
        private const val GIVE_UP_AFTER_MS = 20_000L
        private val CRLF = "\r\n".toByteArray()
    }
}
