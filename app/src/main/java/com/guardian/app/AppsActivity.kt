package com.guardian.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CompoundButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/**
 * "Who's tracking you" — one tap deeper than the main switch.
 *
 * Friendly-first layout (the app is for non-technical people): your apps are
 * the star of the screen — real icons, plain names, ranked by how often each
 * tried to track you, each with a "block it entirely" switch. All the technical
 * controls (encrypted DNS, tunnel, allowlist, update, exclude, always-on) live
 * behind ONE "Settings & tools" button, so the default view stays calm.
 *
 * Built programmatically — no layout files.
 */
class AppsActivity : Activity() {

    // v1.14 TV/D-pad: the remote's focus is pinned switch → Settings & tools → first app row,
    // because Android's own focus search skipped the button on a TV (Stoyan, 2026-10-17).
    private var dohSwitch: Switch? = null
    private var toolsButton: Button? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppStats.load(this)
        setContentView(buildUi())
        // v1.11: opened from "X may not be working" — go straight to its fix.
        intent?.getStringExtra(EXTRA_FIX_PKG)?.let { pkg -> showFixOptions(label(pkg), pkg) }
        // v1.16: opened from "this device's own software keeps reaching scam servers".
        intent?.getStringExtra(EXTRA_BLOCK_PKG)?.let { pkg -> showBlockOffer(label(pkg), pkg) }
    }

    override fun onResume() {
        super.onResume()
        setContentView(buildUi())   // refresh counts when returning to the screen
    }

    private fun label(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) { prettyPkg(pkg) }

    /** Last resort for system apps with no user-facing name: turn
     *  "com.miui.msa.global" into "Miui Msa Global" — still nicer than a raw id. */
    private fun prettyPkg(pkg: String): String =
        pkg.substringAfterLast('.').replace('_', ' ')
            .replaceFirstChar { it.uppercase() }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_main)
            setPadding(dp(20), dp(24), dp(20), dp(20))
        }

        root.addView(BackBar.build(this))
        root.addView(TextView(this).apply {
            text = "Who's tracking you"
            setTextColor(Color.WHITE); textSize = 24f
            setTypeface(typeface, Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = "Your apps, ranked by how often they tried to track you. Tap one for details, or use the switch to block it completely."
            setTextColor(Color.parseColor("#8FA0BC")); textSize = 13f
            setPadding(0, dp(4), 0, dp(14))
        })

        // Plain-language summary across all apps (the green headline number).
        root.addView(TextView(this).apply {
            text = Explanations.header(GuardianVpnService.blockedCount.get())
            setTextColor(Color.parseColor("#4CC38A")); textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, dp(14))
        })

        // Everyday privacy toggle (kept out because it's a simple on/off, not a menu).
        root.addView(dohToggleRow())

        // ALL the technical controls collapse into one calm button.
        root.addView(Button(this).apply {
            text = "⚙  Settings & tools"
            setBackgroundResource(R.drawable.btn_dark)
            setTextColor(Color.WHITE)
            setOnClickListener { showToolsMenu() }
            id = View.generateViewId(); isFocusable = true
            toolsButton = this
            dohSwitch?.let { sw -> nextFocusUpId = sw.id; sw.nextFocusDownId = id }
        })

        root.addView(TextView(this).apply {
            text = "YOUR APPS"
            setTextColor(Color.parseColor("#61708C")); textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = 0.08f
            setPadding(dp(4), dp(18), 0, dp(4))
        })

        val apps = AppStats.seenApps().sortedByDescending { AppStats.blocked[it] ?: 0L }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (apps.isEmpty()) {
            list.addView(TextView(this).apply {
                text = "Nothing yet. Turn Noxa on and use your phone for a bit — then come back to see who's been tracking you."
                setTextColor(Color.parseColor("#8FA0BC"))
                setPadding(dp(4), dp(24), dp(4), 0)
            })
        } else {
            for ((i, pkg) in apps.withIndex()) {
                val r = row(pkg)
                if (i == 0) {                                   // the remote: button ↔ first row
                    r.id = View.generateViewId()
                    toolsButton?.let { b -> b.nextFocusDownId = r.id; r.nextFocusUpId = b.id }
                }
                list.addView(r)
            }
        }
        // The list fills the rest of the screen and scrolls; the header above
        // stays put — so the tools never push the apps off-screen.
        root.addView(ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            addView(list)
        })
        return root
    }

    private fun row(pkg: String): View {
        val blocked = AppStats.blocked[pkg] ?: 0L
        val name = label(pkg)

        val icon = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply {
                rightMargin = dp(12)
            }
            try { setImageDrawable(packageManager.getApplicationIcon(pkg)) }
            catch (e: Exception) { setImageResource(android.R.drawable.sym_def_app_icon) }
        }

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        col.addView(TextView(this).apply {
            text = name; setTextColor(Color.WHITE); textSize = 16f
        })
        col.addView(TextView(this).apply {
            if (blocked > 0) {
                text = "🛡  ${"%,d".format(blocked)} tracking attempts blocked"
                setTextColor(Color.parseColor("#4CC38A"))
            } else {
                text = "No tracking seen yet"
                setTextColor(Color.parseColor("#61708C"))
            }
            textSize = 13f
        })
        if (AppStats.isNoFilter(pkg)) {
            col.addView(TextView(this).apply {
                text = "⚠ Not filtered (bypasses Noxa)"
                setTextColor(Color.parseColor("#C7923E")); textSize = 12f
            })
        }

        val block = Switch(this).apply {
            isChecked = AppStats.isFirewalled(pkg)
            thumbTintList = resources.getColorStateList(R.color.switch_thumb, theme)
            trackTintList = resources.getColorStateList(R.color.switch_track, theme)
        }
        guardSwitch(block, weakerWhen = false, what = "let this app online again") {
            AppStats.setFirewalled(this@AppsActivity, pkg, it)
        }

        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(10), dp(8), dp(10))
            addView(icon)
            addView(col)
            addView(block)
            setOnClickListener { showDetail(name, pkg) }
            isFocusable = true                        // TV/D-pad focus
            setBackgroundResource(R.drawable.row_focus)
        }
    }

    /** Extra-privacy toggle: encrypted DNS (DoH). Plain-language label. */
    private fun dohToggleRow(): View {
        val label = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(this@AppsActivity).apply {
                text = "Hide my browsing from Wi-Fi & my provider"
                setTextColor(Color.WHITE); textSize = 15f
            })
            addView(TextView(this@AppsActivity).apply {
                text = "Encrypts your lookups (DoH). Leave on."
                setTextColor(Color.parseColor("#8FA0BC")); textSize = 12f
            })
        }
        val sw = Switch(this).apply {
            id = View.generateViewId()
            dohSwitch = this
            isChecked = GuardianVpnService.encryptedDns.get()
            thumbTintList = resources.getColorStateList(R.color.switch_thumb, theme)
            trackTintList = resources.getColorStateList(R.color.switch_track, theme)
        }
        guardSwitch(sw, weakerWhen = false, what = "switch off encrypted DNS") {
            GuardianVpnService.setEncryptedDns(this@AppsActivity, it)
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(6), dp(4), dp(14))
            addView(label); addView(sw)
        }
    }

    /** All the advanced controls, in one calm plain-language menu. */
    /** v1.11: the things people actually use. Updates (lists and app) and the
     *  check-up happen by themselves, so they have no buttons here any more. */
    private fun showToolsMenu() {
        val items = arrayOf(
            "🛡  Protection check-up",
            "📡  Live — watch it happen",
            "✓  Allowed & blocked sites",
            "🔧  Fix an app that won't work",
            "🌍  DNS provider (who answers lookups)",
            "🕵  Find the app behind pop-up ads",
            "🌐  Hide my IP (private tunnel)",
            "🔄  Check for updates now",
            "⚙  More settings…"
        )
        AlertDialog.Builder(this)
            .setTitle("Settings & tools")
            .setItems(items) { _, i ->
                when (i) {
                    0 -> startActivity(Intent(this, CheckupActivity::class.java))
                    1 -> startActivity(Intent(this, LiveActivity::class.java))
                    2 -> showSiteLists()
                    3 -> showExcludePicker()
                    4 -> showDnsProviderPicker()
                    5 -> startActivity(Intent(this, AdwareActivity::class.java))
                    6 -> startActivity(Intent(this, TunnelActivity::class.java))
                    7 -> checkForUpdatesNow()
                    8 -> showMoreMenu()
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    /** 1.14.4: the daily check, right now — "Noxa 1.14.4 is available" or "You have the latest version". */
    private fun checkForUpdatesNow() {
        Toast.makeText(this, "Checking the releases page…", Toast.LENGTH_SHORT).show()
        Thread {
            val msg = try { AppUpdater.checkNow(this) } catch (e: Exception) { "Couldn't check: ${e.message}" }
            runOnUiThread { if (!isFinishing) Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }
        }.start()
    }

    private fun showSiteLists() {
        AlertDialog.Builder(this)
            .setTitle("Allowed & blocked sites")
            .setItems(arrayOf(
                "✓  Allowed sites (never block these)",
                "⛔  My blocked sites (always block these)"
            )) { _, i ->
                startActivity(Intent(this, AllowlistActivity::class.java)
                    .putExtra(AllowlistActivity.EXTRA_BLOCK, i == 1))
            }
            .setNegativeButton("Back") { _, _ -> showToolsMenu() }
            .show()
    }

    /** Rarely needed: set once and forget. */
    private fun showMoreMenu() {
        ScamShield.load(this)
        SafeSearch.load(this)
        val items = arrayOf(
            "🧱  Strict scam protection: " + (if (ScamShield.isOn) "ON" else "off"),
            "💾  Back up / restore my settings",
            "📄  Save my report (CSV)",
            "🏠  Report to my home server: " + (if (HomeReport.isOn(this)) "ON" else "off"),
            "🔐  Parent lock: " + (if (ParentLock.isOn(this)) "ON" else "off"),
            "🌙  Bedtime: " + Bedtime.summary(this),
            "🔎  Safe search: " + (if (SafeSearch.isOn) "ON" else "off"),
            "👨‍👩‍👧  Family filter: " + (if (getSharedPreferences(FamilyFilter.PREFS, MODE_PRIVATE).getBoolean("on", false)) "ON" else "off"),
            "🪤  Catch apps that use their own DNS: " + (if (GuardianVpnService.catchOwnDns(this)) "ON" else "off")
        )
        AlertDialog.Builder(this)
            .setTitle("More settings")
            .setItems(items) { _, i ->
                when (i) {
                    0 -> showStrictDialog()
                    1 -> AlertDialog.Builder(this)
                        .setTitle("Back up / restore")
                        .setItems(arrayOf("💾  Back up my settings to a file", "📂  Restore from a backup file")) { _, j ->
                            if (j == 0) pickFile(Intent.ACTION_CREATE_DOCUMENT, REQ_BACKUP)
                            // v1.17: a restore can add allowed sites and unfiltered apps - with a parent
                            // lock that takes the PIN (audit of 28 Nov 2026: an edited backup got round it)
                            else ParentLock.gate(this, "restore settings from a backup") {
                                pickFile(Intent.ACTION_OPEN_DOCUMENT, REQ_RESTORE)
                            }
                        }
                        .setNegativeButton("Back") { _, _ -> showMoreMenu() }
                        .show()
                    2 -> exportCsv()
                    3 -> startActivity(Intent(this, HomeActivity::class.java))
                    4 -> ParentLock.manage(this) { showMoreMenu() }
                    5 -> Bedtime.manage(this) { showMoreMenu() }
                    6 -> SafeSearch.manage(this) { showMoreMenu() }
                    7 -> FamilyFilter.manage(this) { showMoreMenu() }
                    8 -> showCatchDnsDialog()
                }
            }
            .setNegativeButton("Back") { _, _ -> showToolsMenu() }
            .show()
    }

    // --- v1.6 backup / restore (Android's own file picker: no storage permission)
    private fun pickFile(action: String, req: Int) {
        val i = Intent(action).addCategory(Intent.CATEGORY_OPENABLE).apply {
            if (req == REQ_BACKUP) {
                type = "application/json"
                putExtra(Intent.EXTRA_TITLE, "noxa-settings.json")
            } else {
                type = "*/*"   // many pickers don't tag .json files as JSON
            }
        }
        try { startActivityForResult(i, req) }
        catch (_: Exception) {
            Toast.makeText(this, "This device has no file picker (common on TVs).", Toast.LENGTH_LONG).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        val msg = try {
            when (requestCode) {
                REQ_BACKUP -> {
                    contentResolver.openOutputStream(uri, "wt")!!.use {
                        it.write(AppStats.exportSettings().toByteArray(Charsets.UTF_8))
                    }
                    "Backup saved. Keep it somewhere safe."
                }
                REQ_RESTORE -> {
                    // A settings file is tiny; refuse anything big (wrong file).
                    val bytes = contentResolver.openInputStream(uri)!!.use { it.readCapped(512 * 1024) }
                        ?: throw IllegalArgumentException("That file is too big to be a Noxa backup.")
                    val result = AppStats.importSettings(this, String(bytes, Charsets.UTF_8))
                    setContentView(buildUi())
                    result
                }
                else -> return
            }
        } catch (e: IllegalArgumentException) { e.message ?: "Couldn't read that file." }
        catch (e: Exception) { "Couldn't use that file: ${e.message}" }
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    /** readBytes with a cap: null if the stream is longer than [max]. */
    private fun java.io.InputStream.readCapped(max: Int): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = read(buf)
            if (n < 0) return out.toByteArray()
            out.write(buf, 0, n)
            if (out.size() > max) return null
        }
    }

    /** v1.8: pick the upstream resolver; applies to the next lookup, live.
     *  v1.17: behind the parent PIN - a resolver of the child's choosing can answer safe search's lookups
     *  with the normal, unfiltered search (audit of 28 Nov 2026). */
    private fun showDnsProviderPicker() {
        ParentLock.gate(this, "change who answers lookups") { showDnsProviderPickerNow() }
    }

    private fun showDnsProviderPickerNow() {
        DnsProviders.load(this)
        val list = DnsProviders.BUILT_IN
        val labels = list.map { p ->
            "${p.name}" + (dnsSpeed[p.id]?.let { if (it < 0) "  ·  no answer" else "  ·  $it ms" } ?: "") +
                (if (p.id == dnsFastest) "  ⚡ fastest" else "") + "\n${p.blurb}"
        } + "Your own server…"
        val cur = DnsProviders.current
        val checked = list.indexOfFirst { it.id == cur.id }.let { if (it < 0) list.size else it }
        val fb = DnsProviders.fallbackInfo()?.let { (f, c) -> "\n${c.name} isn't answering — using ${f.name} for a few minutes (automatic)." } ?: ""
        AlertDialog.Builder(this)
            .setTitle("Who answers allowed lookups?$fb")
            .setSingleChoiceItems(labels.toTypedArray(), checked) { d, i ->
                if (i < list.size) {
                    DnsProviders.select(this, list[i].id)
                    Toast.makeText(this, "Using ${list[i].name} from now on.", Toast.LENGTH_SHORT).show()
                    d.dismiss()
                } else { d.dismiss(); showCustomDnsDialog() }
            }
            .setNeutralButton("Test speed") { _, _ -> testDnsSpeed() }
            .setNegativeButton("Close", null)
            .show()
    }

    private val dnsSpeed = HashMap<String, Long>()     // provider id -> ms, -1 = no answer
    private var dnsFastest: String? = null

    /** v1.11: time one real lookup at each provider from THIS network and
     *  mark the fastest (Noxa's own traffic bypasses its VPN, so this measures
     *  the direct path). Nothing is sent but one "example.com" query each. */
    private fun testDnsSpeed() {
        Toast.makeText(this, "Testing… (a few seconds)", Toast.LENGTH_SHORT).show()
        Thread {
            for (p in DnsProviders.BUILT_IN) dnsSpeed[p.id] = DnsSpeed.measure(p.ip)
            dnsFastest = dnsSpeed.filterValues { it >= 0 }.minByOrNull { it.value }?.key
            runOnUiThread { if (!isFinishing && !isDestroyed) showDnsProviderPickerNow() }   // v1.17.1: the screen may be gone
        }.start()
    }

    private fun showCustomDnsDialog() {
        val col = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val ip = android.widget.EditText(this).apply {
            hint = "Server IP, e.g. 192.168.1.1"; isSingleLine = true
            if (DnsProviders.current.id == DnsProviders.CUSTOM_ID) setText(DnsProviders.current.ip)
        }
        val doh = android.widget.EditText(this).apply {
            hint = "Encrypted DNS URL (optional), https://…/dns-query"; isSingleLine = true
            if (DnsProviders.current.id == DnsProviders.CUSTOM_ID) setText(DnsProviders.current.doh ?: "")
        }
        col.addView(ip); col.addView(doh)
        AlertDialog.Builder(this)
            .setTitle("Your own DNS server")
            .setView(col)
            .setPositiveButton("Use it") { _, _ ->
                val p = DnsProviders.selectCustom(this, ip.text.toString(), doh.text.toString())
                Toast.makeText(this, if (p != null) "Using ${p.ip} from now on." else
                    "That's not a valid IPv4 address / https URL — nothing changed.", Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** v1.16: apps and firmware that ask a public DNS server directly were never seen. Optional. */
    private fun showCatchDnsDialog() {
        val on = GuardianVpnService.catchOwnDns(this)
        AlertDialog.Builder(this)
            .setTitle("Catch apps that use their own DNS")
            .setMessage(
                "Some apps — and the built-in software of some cheap tablets and TVs — ignore the phone's settings and " +
                "ask a public DNS server (like 8.8.8.8 or 1.1.1.1) directly. Noxa never saw those lookups.\n\n" +
                "With this on, lookups to ${GuardianVpnService.PUBLIC_RESOLVERS.size} well-known public DNS addresses " +
                "go through Noxa's filter too, and encrypted DNS to those addresses gets no answer, so the app falls " +
                "back to normal lookups.\n\n" +
                "Honest limit: an app that tests the internet by contacting one of those addresses may say " +
                "\"no connection\". If that happens, switch this off again.\n\n" +
                "It is " + (if (on) "ON." else "off."))
            .setPositiveButton(if (on) "Turn off" else "Turn on") { _, _ ->
                val apply = {
                    GuardianVpnService.setCatchOwnDns(this, !on)
                    reapplyProtection(if (on) "No longer catching apps' own DNS." else "Now catching apps that use their own DNS.")
                }
                if (on) ParentLock.gate(this, "stop catching apps' own DNS", action = apply) else apply()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    /** v1.16: a system app that keeps reaching scam servers — offer to cut it off completely. */
    private fun showBlockOffer(name: String, pkg: String) {
        val blocked = AppStats.isFirewalled(pkg)
        AlertDialog.Builder(this)
            .setTitle(name)
            .setMessage(
                "\"$name\" came with this device and keeps trying to reach known scam or malware servers. " +
                "Noxa blocked every attempt.\n\n" +
                (if (blocked) "It is already cut off from the internet completely.\n\n"
                 else "You can cut it off from the internet completely: it then reaches nothing at all while Noxa is on.\n\n") +
                "If it is something you use (a mail or chat app can show a scam link without being bad itself), " +
                "leave it. If you don't recognise it, block it — and in its app settings, tap \"Disable\" if the " +
                "phone allows it.\n\nSoftware built into a device can't be removed by an app. If it really is " +
                "malware, only the maker's update or another device gets rid of it; blocking keeps it quiet.")
            .setPositiveButton(if (blocked) "Close" else "Block it completely") { _, _ ->
                if (!blocked) {
                    AppStats.setFirewalled(this, pkg, true)
                    Toast.makeText(this, "$name is cut off from the internet.", Toast.LENGTH_LONG).show()
                    setContentView(buildUi())
                }
            }
            .setNeutralButton("Its app settings") { _, _ ->
                try {
                    startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:$pkg")))
                } catch (_: Exception) {}
            }
            .setNegativeButton("Not now", null)
            .show()
    }

    /** v1.17: switching [sw] to [weakerWhen] weakens protection, so with a parent lock it asks the PIN first;
     *  a cancelled or wrong PIN puts the switch back. The other direction needs nothing. */
    private fun guardSwitch(sw: CompoundButton, weakerWhen: Boolean, what: String, change: (Boolean) -> Unit) {
        lateinit var listener: CompoundButton.OnCheckedChangeListener
        listener = CompoundButton.OnCheckedChangeListener { b, on ->
            if (on != weakerWhen) change(on)
            else ParentLock.gate(this, what, onCancel = {
                b.setOnCheckedChangeListener(null); b.isChecked = !on; b.setOnCheckedChangeListener(listener)
            }) { change(on) }
        }
        sw.setOnCheckedChangeListener(listener)
    }

    /** v1.10 optional strict mode — explained before it's switched on. */
    private fun showStrictDialog() {
        val on = ScamShield.isOn
        AlertDialog.Builder(this)
            .setTitle("Strict scam protection")
            .setMessage(
                "Blocks every website that uses one of ${ScamShield.size} web endings scammers use " +
                "most (like .cam, .loan, .bond). Normal endings like .com, .nl and .mk are never affected.\n\n" +
                "Strong protection against new scam sites that no list knows yet — but strict: a real " +
                "shop using one of those endings is blocked too. If that happens, Noxa tells you, and " +
                "you can allow the site under Allowed sites.\n\n" +
                "It is " + (if (on) "ON." else "off."))
            .setPositiveButton(if (on) "Turn off" else "Turn on") { _, _ ->
                val apply = {
                    ScamShield.setOn(this, !on)
                    Toast.makeText(this,
                        if (on) "Strict scam protection is off." else "Strict scam protection is on.",
                        Toast.LENGTH_SHORT).show()
                }
                if (on) ParentLock.gate(this, "switch off strict scam protection", action = apply) else apply()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    /** Tap an app -> plain-language breakdown + the "don't filter" escape hatch. */
    private fun showDetail(name: String, pkg: String) {
        val excluded = AppStats.isNoFilter(pkg)
        val extra = if (excluded)
            "\n\n⚠ Not filtered: this app bypasses Noxa completely (it works, " +
            "but nothing is blocked or counted for it)."
        else ""
        // v1.12: save mobile data — keep this app offline on mobile data only.
        val dataOff = AppStats.isMobileOff(pkg)
        val dataNote = if (dataOff)
            "\n\n📵 Blocked on mobile data: $name only goes online on Wi-Fi."
        else ""
        AlertDialog.Builder(this)
            .setTitle(name)
            .setMessage(Explanations.appDetail(name, pkg) + extra + dataNote)
            .setPositiveButton("Close", null)
            .setNegativeButton(if (dataOff) "Allow mobile data" else "Wi-Fi only") { _, _ ->
                val apply = {
                    AppStats.setMobileOff(this, pkg, !dataOff)
                    Toast.makeText(this,
                        if (!dataOff) "$name now goes online on Wi-Fi only — saves your mobile data."
                        else "$name can use mobile data again.",
                        Toast.LENGTH_LONG).show()
                }
                if (dataOff) ParentLock.gate(this, "let $name use mobile data", action = apply) else apply()
            }
            .setNeutralButton(if (excluded) "Filter this app again" else "Don't filter this app") { _, _ ->
                ParentLock.gate(this, "let $name bypass Noxa", action = {
                    AppStats.setNoFilter(this, pkg, !excluded)
                    reapplyProtection(if (!excluded) "$name will bypass Noxa." else "$name is filtered again.")
                })
            }
            .show()
    }

    /** Pick ANY installed app to exclude from Noxa (for apps that refuse to run
     *  while a VPN is active — Disney+, some banking apps, Android Auto). */
    private fun showExcludePicker() {
        val pm = packageManager
        val headless = listOf("com.google.android.projection.gearhead") // Android Auto (no icon)
            .filter { pkg -> try { pm.getApplicationInfo(pkg, 0); true } catch (e: Exception) { false } }
        val launchables = (
            pm.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0) +
            pm.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER), 0)
            )
            .map { it.activityInfo.packageName }
            .plus(headless)
            .distinct()
            .filter { it != packageName }
        // v1.11: the likely culprits first — apps already excluded, then apps
        // Noxa blocked something for in the last minutes (from the Live feed),
        // then everything else A–Z.
        val recent = LiveLog.recent().filter { it.verdict != LiveLog.Verdict.ALLOWED }
            .groupingBy { it.pkg }.eachCount()
        val apps = launchables.map { pkg -> Triple(label(pkg), pkg, recent[pkg] ?: 0) }
            .sortedWith(compareByDescending<Triple<String, String, Int>> { AppStats.isNoFilter(it.second) }
                .thenByDescending { it.third }.thenBy { it.first.lowercase() })
        val labels = apps.map { (name, pkg, n) ->
            when {
                AppStats.isNoFilter(pkg) -> "✓ $name — bypassing Noxa"
                n > 0 -> "$name — $n blocked just now"
                else -> name
            }
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Which app won't work?")
            .setItems(labels) { _, i -> showFixOptions(apps[i].first, apps[i].second) }
            .setNegativeButton("Close", null)
            .show()
    }

    /** v1.11: the gentle fix first (allow just what that app was blocked
     *  from), the big one second (bypass Noxa). Applied automatically. */
    private fun showFixOptions(name: String, pkg: String) {
        if (AppStats.isNoFilter(pkg)) {
            AlertDialog.Builder(this)
                .setTitle(name)
                .setMessage("$name currently bypasses Noxa: it works, but isn't protected.")
                .setPositiveButton("Protect it again") { _, _ ->
                    AppStats.setNoFilter(this, pkg, false); reapplyProtection("$name is protected again.")
                }
                .setNegativeButton("Keep as is", null)
                .show()
            return
        }
        val blocked = LiveLog.recent()
            .filter { it.pkg == pkg && it.verdict != LiveLog.Verdict.ALLOWED && it.verdict != LiveLog.Verdict.FIREWALL }
            .map { it.domain }.distinct().take(15)
        val gentle = if (blocked.isEmpty())
            "1. Gentle: open $name, try what failed, then come back here — Noxa will show the sites it blocked so you can allow just those."
        else "1. Gentle: allow only the ${blocked.size} site(s) Noxa blocked for it just now:\n   " + blocked.joinToString("\n   ")
        AlertDialog.Builder(this)
            .setTitle("Fix $name")
            .setMessage("$gentle\n\n2. Strong: let $name bypass Noxa completely (it works, but isn't protected).")
            .apply {
                if (blocked.isNotEmpty()) setPositiveButton("Allow those sites") { _, _ ->
                    ParentLock.gate(this@AppsActivity, "allow sites for $name", action = {
                        blocked.forEach { AppStats.addUserAllow(this@AppsActivity, it) }
                        Toast.makeText(this@AppsActivity, "Allowed ${blocked.size} site(s). Try $name again.", Toast.LENGTH_LONG).show()
                    })
                }
            }
            .setNeutralButton("Bypass Noxa") { _, _ ->
                ParentLock.gate(this, "let $name bypass Noxa", action = {
                    AppStats.setNoFilter(this, pkg, true); reapplyProtection("$name now bypasses Noxa.")
                })
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** App exclusions only take effect when the VPN is rebuilt: do it for the
     *  user instead of telling them to switch off and on. */
    private fun reapplyProtection(done: String) {
        if (!GuardianVpnService.isRunning.get() || android.net.VpnService.prepare(this) != null) {
            Toast.makeText(this, done, Toast.LENGTH_LONG).show(); return
        }
        Toast.makeText(this, "$done Applying…", Toast.LENGTH_SHORT).show()
        startService(Intent(this, GuardianVpnService::class.java).setAction(GuardianVpnService.ACTION_STOP)
            .putExtra(ParentLock.EXTRA_UNLOCKED, true))         // a rebuild, not an "off" (and gated above)
        android.os.Handler(mainLooper).postDelayed({
            val svc = Intent(this, GuardianVpnService::class.java).setAction(GuardianVpnService.ACTION_START)
            try {
                if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(svc) else startService(svc)
            } catch (_: Exception) {}
        }, 1500)
    }

    private fun exportCsv() {
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_SUBJECT, "Noxa report")
            putExtra(Intent.EXTRA_TEXT, AppStats.exportCsv())
        }
        startActivity(Intent.createChooser(share, "Save my report"))
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_FIX_PKG = "fix_pkg"
        const val EXTRA_BLOCK_PKG = "block_pkg"
        private const val REQ_BACKUP = 41
        private const val REQ_RESTORE = 42
    }
}
