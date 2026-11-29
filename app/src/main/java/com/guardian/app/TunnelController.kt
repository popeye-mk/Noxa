package com.guardian.app

import android.content.Context
import android.util.Log
import com.wireguard.android.backend.Backend
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import java.io.BufferedReader
import java.io.StringReader

/**
 * Brings the WireGuard tunnel up/down using the official userspace backend
 * (GoBackend). One tunnel, mode-switched against Guardian's blocking VpnService
 * (Android allows only one VPN at a time), so turning this ON pauses blocking.
 *
 * setState() does real network I/O (the handshake) — always call up()/down()
 * OFF the main thread.
 */
object TunnelController {

    private const val TAG = "Guardian"
    private var backend: Backend? = null

    @Volatile var isUp = false
        private set

    @Volatile private var appCtx: Context? = null
    @Volatile private var downByUs = false          // our own down(): not "taken away"

    private val tunnel = object : Tunnel {
        override fun getName(): String = "guardian"
        override fun onStateChange(newState: Tunnel.State) {
            val wasUp = isUp
            isUp = newState == Tunnel.State.UP
            Log.i(TAG, "tunnel state -> $newState")
            val ctx = appCtx ?: return
            if (wasUp && newState == Tunnel.State.DOWN && !downByUs) takenAway(ctx)
        }
    }

    /** v1.17 (audit of 28 Nov 2026): Android ended the tunnel - "Disconnect" in the phone's VPN settings, or
     *  another VPN app took over. Before, that left the phone with neither tunnel nor filter, without a word,
     *  and on a child's phone it was a way off without the PIN. Now Noxa's own filter comes back (when Android
     *  still lets it), the user is told, and a home server hears it at once. */
    private fun takenAway(ctx: Context) {
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            try {
                if (isUp) return@postDelayed                      // it came back meanwhile
                ctx.getSharedPreferences(GuardianVpnService.PREFS, Context.MODE_PRIVATE).edit()
                    .putLong(GuardianVpnService.KEY_TAKEN_AWAY, System.currentTimeMillis()).apply()
                NetworkWatcher.userTookOver(ctx)                  // the public Wi-Fi guard no longer owns it
                // Another VPN app took the slot (a work VPN, Tailscale): on an adult's phone that is their
                // choice and Noxa doesn't fight it. On a family device the filter comes back - a VPN app is
                // the classic way around it.
                val back = if (!TunnelHandover.familyDevice(ctx) && VpnSlot.anyVpnUp(ctx)) {
                    TunnelHandover.forget(ctx); false
                } else {
                    // v1.17.1: after "Disconnect" (or another VPN app) Noxa no longer holds the VPN slot, and a
                    // filter started without it gets nothing from Android: 1.17 said "back on" while nothing was
                    // filtered until the next watchdog tick. Take the slot back first. (No other VPN is up here,
                    // or this is a family device, where taking it back is the point.)
                    val mayRun = try { android.net.VpnService.prepare(ctx) == null } catch (_: Exception) { false }
                    TunnelHandover.restore(ctx) && mayRun
                }
                try { NoxaWidget.refreshAll(ctx) } catch (_: Exception) {}
                val text = "Hide my IP was switched off outside Noxa (another VPN app, or the phone's VPN settings). " +
                    (if (back) "Noxa's own blocking is back on." else "Nothing is blocked until you turn protection back on.")
                val mgr = ctx.getSystemService(android.app.NotificationManager::class.java)
                if (android.os.Build.VERSION.SDK_INT >= 26) mgr.createNotificationChannel(android.app.NotificationChannel(
                    "guardian_alerts", "Security alerts", android.app.NotificationManager.IMPORTANCE_HIGH))
                mgr.notify(6, Notif.builder(ctx, "guardian_alerts")
                    .setContentTitle("Hide my IP was switched off")
                    .setContentText(text).setStyle(android.app.Notification.BigTextStyle().bigText(text))
                    .setSmallIcon(android.R.drawable.stat_sys_warning)
                    .setContentIntent(android.app.PendingIntent.getActivity(ctx, 6,
                        android.content.Intent(ctx, MainActivity::class.java), android.app.PendingIntent.FLAG_IMMUTABLE))
                    .setAutoCancel(true).build())
                if (HomeReport.isOn(ctx)) Thread {
                    try { HomeReport.send(ctx) } catch (_: Exception) {}
                }.start()
            } catch (e: Exception) { Log.w(TAG, "tunnel taken away: $e") }
        }, 3000)
    }

    private fun backend(ctx: Context): Backend =
        backend ?: GoBackend(ctx.applicationContext).also { backend = it }

    /** Parse the config and bring the tunnel UP. When [blockTrackers] is true we
     *  override the config's DNS with a tracker-blocking resolver (the combo:
     *  IP hidden AND trackers blocked). With the Family filter or Safe search on,
     *  a family resolver is used whatever [blockTrackers] says. Throws on failure
     *  so the UI can report it. */
    @Synchronized          // v1.17: the public Wi-Fi guard and the user can't both bring it up at once
    fun up(ctx: Context, configText: String, blockTrackers: Boolean) {
        appCtx = ctx.applicationContext
        val dns = TunnelDns.choose(blockTrackers, familyWanted(ctx))
        val text = if (dns != null) TunnelDns.withDns(configText, dns) else configText
        val cfg = Config.parse(BufferedReader(StringReader(text)))
        downByUs = true            // a DOWN while we bring it up (replacing a running tunnel) is ours too
        backend(ctx).setState(tunnel, Tunnel.State.UP, cfg)
        downByUs = false
        isUp = true
        try { NoxaWidget.refreshAll(ctx) } catch (_: Exception) {}
    }

    /** The Family filter or Safe search is switched on (read from the saved choice:
     *  Noxa's own filter, which normally holds it, is stopped in tunnel mode). */
    fun familyOn(ctx: Context): Boolean =
        ctx.getSharedPreferences(FamilyFilter.PREFS, Context.MODE_PRIVATE).getBoolean("on", false) ||
            ctx.getSharedPreferences(SafeSearch.PREFS, Context.MODE_PRIVATE).getBoolean("on", false)

    /** v1.16.3: "Block adult sites in the tunnel too" (the tunnel screen; default on). The family resolver
     *  catches about 80% of the ad-block test, HaGeZi DNS about 95% - no free resolver does both, so the
     *  owner of the phone decides. Behind the parent PIN when there is one. */
    private const val KEY_FAMILY_IN_TUNNEL = "family_in_tunnel"
    fun familyInTunnel(ctx: Context): Boolean =
        ctx.getSharedPreferences(TunnelActivity.PREFS, Context.MODE_PRIVATE).getBoolean(KEY_FAMILY_IN_TUNNEL, true)
    fun setFamilyInTunnel(ctx: Context, on: Boolean) {
        ctx.getSharedPreferences(TunnelActivity.PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_FAMILY_IN_TUNNEL, on).apply()
    }

    /** Does the tunnel use the family resolver? */
    fun familyWanted(ctx: Context): Boolean = TunnelDns.familyResolver(familyOn(ctx), familyInTunnel(ctx))

    /** Bring the tunnel DOWN. Safe to call even if it was never up. */
    @Synchronized
    fun down(ctx: Context) {
        downByUs = true
        try {
            backend(ctx).setState(tunnel, Tunnel.State.DOWN, null)
        } catch (e: Exception) {
            Log.w(TAG, "tunnel down: $e")
        }
        isUp = false
        try { NoxaWidget.refreshAll(ctx) } catch (_: Exception) {}
    }
}

/**
 * Which DNS the tunnel uses. Pure (no Android, no WireGuard), unit-tested.
 *
 * Noxa's own filter can't run while the tunnel holds the one VPN slot, so the
 * blocking is done by the resolver the tunnel's DNS points at.
 */
object TunnelDns {
    // HaGeZi DNS ("Full Protection", Nuremberg + Falkenstein) — blocks ads, trackers
    // and threats at the resolver with HaGeZi Multi Pro + TIF; free, EU, no
    // per-query logs. v1.15.1: was AdGuard DNS, which caught 79% of the ad-block
    // test's hosts vs 95% for HaGeZi Pro (Noxa's own filter: 97%).
    const val BLOCKING = "DNS = 159.69.155.94, 188.34.161.210"

    // v1.16.1: AdGuard Family DNS — adult sites blocked and safe search forced, on
    // top of ads and trackers. HaGeZi DNS blocks no adult sites, so with the
    // Family filter on, the tunnel (which the public Wi-Fi guard even switches on
    // by itself) was a way straight past it. Fewer ads caught
    // (about 79% vs 95%), but on a child's device the family filter comes first.
    const val FAMILY = "DNS = 94.140.14.15, 94.140.15.16"

    /** The family resolver is used when a family feature is on AND the owner kept "adult sites in the tunnel" blocked. */
    fun familyResolver(familyFeatureOn: Boolean, keepInTunnel: Boolean): Boolean = familyFeatureOn && keepInTunnel

    /** The DNS line to force into the config; null = keep the config's own DNS. */
    fun choose(blockTrackers: Boolean, familyOn: Boolean): String? = when {
        familyOn -> FAMILY
        blockTrackers -> BLOCKING
        else -> null
    }

    /** Force the [Interface] DNS line of a WireGuard config to [dnsLine]. */
    fun withDns(config: String, dnsLine: String): String {
        val out = StringBuilder()
        var inInterface = false
        var dnsDone = false
        for (raw in config.lines()) {
            val t = raw.trim()
            if (t.startsWith("[")) {
                if (inInterface && !dnsDone) { out.append(dnsLine).append('\n'); dnsDone = true }
                inInterface = t.substringBefore('#').trim().equals("[Interface]", ignoreCase = true)   // "[Interface] # phone"
                out.append(raw).append('\n'); continue
            }
            if (inInterface && t.startsWith("DNS", ignoreCase = true)) {
                if (!dnsDone) { out.append(dnsLine).append('\n'); dnsDone = true }
                continue   // drop the config's original DNS line
            }
            out.append(raw).append('\n')
        }
        if (inInterface && !dnsDone) out.append(dnsLine).append('\n')
        return out.toString()
    }
}
