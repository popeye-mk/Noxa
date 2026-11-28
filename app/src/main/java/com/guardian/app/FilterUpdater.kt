package com.guardian.app

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

/**
 * Step 2 — keep the blocklist fresh without reinstalling the app.
 *
 * The app downloads a newer prebuilt filter (`guardian-default.gbf`) from a
 * PUBLIC url (host it on GitHub once the project is public — GitHub serves it,
 * we run no server of our own). It's a one-way download: nothing about the user
 * is uploaded, so the zero-telemetry story holds. Downloaded filters land in
 * filesDir and are preferred over the bundled asset (see BloomFilter.loadCurrent).
 */
object FilterUpdater {

    private const val TAG = "Guardian"

    // Public raw path of the Noxa repo — GitHub hosts the filter, we run no server.
    private const val BASE = "https://raw.githubusercontent.com/popeye-mk/Noxa/main/app/src/main/assets"
    private const val MANIFEST_URL = "$BASE/blocklist-manifest.json"
    private const val FILTER_URL = "$BASE/guardian-default.gbf"
    private const val STALKERWARE_URL = "$BASE/${Stalkerware.FILE}"
    private const val THREATS_URL = "$BASE/${Threats.FILE}"
    private const val RISKY_URL = "$BASE/${ScamShield.FILE}"

    private const val PREFS = "guardian_filter"
    private const val KEY_BUILT_AT = "filter_built_at"
    private const val KEY_LAST_CHECK = "filter_last_check"
    private const val KEY_LAST_REACHED = "filter_last_reached"   // v1.17: the update source answered
    const val FILTER_FILE = "guardian-default.gbf"

    /** The built date of the filter currently in use (downloaded, or bundled). */
    fun currentBuiltAt(ctx: Context): String {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_BUILT_AT, null)
            ?.let { if (!FilterSanity.fromTheFuture(it, System.currentTimeMillis())) return it }   // v1.17
        return bundledBuiltAt(ctx)
    }

    private fun bundledBuiltAt(ctx: Context): String = try {
        val txt = ctx.assets.open("blocklist-manifest.json").bufferedReader().use { it.readText() }
        JSONObject(txt).optString("built_at", "")
    } catch (e: Exception) { "" }

    /** True only if a *downloaded* filter is genuinely newer than the one bundled
     *  in this APK. Prevents a stale download from overriding a fresh install. */
    fun downloadedIsNewer(ctx: Context): Boolean {
        val stored = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_BUILT_AT, null) ?: return false
        if (FilterSanity.fromTheFuture(stored, System.currentTimeMillis())) return false   // v1.17: never trusted
        return stored > bundledBuiltAt(ctx)   // ISO-ish timestamps compare as text
    }

    /** Check the remote manifest; if newer, download + verify + swap the filter.
     *  Returns a human-readable result. MUST be called off the main thread. */
    fun checkAndUpdate(ctx: Context): String {
        return try {
            val manifest = httpGet(MANIFEST_URL) ?: return "Couldn't reach the update source."
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putLong(KEY_LAST_REACHED, System.currentTimeMillis()).apply()
            val json = JSONObject(String(manifest, Charsets.UTF_8))
            val remote = json.optString("built_at", "")
            if (remote.isEmpty()) return "No update info available."
            if (FilterSanity.fromTheFuture(remote, System.currentTimeMillis()))
                return "The update's date is in the future — kept the current list."
            val current = currentBuiltAt(ctx)
            // ISO-ish "YYYY-MM-DD HH:MM:SS" sorts correctly as text.
            if (remote <= current) return "Already up to date ($current)."

            val gbf = httpGet(FILTER_URL) ?: return "Couldn't download the new list."
            if (!BloomFilter.isValidFile(gbf))
                return "Downloaded file was invalid — kept the current list."
            // Integrity: the manifest publishes the filter's SHA-256. A truncated
            // or corrupted download (or one that raced a new commit) is refused —
            // and so is a manifest without one (audit of 26 Oct: no hash, no swap).
            val expected = json.optString("sha256", "")
            if (expected.isEmpty() || !sha256Hex(gbf).equals(expected, ignoreCase = true))
                return "Downloaded list failed its integrity check — kept the current list."
            // The phone's own sanity check (FilterSanity): a hollow or wrong list never replaces a good one.
            val currentItems = try { BloomFilter.loadCurrent(ctx).items } catch (_: Exception) { 0L }
            if (!FilterSanity.mainOk(BloomFilter.load(gbf.inputStream()), currentItems))
                return "The new list failed the phone's own checks — kept the current list."

            // The stalkerware list rides along (small). Optional: an old manifest
            // without its hash, or a failed download, keeps the current list.
            val spyExpected = json.optString("stalkerware_sha256", "")
            val spy = if (spyExpected.isEmpty()) null else httpGet(STALKERWARE_URL)
            val spyOk = spy != null && sha256Hex(spy).equals(spyExpected, ignoreCase = true) &&
                Stalkerware.parse(String(spy, Charsets.UTF_8)).size > 100

            // Dangerous-site filter: same rules (optional, verified, else kept).
            val thrExpected = json.optString("threats_sha256", "")
            val thr = if (thrExpected.isEmpty()) null else httpGet(THREATS_URL)
            val thrOk = thr != null && BloomFilter.isValidFile(thr) &&
                sha256Hex(thr).equals(thrExpected, ignoreCase = true)

            // v1.10 risky web endings (strict mode): same rules again.
            val riskyExpected = json.optString("risky_tlds_sha256", "")
            val risky = if (riskyExpected.isEmpty()) null else httpGet(RISKY_URL)
            val riskyOk = risky != null && sha256Hex(risky).equals(riskyExpected, ignoreCase = true) &&
                ScamShield.parse(String(risky, Charsets.UTF_8)).size in 20..400

            val tmp = File(ctx.filesDir, "$FILTER_FILE.tmp")
            tmp.writeBytes(gbf)
            val dst = File(ctx.filesDir, FILTER_FILE)
            if (!tmp.renameTo(dst)) { tmp.copyTo(dst, overwrite = true); tmp.delete() }
            if (thrOk) {
                val ttmp = File(ctx.filesDir, "${Threats.FILE}.tmp")
                ttmp.writeBytes(thr!!)
                val tdst = File(ctx.filesDir, Threats.FILE)
                if (!ttmp.renameTo(tdst)) { ttmp.copyTo(tdst, overwrite = true); ttmp.delete() }
            }
            if (spyOk) {
                val stmp = File(ctx.filesDir, "${Stalkerware.FILE}.tmp")
                stmp.writeBytes(spy!!)
                val sdst = File(ctx.filesDir, Stalkerware.FILE)
                if (!stmp.renameTo(sdst)) { stmp.copyTo(sdst, overwrite = true); stmp.delete() }
            }
            if (riskyOk) {
                val rtmp = File(ctx.filesDir, "${ScamShield.FILE}.tmp")
                rtmp.writeBytes(risky!!)
                val rdst = File(ctx.filesDir, ScamShield.FILE)
                if (!rtmp.renameTo(rdst)) { rtmp.copyTo(rdst, overwrite = true); rtmp.delete() }
            }

            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_BUILT_AT, remote).apply()
            GuardianVpnService.requestFilterReload()   // running service swaps it in live
            "Updated to $remote — already active."
        } catch (e: Exception) {
            Log.w(TAG, "update failed: $e")
            "Update check failed: ${e.message}"
        }
    }

    /** v1.17: when the phone last tried, and when the update source last answered (0 = never). */
    fun lastAttempt(ctx: Context): Long =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_LAST_CHECK, 0L)
    fun lastReached(ctx: Context): Long =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_LAST_REACHED, 0L)

    /** Pure, unit-tested: say "couldn't download" only when the phone really tried (over an hour ago) and the
     *  update source hasn't answered for two days. A list that is old because no new one was published, or a
     *  check still running, is not the phone's connection. */
    fun downloadFailing(ageDays: Int, lastAttempt: Long, lastReached: Long, now: Long): Boolean =
        ageDays > 14 && lastAttempt != 0L && now - lastAttempt > 60L * 60 * 1000 &&
            now - lastReached > 2L * 24 * 60 * 60 * 1000

    /** Quiet once-a-day check. v1.17: also from the watchdog's regular check, not only when protection
     *  starts - a phone or TV that runs for weeks never restarted it, so its list fell up to 14 days behind. */
    fun autoCheck(ctx: Context) {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val last = p.getLong(KEY_LAST_CHECK, 0L)
        if (System.currentTimeMillis() - last < 24L * 60 * 60 * 1000) return
        p.edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
        Thread { try { checkAndUpdate(ctx) } catch (_: Exception) {} }.start()
    }

    private fun sha256Hex(b: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private fun httpGet(url: String): ByteArray? = try {
        val c = URL(url).openConnection() as HttpsURLConnection
        c.connectTimeout = 8000; c.readTimeout = 20000
        if (c.responseCode != 200 || c.contentLengthLong > FilterSanity.MAX_BYTES) { c.errorStream?.close(); null }
        else c.inputStream.use { FilterSanity.readCapped(it) }
    } catch (e: Exception) { null }
}
