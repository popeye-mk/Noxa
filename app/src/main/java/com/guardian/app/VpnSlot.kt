package com.guardian.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/**
 * v1.17: questions about Android's one VPN slot that have no side effects.
 *
 * VpnService.prepare() is not a question: for an app the user allowed before, it makes that app the active
 * VPN again and cuts off whatever VPN was running (a work VPN, Tailscale). So it is only called when nothing
 * else holds the slot (review of 28 Nov 2026).
 */
object VpnSlot {
    /** Is some VPN up right now? Asked only while Noxa's own filter and tunnel are down, so a VPN found here
     *  belongs to another app. */
    fun anyVpnUp(ctx: Context): Boolean = try {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }
    } catch (_: Exception) { false }

    /** Is the phone on a network that isn't metered (Wi-Fi, Ethernet)? Read from the real networks under any
     *  VPN, which Android reports as metered. False when unsure. */
    fun unmeteredUp(ctx: Context): Boolean = try {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        cm.allNetworks.any { n ->
            val c = cm.getNetworkCapabilities(n)
            c != null && !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        }
    } catch (_: Exception) { false }
}
