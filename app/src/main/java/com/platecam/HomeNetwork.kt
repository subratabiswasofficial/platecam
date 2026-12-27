package com.platecam

import java.io.IOException
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.Socket

/**
 * The home Wi-Fi. Tailscale doesn't let other apps tie themselves to the Wi-Fi network, so this takes the normal way,
 * which leads there because Tailscale only carries its own addresses. Coming from this phone's Wi-Fi address,
 * nothing can stray onto mobile data or into Tailscale.
 */
class HomeNetwork : Lan {
    /** This phone's own address on Wi-Fi, or null. */
    @Volatile var ownAddress: String? = null

    override fun find(host: String): InetAddress? {
        val own = own() ?: return null
        val found = if (host.endsWith(".local", ignoreCase = true)) listOfNotNull(LocalName.find(host, own))
        else runCatching { InetAddress.getAllByName(host).toList() }.getOrDefault(emptyList())
        // Only a device at home: never this phone itself, and never something on the internet.
        return found.firstOrNull { it is Inet4Address && it.isSiteLocalAddress && it != own }
    }

    override fun connect(to: InetSocketAddress, timeoutMs: Int): Socket {
        val own = own() ?: throw IOException("No Wi-Fi")
        val s = Socket()
        try {
            // Little is kept waiting on the way, so the picture stays fresh.
            s.receiveBufferSize = 64 * 1024
            s.bind(InetSocketAddress(own, 0))
            s.connect(to, timeoutMs)
        } catch (e: Exception) {
            runCatching { s.close() }
            throw e
        }
        return s
    }

    private fun own() = ownAddress?.let(InetAddress::getByName)
}

/** Finds names like workbench-camera.local, by asking everyone on the network. Older phones can't do that themselves. */
object LocalName {
    /** [own] is this phone's address on the network to ask. */
    fun find(host: String, own: InetAddress): InetAddress? = runCatching {
        MulticastSocket(InetSocketAddress(own, 0)).use { socket ->
            socket.networkInterface = NetworkInterface.getByInetAddress(own)
            socket.soTimeout = 700
            val question = question(host)
            val everyone = InetSocketAddress(InetAddress.getByAddress(byteArrayOf(224.toByte(), 0, 0, 251.toByte())), 5353)
            // Wi-Fi often drops messages to everyone.
            repeat(5) {
                socket.send(DatagramPacket(question, question.size, everyone))
                val until = System.nanoTime() + 700_000_000L
                while (System.nanoTime() < until) {
                    val packet = DatagramPacket(ByteArray(1500), 1500)
                    try { socket.receive(packet) } catch (_: java.net.SocketTimeoutException) { break }
                    answer(packet.data.copyOf(packet.length), host)?.let { return it }
                }
            }
            null
        }
    }.getOrNull()

    /** A DNS question for one name's IPv4 address. */
    fun question(host: String): ByteArray {
        val name = host.split('.').flatMap { listOf(it.length.toByte()) + it.toByteArray().toList() }.toByteArray()
        return byteArrayOf(0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0) + name + byteArrayOf(0, 0, 1, 0, 1)
    }

    /** The IPv4 address that a DNS answer gives for this name. */
    fun answer(b: ByteArray, host: String): InetAddress? = runCatching {
        fun u16(at: Int) = (b[at].toInt() and 255 shl 8) or (b[at + 1].toInt() and 255)
        /** The name at a place, and where what follows it begins. */
        fun name(start: Int): Pair<String, Int> {
            val parts = mutableListOf<String>()
            var at = start
            var after = -1
            var jumps = 0
            while (true) {
                val n = b[at].toInt() and 255
                if (n == 0) { if (after < 0) after = at + 1; break }
                if (n >= 192) {
                    if (after < 0) after = at + 2
                    if (++jumps > 10) return "" to after
                    at = u16(at) and 0x3FFF
                } else {
                    parts += String(b, at + 1, n)
                    at += n + 1
                }
            }
            return parts.joinToString(".") to after
        }
        if (b[2].toInt() and 0x80 == 0) return null
        var at = 12
        repeat(u16(4)) { at = name(at).second + 4 }
        repeat(u16(6) + u16(8) + u16(10)) {
            val (who, rest) = name(at)
            val length = u16(rest + 8)
            if (u16(rest) == 1 && length == 4 && who.equals(host, ignoreCase = true)) return InetAddress.getByAddress(b.copyOfRange(rest + 10, rest + 14))
            at = rest + 10 + length
        }
        null
    }.getOrNull()
}
