package com.guardian.app

import android.app.Activity
import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import java.security.MessageDigest

/**
 * v1.14 one-tap update. Android allows no silent install of a sideloaded app,
 * so this is the shortest honest path: the "new version" notification (or the
 * tools menu) opens this screen, Android's download manager fetches the APK
 * from the GitHub release, its SHA-256 is checked against the .sha256 file
 * published next to it, and Android's own installer opens — one tap on
 * "Install". The first time, Android asks once to allow Noxa to install
 * updates (Settings → "Install unknown apps").
 *
 * Before the installer opens, the file must also be our package, newer than this copy and signed
 * with our release key (AppUpdater.apkAcceptable, audit of 26 Oct).
 *
 * Only a copy signed with the release key gets here (AppUpdater); F-Droid and
 * TEST builds update from where they came.
 */
class UpdateActivity : Activity() {

    private var downloadId = -1L
    private var expectedSha = ""
    private var receiver: BroadcastReceiver? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra(EXTRA_URL).orEmpty()
        val shaUrl = intent.getStringExtra(EXTRA_SHA_URL).orEmpty()
        val version = intent.getStringExtra(EXTRA_VERSION).orEmpty()
        if (url.isEmpty() || !url.startsWith("https://github.com/popeye-mk/Noxa/releases/download/")) { finish(); return }
        if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
            Toast.makeText(this, "Allow Noxa to install its updates, then tap the notification again.", Toast.LENGTH_LONG).show()
            try { startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))) } catch (_: Exception) {}
            finish(); return
        }
        Toast.makeText(this, "Downloading Noxa $version…", Toast.LENGTH_SHORT).show()
        // v1.17.1: this screen was invisible and swallowed every tap, so the phone looked frozen during the download.
        setContentView(android.widget.TextView(this).apply {
            text = "Downloading Noxa $version…\nKeep this open: the installer appears when the download is checked."
            setTextColor(android.graphics.Color.WHITE); textSize = 16f; gravity = android.view.Gravity.CENTER
            setBackgroundColor(android.graphics.Color.parseColor("#CC0B1220"))
            val pad = (24 * resources.displayMetrics.density).toInt(); setPadding(pad, pad, pad, pad)
        })
        Thread {
            expectedSha = if (shaUrl.isEmpty()) "" else AppUpdater.fetchText(shaUrl)?.trim()?.substringBefore(" ")?.lowercase().orEmpty()
            runOnUiThread { startDownload(url, version) }
        }.start()
    }

    private fun startDownload(url: String, version: String) {
        val dm = getSystemService(DownloadManager::class.java)
        // v1.17.1: an older download of the same name made Android save this one as "noxa-x-1.apk", and the
        // signature check then read the OLD file. Old copies go first; the check reads the real file (downloaded()).
        try {
            getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.listFiles()
                ?.filter { it.name.startsWith("noxa-") && it.name.endsWith(".apk") }?.forEach { it.delete() }
        } catch (_: Exception) {}
        val req = DownloadManager.Request(Uri.parse(url))
            .setTitle("Noxa $version")
            .setDescription("Downloading the update")
            .setMimeType("application/vnd.android.package-archive")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setDestinationInExternalFilesDir(this, Environment.DIRECTORY_DOWNLOADS, "noxa-$version.apk")
        receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, i: Intent) {
                if (i.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L) != downloadId) return
                onDownloaded(dm)
            }
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE), RECEIVER_EXPORTED)
        else registerReceiver(receiver, IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE))
        downloadId = try { dm.enqueue(req) } catch (e: Exception) {
            Toast.makeText(this, "Couldn't start the download: ${e.message}", Toast.LENGTH_LONG).show(); finish(); -1L
        }
    }

    private fun onDownloaded(dm: DownloadManager) {
        val uri = dm.getUriForDownloadedFile(downloadId)
        if (uri == null) { Toast.makeText(this, "The download failed.", Toast.LENGTH_LONG).show(); finish(); return }
        Thread {
            val ok = try {
                val file = downloaded(dm)
                file != null && java.io.FileInputStream(file).use { AppUpdater.shaMatches(expectedSha, sha256(it)) } && genuine(file)
            } catch (e: Exception) { Log.w("Guardian", "update check: $e"); false }
            runOnUiThread {
                if (!ok) {
                    Toast.makeText(this, "The download is not a genuine Noxa update (integrity, signature or version) — not installed.", Toast.LENGTH_LONG).show()
                    dm.remove(downloadId); finish(); return@runOnUiThread
                }
                try {
                    startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (e: Exception) {
                    Toast.makeText(this, "Couldn't open the installer: ${e.message}", Toast.LENGTH_LONG).show()
                }
                finish()
            }
        }.start()
    }

    /** Our package, newer, signed with our release key (AppUpdater.apkAcceptable) — before the installer opens. */
    private fun genuine(file: java.io.File): Boolean {
        val (pkg, code, certs) = AppUpdater.archiveInfo(this, file.path) ?: return false
        val ok = AppUpdater.apkAcceptable(pkg, code, certs, packageName, AppUpdater.installedVersionCode(this))
        if (!ok) Log.w("Guardian", "update refused: package=$pkg version=$code")
        return ok
    }

    /** The file this download really became (Android picks another name when one is taken). */
    private fun downloaded(dm: DownloadManager): java.io.File? =
        dm.query(DownloadManager.Query().setFilterById(downloadId))?.use { c ->
            if (!c.moveToFirst()) null
            else c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI))?.let { Uri.parse(it).path }?.let { java.io.File(it) }
        }

    private fun sha256(input: java.io.InputStream): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    override fun onDestroy() {
        super.onDestroy()
        try { receiver?.let { unregisterReceiver(it) } } catch (_: Exception) {}
    }

    companion object {
        const val EXTRA_URL = "apk_url"
        const val EXTRA_SHA_URL = "sha_url"
        const val EXTRA_VERSION = "version"
    }
}
