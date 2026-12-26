package com.platecam

import java.net.Inet4Address
import java.net.NetworkInterface

enum class LinkKind { TAILSCALE, LAN, OTHER }

data class Endpoint(val kind: LinkKind, val address: String, val iface: String) {
    fun url(port: Int) = "http://$address:$port"
}

object NetUtils {
    fun endpoints(): List<Endpoint> = runCatching {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { ni ->
                ni.inetAddresses.toList().filterIsInstance<Inet4Address>().map { a ->
                    Endpoint(classify(a, ni.name), a.hostAddress ?: "", ni.name)
                }
            }
            .filter { it.address.isNotEmpty() }
            .distinctBy { it.address }
            .sortedBy { it.kind.ordinal }
    }.getOrDefault(emptyList())

    fun primaryUrl(port: Int): String? =
        endpoints().firstOrNull { it.kind == LinkKind.LAN }?.url(port)
            ?: endpoints().firstOrNull()?.url(port)

    private fun classify(a: Inet4Address, iface: String): LinkKind {
        val b0 = a.address[0].toInt() and 0xFF
        val b1 = a.address[1].toInt() and 0xFF
        // Tailscale hands out addresses from the CGNAT range 100.64.0.0/10.
        if (b0 == 100 && b1 in 64..127) return LinkKind.TAILSCALE
        val wifiLike = iface.startsWith("wlan") || iface.startsWith("eth") ||
            iface.startsWith("ap") || iface.startsWith("swlan") || iface.startsWith("rndis")
        return if (wifiLike && a.isSiteLocalAddress) LinkKind.LAN else LinkKind.OTHER
    }
}
