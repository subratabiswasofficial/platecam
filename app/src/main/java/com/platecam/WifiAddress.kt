package com.platecam

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import java.net.Inet4Address

/** Follows this phone's own Wi-Fi IPv4 address, ignoring mobile data and VPNs. */
class WifiAddress(ctx: Context, private val handler: Handler, private val onChange: () -> Unit) {
    private val cm = ctx.getSystemService(ConnectivityManager::class.java)
    private val known = LinkedHashMap<Network, String>()

    /** Main thread only. Null while Wi-Fi is not connected. */
    val current: String? get() = known.values.firstOrNull()

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) {
            val ip = lp.linkAddresses.map { it.address }.filterIsInstance<Inet4Address>()
                .firstOrNull { !it.isLinkLocalAddress && !it.isLoopbackAddress }?.hostAddress
            update { if (ip != null) known[network] = ip else known.remove(network) }
        }

        override fun onLost(network: Network) = update { known.remove(network) }
    }

    fun start() = cm.registerNetworkCallback(
        NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), callback, handler
    )

    fun stop() {
        runCatching { cm.unregisterNetworkCallback(callback) }
    }

    private inline fun update(block: () -> Unit) {
        val before = current
        block()
        if (current != before) onChange()
    }
}
