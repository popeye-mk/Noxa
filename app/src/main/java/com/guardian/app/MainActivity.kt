package com.guardian.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.CompoundButton
import android.widget.Switch
import android.widget.TextView

/**
 * The entire user interface for Phase 1: one switch.
 *
 * Tap it on -> Android asks permission to create the local VPN -> Guardian
 * starts protecting. No settings, no configuration, no jargon. A live counter
 * shows "X tracking attempts blocked" so the protection is visible, not silent.
 */
class MainActivity : Activity() {

    private lateinit var toggle: Switch
    private lateinit var status: TextView
    private lateinit var counter: TextView
    private lateinit var week: WeekChartView
    private lateinit var checkup: TextView
    private val ui = Handler(Looper.getMainLooper())

    // The main switch means "am I protected?" — ON if EITHER the blocker or the
    // tunnel is active. Turning it OFF stops whichever one is running.
    private val toggleListener = CompoundButton.OnCheckedChangeListener { _, checked ->
        if (checked) {
            requestStart()
        } else {
            // v1.14 parent lock: switching off asks the PIN first; cancelled = the switch stays on.
            ParentLock.gate(this, "turn protection off", onCancel = { syncSwitch(true) }) {
                if (TunnelController.isUp) {
                    // Protected by the tunnel — turning the master switch off stops it.
                    status.text = getString(R.string.off)
                    status.setTextColor(android.graphics.Color.parseColor("#8FA0BC"))
                    TunnelHandover.forget(this@MainActivity)      // switched off on purpose: nothing comes back by itself
                    Thread { TunnelController.down(this@MainActivity) }.start()
                } else {
                    stopService()
                }
            }
        }
    }

    private fun syncSwitch(on: Boolean) {
        toggle.setOnCheckedChangeListener(null)
        toggle.isChecked = on
        toggle.setOnCheckedChangeListener(toggleListener)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        addLinkCheckShortcut()
        toggle = findViewById(R.id.toggle)
        status = findViewById(R.id.status)
        counter = findViewById(R.id.counter)
        week = findViewById(R.id.week)
        checkup = findViewById(R.id.checkup)
        checkup.setOnClickListener { startActivity(Intent(this, CheckupActivity::class.java)) }
        DailyStats.load(this)

        toggle.setOnCheckedChangeListener(toggleListener)

        // One tap deeper: the Phase 2 per-app dashboard. The default screen stays
        // just the switch — this button is the only added surface.
        findViewById<Button>(R.id.details).setOnClickListener {
            startActivity(Intent(this, AppsActivity::class.java))
        }
        findViewById<Button>(R.id.live).setOnClickListener {
            startActivity(Intent(this, LiveActivity::class.java))
        }
        ensureNotificationPermission()
        maybeShowIntro()
        AppUpdater.autoCheck(this)
    }

    /** Android 13+ hides the foreground "protecting you" notification unless the
     *  user grants POST_NOTIFICATIONS at runtime — and aggressive OEM builds
     *  (e.g. Xiaomi HyperOS) then kill a foreground service whose notification
     *  isn't visible, which silently stops protection. Ask once, up front. */
    private fun ensureNotificationPermission() {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 2)
        }
    }

    /** Step 6 — a one-time, plain-language "what is this" on first launch. */
    private fun maybeShowIntro() {
        val prefs = getSharedPreferences("guardian_ui", MODE_PRIVATE)
        if (prefs.getBoolean("seen_intro", false)) return
        AlertDialog.Builder(this)
            .setTitle("Welcome to Noxa")
            .setMessage(
                "Noxa blocks ads, trackers and malware across your WHOLE phone — " +
                "every app, not just the browser.\n\n" +
                "• Flip the switch on to start. That's the whole setup.\n" +
                "• \"Per-app details\" shows who's tracking you, and lets you block any app.\n" +
                "• On public Wi-Fi, \"Hide my IP\" adds a private tunnel.\n\n" +
                "Free forever. Nothing leaves your device — you can check the code yourself."
            )
            .setPositiveButton("Get started") { _, _ ->
                prefs.edit().putBoolean("seen_intro", true).apply()
            }
            .setCancelable(false)
            .show()
    }

    /** Whenever the screen comes to the front, show the switch's REAL state —
     *  it may be running because Always-on VPN started it without the app open. */
    override fun onPause() {
        super.onPause()
        ui.removeCallbacksAndMessages(null)   // no ticking while the screen is hidden
    }

    override fun onResume() {
        super.onResume()
        ui.removeCallbacksAndMessages(null)
        tick()
        val blockerOn = GuardianVpnService.isRunning.get()
        val tunnelOn = TunnelController.isUp
        val protectedNow = blockerOn || tunnelOn      // ON = protected by EITHER
        toggle.setOnCheckedChangeListener(null)       // don't fire the listener while syncing
        toggle.isChecked = protectedNow
        toggle.setOnCheckedChangeListener(toggleListener)
        updateCheckupHint(protectedNow)
        // The switch stays ON in tunnel mode (you ARE protected) — it must never
        // slide to "off" and look like protection died just because the blocker
        // handed the single VPN slot to the tunnel.
        when {
            tunnelOn -> {
                status.text = "🌐  Protected — tunnel mode, your IP is hidden"
                status.setTextColor(android.graphics.Color.parseColor("#4CC38A"))
            }
            blockerOn -> {
                status.text = getString(R.string.on)
                status.setTextColor(android.graphics.Color.parseColor("#4CC38A"))
            }
            GuardianVpnService.isPaused(this) -> {
                val at = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT)
                    .format(java.util.Date(GuardianVpnService.pausedUntil(this)))
                status.text = "⏸  Paused — back on by itself at about $at (or flip the switch)"
                status.setTextColor(android.graphics.Color.parseColor("#E5A84D"))
            }
            else -> {
                status.text = getString(R.string.off)
                status.setTextColor(android.graphics.Color.parseColor("#8FA0BC"))
            }
        }
    }

    /** v1.8: a quiet one-line nudge when something weakens protection. */
    private fun updateCheckupHint(protectedNow: Boolean) {
        val pm = getSystemService(android.os.PowerManager::class.java)
        val issues = ArrayList<String>()
        val batteryConfirmed = getSharedPreferences("guardian_ui", MODE_PRIVATE)
            .getBoolean(CheckupActivity.KEY_BATTERY_CONFIRMED, false)
        if (protectedNow && !pm.isIgnoringBatteryOptimizations(packageName) && !batteryConfirmed) issues += "battery"
        if (!getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled()) issues += "alerts"
        if (!GuardianVpnService.encryptedDns.get()) issues += "encryption"
        checkup.visibility = if (issues.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
        checkup.text = "🛡 ${issues.size} thing(s) could make protection stronger — tap to check"
    }

    private fun requestStart() {
        val prepare = VpnService.prepare(this)
        if (prepare != null) startActivityForResult(prepare, 1) // asks the user
        else onActivityResult(1, RESULT_OK, null)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1 && resultCode == RESULT_OK) {
            startService(Intent(this, GuardianVpnService::class.java)
                .setAction(GuardianVpnService.ACTION_START))
            status.text = getString(R.string.on)
            askBatteryExemption()
        } else {
            // v1.17: without firing the listener - with a parent lock it asked the PIN to "turn protection off",
            // and Cancel left the switch ON while nothing was protected
            syncSwitch(false)
        }
    }

    /** v1.2 keep-alive: one system dialog ("Allow Noxa to ignore battery
     *  optimization?") replaces six buried settings steps. Asked right after
     *  protection first turns on — the moment the user has committed. Without
     *  it, battery managers silently kill the VPN after a while. */
    private fun askBatteryExemption() {
        val pm = getSystemService(android.os.PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) return
        // Ask ONCE, ever. Some OEMs (MIUI) never report the exemption as
        // granted, which would make us nag on every start — never nag.
        val prefs = getSharedPreferences("guardian_ui", MODE_PRIVATE)
        if (prefs.getBoolean("battery_asked", false)) return
        prefs.edit().putBoolean("battery_asked", true).apply()
        try {
            startActivity(Intent(
                android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                android.net.Uri.parse("package:$packageName")))
        } catch (_: Exception) { /* some OEMs hide this screen — manual covers them */ }
    }

    private fun stopService() {
        startService(Intent(this, GuardianVpnService::class.java)
            .setAction(GuardianVpnService.ACTION_STOP)
            .putExtra(ParentLock.EXTRA_UNLOCKED, true))        // the PIN was checked by the gate
        status.text = getString(R.string.off)
    }

    /** Refresh the live "blocked" count once a second while the screen is open. */
    private fun tick() {
        // Show the larger of the live counter and the saved total, so the number
        // stays continuous even if the service was killed and restarted.
        val live = GuardianVpnService.blockedCount.get()
        val saved = getSharedPreferences(GuardianVpnService.PREFS, MODE_PRIVATE)
            .getLong(GuardianVpnService.KEY_BLOCKED, 0L)
        counter.text = getString(R.string.blocked_count, maxOf(live, saved))
        week.setDays(DailyStats.lastDays(7))
        ui.postDelayed({ tick() }, 1000)
    }

    /** v1.13: long-press Noxa's icon → "Check copied link". */
    private fun addLinkCheckShortcut() {
        if (android.os.Build.VERSION.SDK_INT < 25) return
        try {
            val sm = getSystemService(android.content.pm.ShortcutManager::class.java) ?: return
            val sc = android.content.pm.ShortcutInfo.Builder(this, "check_link")
                .setShortLabel("Check copied link")
                .setLongLabel("Check copied link")
                .setIcon(android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_tile_shield))
                .setIntent(Intent(this, LinkCheckActivity::class.java)
                    .setAction(LinkCheckActivity.ACTION_CHECK_CLIPBOARD))
                .build()
            sm.dynamicShortcuts = listOf(sc)
        } catch (_: Exception) {}
    }
}
