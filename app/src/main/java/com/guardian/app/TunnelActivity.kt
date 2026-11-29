package com.guardian.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.net.VpnService
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.wireguard.config.Config
import java.io.BufferedReader
import java.io.StringReader

/**
 * "Hide my IP" — the optional tunnel screen. Two clearly-labelled paths, neither
 * in the default face (this is one tap deeper, experimental):
 *
 *   A. Tor (free, easiest)  — hands off to Orbot. No account, no config.
 *   B. VPN provider (faster) — paste/scan a WireGuard config. (QR scan next.)
 *
 * Noxa runs no servers; both paths use infrastructure the user trusts.
 * This increment wires the Tor hand-off and keeps saving the WireGuard config;
 * actually establishing the WireGuard tunnel comes in a later increment.
 */
class TunnelActivity : Activity() {

    private lateinit var input: EditText
    private lateinit var wgSwitch: Switch
    private lateinit var wgStatus: TextView
    @Volatile private var busy = false        // switching on/off right now: don't "correct" the switch

    companion object {
        const val PREFS = "guardian_tunnel"
        const val KEY_CONFIG = "wg_config"
        const val KEY_BLOCK = "block_in_tunnel"
        const val ORBOT_PKG = "org.torproject.android"
        private const val REQ_VPN = 7
        private const val REQ_IMPORT = 8
        private const val MAX_CONFIG_BYTES = 64 * 1024
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // v1.16: the config shows a private key — keep it out of screenshots and the recent-apps preview.
        window.setFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE, android.view.WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(buildUi())
    }

    /** v1.17: the tunnel may have changed while this screen was away (the public Wi-Fi guard, Android's VPN
     *  settings, another VPN app) - show what is true now. */
    override fun onResume() {
        super.onResume()
        if (busy || !::wgSwitch.isInitialized) return
        val up = TunnelController.isUp
        if (wgSwitch.isChecked != up) {
            setSwitch(up)
            wgStatus.text = if (up) "Tunnel ON." else "Tunnel is off."
        }
    }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_main)
            setPadding(dp(20), dp(24), dp(20), dp(24))
        }

        root.addView(BackBar.build(this))
        root.addView(title("Hide my IP"))
        root.addView(muted(
            "Use this on untrusted networks (public Wi-Fi) to hide your real IP. " +
            "You don't need it at home. Noxa runs no servers — both options " +
            "below route through something you trust."
        ).apply { setPadding(0, dp(6), 0, dp(20)) })

        // ---- Path A: Tor (free, easiest) ------------------------------------
        root.addView(title("Free & easy — Tor").apply { textSize = 17f })
        root.addView(muted(
            "No account, no payment, nothing to set up. A bit slower. Uses the free " +
            "Tor app (Orbot): tap below, turn Tor on there, and your IP is hidden."
        ).apply { setPadding(0, dp(4), 0, dp(10)) })
        root.addView(Button(this).apply {
            text = "Use Tor (via Orbot)"
            setBackgroundResource(R.drawable.btn_dark)
            setTextColor(Color.WHITE)
            setOnClickListener { useTor() }
        })

        root.addView(divider())

        // ---- Path B: WireGuard provider (faster) ----------------------------
        root.addView(title("Faster — a VPN provider").apply { textSize = 17f })
        root.addView(muted(
            "Faster than Tor. Works with ANY WireGuard provider you trust — " +
            "Proton (free tier), Mullvad, IVPN — or your own server. Scanning a QR " +
            "code is coming soon; for now, paste the config here and save it, then " +
            "use the switch at the bottom."
        ).apply { setPadding(0, dp(4), 0, dp(10)) })

        input = EditText(this).apply {
            hint = "[Interface]\nPrivateKey = ...\nAddress = ...\n[Peer]\nPublicKey = ...\nEndpoint = host:51820\nAllowedIPs = 0.0.0.0/0"
            setHintTextColor(Color.parseColor("#55627A"))
            setTextColor(Color.WHITE); textSize = 13f
            setBackgroundResource(R.drawable.field_dark)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            gravity = Gravity.TOP
            minLines = 7
            isSingleLine = false
            setText(SecretBox.loadTunnelConfig(this@TunnelActivity))
        }
        root.addView(input)
        root.addView(Button(this).apply {
            text = "Import config from file (.conf)"
            setBackgroundResource(R.drawable.btn_dark)
            setTextColor(Color.WHITE)
            setOnClickListener { launchImport() }
        })
        root.addView(Button(this).apply {
            text = "Check & save config"
            setBackgroundResource(R.drawable.btn_primary)
            setTextColor(Color.WHITE)
            setOnClickListener { saveConfig() }
        })
        root.addView(muted("Saved only on this phone — nothing is sent anywhere.").apply {
            textSize = 12f; setPadding(0, dp(12), 0, 0)
        })

        // The combo: block ads/trackers while the tunnel is on (default ON).
        root.addView(Switch(this).apply {
            text = "  Block ads & trackers in the tunnel"
            setTextColor(Color.WHITE); textSize = 15f
            isChecked = getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_BLOCK, true)
            setPadding(0, dp(18), 0, 0)
            setOnCheckedChangeListener { v, on ->
                val p = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                if (on) p.edit().putBoolean(KEY_BLOCK, true).apply()
                // v1.17.1: off weakens the blocking - with a parent lock that takes the PIN, like the switches around it
                else ParentLock.gate(this@TunnelActivity, "stop blocking ads in the tunnel", onCancel = { v.isChecked = true }) {
                    p.edit().putBoolean(KEY_BLOCK, false).apply()
                }
            }
        })
        root.addView(muted("Routes the tunnel's DNS through a tracker-blocking resolver, so you get " +
            "IP-hidden AND blocking together. Turn off only if a provider's DNS misbehaves.")
            .apply { textSize = 12f; setPadding(0, dp(4), 0, dp(10)) })

        // v1.16.3: only shown when the Family filter or Safe search is on.
        if (TunnelController.familyOn(this)) {
            val s = familySwitch()
            famSwitch = s
            root.addView(s)
            root.addView(muted("On: the tunnel uses a family resolver (AdGuard Family DNS). Adult sites stay " +
                "blocked and safe search stays on, but fewer ads are caught (about 80% instead of 95%). " +
                "Off: more ads blocked (HaGeZi DNS), adult sites are NOT blocked while the tunnel is on. " +
                "Applies the next time the tunnel is switched on.")
                .apply { textSize = 12f; setPadding(0, dp(4), 0, dp(10)) })
        }

        // The on/off switch for the WireGuard tunnel (the real "Hide my IP").
        wgStatus = muted(if (TunnelController.isUp) "Tunnel ON." else "Tunnel is off.")
            .apply { setPadding(0, dp(8), 0, dp(6)) }
        root.addView(wgStatus)
        wgSwitch = Switch(this).apply {
            text = "  Hide my IP (turn tunnel on)"
            setTextColor(Color.WHITE); textSize = 16f
            isChecked = TunnelController.isUp
            setOnCheckedChangeListener { _, on -> if (on) askThenTurnOn() else turnTunnelOff() }
        }
        root.addView(wgSwitch)

        // v1.12: public Wi-Fi guard — the tunnel switches itself on and off.
        root.addView(Switch(this).apply {
            text = "  Turn on by itself on public Wi-Fi"
            setTextColor(Color.WHITE); textSize = 15f
            isChecked = getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(NetworkWatcher.KEY_AUTO, true)
            setPadding(0, dp(18), 0, 0)
            setOnCheckedChangeListener { _, on ->
                getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(NetworkWatcher.KEY_AUTO, on).apply()
            }
        })
        root.addView(muted("On a Wi-Fi with no password, or one with a login page (hotel, airport, " +
            "café), Noxa turns this tunnel on after you've logged in, and back off when you leave — " +
            "then normal blocking resumes. Needs a saved config above. Noxa can't see Wi-Fi names " +
            "(that would need your location), only whether the Wi-Fi is open. Stays off while a " +
            "parent lock or bedtime is on: those need Noxa's own filter.")
            .apply { textSize = 12f; setPadding(0, dp(4), 0, dp(10)) })

        return ScrollView(this).apply { addView(root) }
    }

    private fun useTor() {
        val launch = packageManager.getLaunchIntentForPackage(ORBOT_PKG)
        if (launch != null) {
            Toast.makeText(this, "Opening Orbot — turn Tor ON there to hide your IP.",
                Toast.LENGTH_LONG).show()
            startActivity(launch)
        } else {
            Toast.makeText(this, "Get Orbot (the free Tor app), then come back.",
                Toast.LENGTH_LONG).show()
            val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$ORBOT_PKG"))
            try {
                startActivity(market)
            } catch (e: Exception) {
                startActivity(Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://play.google.com/store/apps/details?id=$ORBOT_PKG")))
            }
        }
    }

    /** v1.17.1: with a parent lock, the tunnel's settings are the parent's - saving or clearing them takes the PIN. */
    private fun saveConfig() = ParentLock.gate(this, "change the tunnel settings") { saveConfigNow() }

    private fun saveConfigNow() {
        val text = input.text.toString().trim()
        // Validate with the real WireGuard parser before saving, so the user gets
        // told immediately if the config is malformed (not later when connecting).
        if (text.isNotEmpty()) {
            try {
                Config.parse(BufferedReader(StringReader(text)))
            } catch (e: Exception) {
                Toast.makeText(this, "That isn't a valid WireGuard config:\n${e.message}",
                    Toast.LENGTH_LONG).show()
                return
            }
        }
        SecretBox.saveTunnelConfig(this, text)
        Toast.makeText(this, if (text.isEmpty()) "Cleared" else "✓ Valid config saved on this phone",
            Toast.LENGTH_SHORT).show()
    }

    private var famSwitch: Switch? = null

    private fun familySwitch(): Switch = Switch(this).apply {
        text = "  Block adult sites in the tunnel too"
        setTextColor(Color.WHITE); textSize = 15f
        isChecked = TunnelController.familyInTunnel(this@TunnelActivity)
        setPadding(0, dp(8), 0, 0)
        setOnCheckedChangeListener { _, on -> onFamilySwitch(on) }
    }

    /** Switching it off weakens the family filter: with a parent lock that takes the PIN. */
    private fun onFamilySwitch(on: Boolean) {
        if (on) { TunnelController.setFamilyInTunnel(this, true); return }
        ParentLock.gate(this, "allow adult sites in the tunnel", onCancel = { setFamilySwitch(true) }) {
            TunnelController.setFamilyInTunnel(this, false)
        }
    }

    private fun setFamilySwitch(on: Boolean) {
        val s = famSwitch ?: return
        s.setOnCheckedChangeListener(null)
        s.isChecked = on
        s.setOnCheckedChangeListener { _, o -> onFamilySwitch(o) }
    }

    /** v1.16.1: in tunnel mode Noxa's own filter rests, and with it bedtime, per-app rules and the
     *  gambling part of the family filter. With a parent lock set, that takes the PIN. */
    private fun askThenTurnOn() =
        ParentLock.gate(this, "turn on Hide my IP", onCancel = { setSwitch(false) }) { turnTunnelOn() }

    private fun turnTunnelOn() {
        val cfg = SecretBox.loadTunnelConfig(this)
        if (cfg.isBlank()) {
            Toast.makeText(this, "Paste & save a WireGuard config first.", Toast.LENGTH_SHORT).show()
            setSwitch(false); return
        }
        // The app already has VPN consent from Guardian's blocker, so prepare()
        // is usually null; handle the prompt just in case it was revoked.
        val prep = VpnService.prepare(this)
        if (prep != null) { startActivityForResult(prep, REQ_VPN); return }
        // Only one VPN at a time — stop Guardian's blocking VPN to free the slot.
        TunnelHandover.remember(this)          // v1.16.2: so the filter comes back when the tunnel ends
        startService(Intent(this, GuardianVpnService::class.java).setAction(GuardianVpnService.ACTION_STOP)
            .putExtra(ParentLock.EXTRA_UNLOCKED, true))         // the tunnel takes over: still protected
        NetworkWatcher.userTookOver(this)      // a tunnel the user starts is theirs, not the guard's
        val block = getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_BLOCK, true)
        wgStatus.text = "Connecting…"
        busy = true
        Thread {
            try {
                TunnelController.up(this, cfg, block)
                val family = TunnelController.familyWanted(this)
                runOnUiThread {
                    wgStatus.text = if (family)
                        "Tunnel ON — IP hidden; adult sites, ads & trackers blocked in-tunnel " +
                        "(via AdGuard Family DNS: fewer ads caught, about 80%. The switch above changes that)."
                    else if (block)
                        "Tunnel ON — IP hidden; ads & trackers blocked in-tunnel " +
                        "(via HaGeZi DNS — Noxa's counter pauses in tunnel mode)."
                    else "Tunnel ON — IP hidden. (Noxa's blocking & counter pause in tunnel mode.)"
                }
            } catch (e: Exception) {
                Log.w("Guardian", "tunnel up failed: $e")
                val back = TunnelHandover.restore(this)      // never left with no tunnel AND no filter
                runOnUiThread {
                    wgStatus.text = "Couldn't connect: ${e.message}" + (if (back) " Noxa's own blocking is back on." else "")
                    setSwitch(false)
                }
            } finally {
                busy = false
            }
        }.start()
    }

    private fun turnTunnelOff() {
        wgStatus.text = "Turning off…"
        NetworkWatcher.userTookOver(this)
        busy = true
        Thread {
            try {
                TunnelController.down(this)
                val back = TunnelHandover.restore(this)      // v1.16.2: Noxa's own filter takes the slot back
                runOnUiThread { wgStatus.text = if (back) "Tunnel is off. Noxa's own blocking is back on." else "Tunnel is off." }
            } finally {
                busy = false
            }
        }.start()
    }

    /** Set the switch state WITHOUT firing the listener (avoids recursion). */
    private fun setSwitch(on: Boolean) {
        wgSwitch.setOnCheckedChangeListener(null)
        wgSwitch.isChecked = on
        wgSwitch.setOnCheckedChangeListener { _, o -> if (o) askThenTurnOn() else turnTunnelOff() }
    }

    /** Step 7 — import a WireGuard .conf via the system file picker (no camera,
     *  no new dependency). Works great with providers that give a file (Proton). */
    private fun launchImport() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"                    // .conf can be text/plain or octet-stream
        }
        try { startActivityForResult(i, REQ_IMPORT) }
        catch (e: Exception) { Toast.makeText(this, "No file picker available.", Toast.LENGTH_SHORT).show() }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_VPN) {
            if (resultCode == RESULT_OK) turnTunnelOn() else setSwitch(false)
        } else if (requestCode == REQ_IMPORT && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            try {
                // v1.17.1: a WireGuard config is a few lines; a huge wrong file ran the app out of memory
                val text = contentResolver.openInputStream(uri)?.use { s ->
                    val buf = ByteArray(MAX_CONFIG_BYTES + 1); var n = 0
                    while (n < buf.size) { val r = s.read(buf, n, buf.size - n); if (r < 0) break; n += r }
                    if (n > MAX_CONFIG_BYTES) throw IllegalArgumentException("it is too big to be a WireGuard config")
                    String(buf, 0, n, Charsets.UTF_8)
                }
                if (!text.isNullOrBlank()) { input.setText(text); saveConfig() }  // validates + saves
            } catch (e: Exception) {
                Toast.makeText(this, "Couldn't read that file: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    // --- tiny view helpers ---------------------------------------------------
    private fun title(t: String) = TextView(this).apply {
        text = t; setTextColor(Color.WHITE); textSize = 24f
        setTypeface(typeface, Typeface.BOLD)
    }

    private fun muted(t: String) = TextView(this).apply {
        text = t; setTextColor(Color.parseColor("#8AA0B2")); textSize = 13f
    }

    private fun divider() = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
            .apply { topMargin = dp(22); bottomMargin = dp(22) }
        setBackgroundColor(Color.parseColor("#222B36"))
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
