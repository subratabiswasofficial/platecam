package com.platecam

import android.content.Context
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import org.json.JSONObject

/**
 * Tiny dependency-free HTTP/1.1 server. Listens on all interfaces, so it is
 * reachable over Wi-Fi and over the Tailscale tunnel alike. No auth, by design.
 *
 *  GET /                    web viewer
 *  GET /stream              MJPEG (multipart/x-mixed-replace)
 *  GET /snapshot.jpg        single JPEG
 *  GET /?action=stream      mjpg-streamer compatible (OctoPrint, Mainsail, Fluidd)
 *  GET /?action=snapshot    mjpg-streamer compatible
 *  GET /api/status          JSON
 *  GET|POST /api/control    torch, zoom, exposure, focus, fps, quality, resolution, camera
 */
class MjpegServer(context: Context, val port: Int, private val handler: Handler) {

    interface Handler {
        fun statusJson(): JSONObject
        fun control(params: Map<String, String>): JSONObject
    }

    private val appContext = context.applicationContext
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "platecam-http").apply { isDaemon = true } }
    private val sockets = ConcurrentHashMap.newKeySet<Socket>()
    private var serverSocket: ServerSocket? = null
    @Volatile private var running = false
    private val indexHtml: ByteArray by lazy { appContext.assets.open("index.html").use { it.readBytes() } }

    @Throws(IOException::class)
    fun start() {
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(port), 50)
        serverSocket = ss
        running = true
        thread(name = "platecam-accept", isDaemon = true) {
            while (running) {
                val s = try { ss.accept() } catch (_: IOException) { break }
                if (sockets.size >= MAX_CONNECTIONS) { runCatching { s.close() }; continue }
                sockets += s
                pool.execute { serve(s) }
            }
        }
    }

    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
        sockets.forEach { runCatching { it.close() } }
        sockets.clear()
        FrameHub.clear() // wakes any stream threads parked on the frame lock
        pool.shutdownNow()
    }

    private fun serve(s: Socket) {
        try {
            s.soTimeout = 15_000
            s.tcpNoDelay = true
            val input = s.getInputStream().buffered(8192)
            val requestLine = readLine(input) ?: return
            var contentLength = 0
            while (true) {
                val line = readLine(input) ?: return
                if (line.isEmpty()) break
                if (line.startsWith("content-length:", ignoreCase = true)) {
                    contentLength = line.substringAfter(':').trim().toIntOrNull()?.coerceIn(0, 8192) ?: 0
                }
            }
            val parts = requestLine.split(' ')
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val target = parts[1]
            val path = target.substringBefore('?')
            val params = HashMap(parseQuery(target.substringAfter('?', "")))
            if (method == "POST" && contentLength > 0) {
                val body = ByteArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val n = input.read(body, read, contentLength - read)
                    if (n < 0) break
                    read += n
                }
                params.putAll(parseQuery(String(body, 0, read, Charsets.UTF_8)))
            }

            val out = BufferedOutputStream(s.getOutputStream(), 64 * 1024)
            when {
                method == "OPTIONS" -> respond(out, 204, "text/plain", ByteArray(0))
                path == "/" && params["action"] == "stream" -> stream(s, out)
                path == "/" && params["action"] == "snapshot" -> snapshot(out)
                path == "/" || path == "/index.html" -> respond(out, 200, "text/html; charset=utf-8", indexHtml)
                path == "/stream" || path == "/stream.mjpg" || path == "/video" -> stream(s, out)
                path == "/snapshot.jpg" || path == "/snapshot" || path == "/shot.jpg" -> snapshot(out)
                path == "/api/status" -> json(out, handler.statusJson())
                path == "/api/control" -> json(out, handler.control(params))
                path == "/favicon.ico" -> respond(out, 204, "text/plain", ByteArray(0))
                else -> respond(out, 404, "text/plain", "Not found".toByteArray())
            }
        } catch (_: Exception) {
            // client went away; nothing to do
        } finally {
            sockets.remove(s)
            runCatching { s.close() }
        }
    }

    private fun stream(s: Socket, out: OutputStream) {
        s.soTimeout = 0
        out.write(
            ("HTTP/1.1 200 OK\r\n" +
                "Content-Type: multipart/x-mixed-replace; boundary=$BOUNDARY\r\n" +
                "Cache-Control: no-store, no-cache, must-revalidate, max-age=0\r\n" +
                "Pragma: no-cache\r\n" +
                "Connection: close\r\n" +
                "Access-Control-Allow-Origin: *\r\n" +
                "X-Accel-Buffering: no\r\n\r\n").toByteArray(Charsets.ISO_8859_1)
        )
        out.flush()
        FrameHub.clientJoined()
        FrameHub.viewers[s] = Viewer(s.inetAddress?.hostAddress.orEmpty(), System.currentTimeMillis(), workbench = false)
        try {
            var seq = -1L
            while (running && !s.isClosed) {
                val f = FrameHub.awaitNewer(seq, 5_000) ?: continue
                seq = f.seq
                out.write(
                    ("--$BOUNDARY\r\nContent-Type: image/jpeg\r\nContent-Length: ${f.jpeg.size}\r\n" +
                        "X-Timestamp: ${f.time}\r\n\r\n").toByteArray(Charsets.ISO_8859_1)
                )
                out.write(f.jpeg)
                out.write(CRLF)
                out.flush()
                FrameHub.bytesSent.addAndGet(f.jpeg.size.toLong())
            }
        } finally {
            FrameHub.viewers.remove(s)
            FrameHub.clientLeft()
        }
    }

    private fun snapshot(out: OutputStream) {
        FrameHub.poke()
        val f = FrameHub.awaitFresh(maxAgeMs = 1_500, timeoutMs = 4_000) ?: FrameHub.latest
        if (f == null) {
            respond(out, 503, "text/plain", "Camera is starting, try again".toByteArray())
            return
        }
        FrameHub.bytesSent.addAndGet(f.jpeg.size.toLong())
        respond(out, 200, "image/jpeg", f.jpeg)
    }

    private fun json(out: OutputStream, o: JSONObject) =
        respond(out, 200, "application/json; charset=utf-8", o.toString().toByteArray())

    private fun respond(out: OutputStream, code: Int, type: String, body: ByteArray) {
        val reason = when (code) { 200 -> "OK"; 204 -> "No Content"; 404 -> "Not Found"; 503 -> "Service Unavailable"; else -> "OK" }
        out.write(
            ("HTTP/1.1 $code $reason\r\n" +
                "Content-Type: $type\r\n" +
                "Content-Length: ${body.size}\r\n" +
                "Cache-Control: no-store\r\n" +
                "Access-Control-Allow-Origin: *\r\n" +
                "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n" +
                "Connection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1)
        )
        out.write(body)
        out.flush()
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c == -1) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            if (sb.length > 8192) return null
            sb.append(c.toChar())
        }
    }

    private fun parseQuery(q: String): Map<String, String> =
        q.split('&').filter { it.isNotEmpty() }.associate {
            val k = it.substringBefore('=')
            val v = it.substringAfter('=', "")
            dec(k) to dec(v)
        }

    private fun dec(s: String) = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

    companion object {
        private const val BOUNDARY = "platecamframe"
        private const val MAX_CONNECTIONS = 32
        private val CRLF = "\r\n".toByteArray()
    }
}
