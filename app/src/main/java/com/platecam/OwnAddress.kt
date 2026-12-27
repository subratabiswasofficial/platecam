package com.platecam

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import java.net.Inet4Address
import java.net.InetAddress

/** Follows one of this phone's own IPv4 addresses: the one on Wi-Fi, or the one Tailscale gave it. Never mobile data. */
class OwnAddress(ctx: Context, private val kind: Kind, private val handler: Handler, private val onChange: () -> Unit) {
    enum class Kind { WIFI, TAILSCALE }

    private val cm = ctx.getSystemService(ConnectivityManager::class.java)
    private val known = LinkedHashMap<Network, String>()

    /** Main thread only. Null while there is no connection of this kind. */
    val current: String? get() = known.values.firstOrNull()

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) {
            val ip = lp.linkAddresses.map { it.address }.firstOrNull(::fits)?.hostAddress
            update { if (ip != null) known[network] = ip else known.remove(network) }
        }

        override fun onLost(network: Network) = update { known.remove(network) }
    }

    /** Another VPN than Tailscale doesn't count: its other users could be strangers. */
    private fun fits(a: InetAddress) = when (kind) {
        Kind.WIFI -> a is Inet4Address && !a.isLinkLocalAddress && !a.isLoopbackAddress
        Kind.TAILSCALE -> isTailscale(a)
    }

    fun start() {
        val request = NetworkRequest.Builder()
        when (kind) {
            Kind.WIFI -> request.addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            Kind.TAILSCALE -> request.addTransportType(NetworkCapabilities.TRANSPORT_VPN).removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        }
        cm.registerNetworkCallback(request.build(), callback, handler)
    }

    fun stop() {
        runCatching { cm.unregisterNetworkCallback(callback) }
    }

    private inline fun update(block: () -> Unit) {
        val before = current
        block()
        if (current != before) onChange()
    }
}
