package com.guardian.app

import android.content.Context
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/**
 * Reads the compiled Guardian Bloom filter (.gbf, format "GBF1") and answers
 * "is this domain blocked?" instantly — the phone never parses raw text lists.
 *
 * The format and hashing MUST match build-tools/build_blocklist.py exactly:
 *   header:  "GBF1" | uint32 k | uint64 m_bits | uint64 items   (little-endian)
 *   body:    ceil(m_bits/8) bytes of bit array
 *   hashing: SHA-256(domain) -> h1 = LE(bytes 0..7), h2 = LE(bytes 8..15)
 *            index_i = (h1 + i*h2) mod m,  for i in 0..k-1
 *
 * A Bloom filter can give a false positive (says "blocked" when it isn't) but
 * NEVER a false negative. We built it at a ~1e-6 false-positive rate, so in
 * practice a legitimate domain being wrongly blocked is vanishingly rare.
 */
class BloomFilter private constructor(
    private val k: Int,
    private val mBits: Long,
    val items: Long,
    private val bits: ByteArray,
) {

    /** v1.17: the share of bits that are set. A filter really built for its item count sits near 0.5; one
     *  whose header claims a million names over almost empty bits is not a real list (audit of 28 Nov 2026). */
    fun fillRatio(): Double {
        if (mBits <= 0L) return 0.0
        var ones = 0L
        for (b in bits) ones += Integer.bitCount(b.toInt() and 0xFF)
        return ones.toDouble() / mBits
    }

    /** True if [domain] is (almost certainly) in the blocklist. */
    fun contains(domain: String): Boolean {
        val d = domain.trim().lowercase()
        if (d.isEmpty()) return false
        return containsNormalized(d)
    }

    /** [d] is already trimmed + lowercased (hot path: skip re-normalising). */
    private fun containsNormalized(d: String): Boolean {
        val h = sha256(d)
        // h1, h2 are UNSIGNED 64-bit values. Reduce each mod m FIRST (unsigned),
        // then combine mod m. This avoids 64-bit overflow and reproduces the
        // Python builder's arbitrary-precision "(h1 + i*h2) mod m" exactly.
        val h1m = java.lang.Long.remainderUnsigned(leLong(h, 0), mBits)
        val h2m = java.lang.Long.remainderUnsigned(leLong(h, 8), mBits)
        var idx = h1m                       // i = 0
        for (i in 0 until k) {
            val byteIndex = (idx ushr 3).toInt()
            val bitMask = 1 shl (idx and 7L).toInt()
            if (bits[byteIndex].toInt() and bitMask == 0) return false
            idx += h2m                       // both < m, so idx < 2*m: no overflow
            if (idx >= mBits) idx -= mBits   // cheap mod for the next i
        }
        return true
    }

    /**
     * Checks a hostname AND its parent domains, so "a.b.tracker.com" is blocked
     * when the list contains "tracker.com". This is how subdomain matching works
     * for an exact-membership filter: test each suffix that still has a dot.
     * e.g. host "ads.a.tracker.com" -> checks:
     *      ads.a.tracker.com, a.tracker.com, tracker.com
     */
    fun matchesHostOrParent(host: String): Boolean {
        val h = host.trim().lowercase().removeSuffix(".")
        if (h.isEmpty()) return false
        var start = 0
        while (true) {
            val dot = h.indexOf('.', start)
            if (dot < 0) return false                // no dot left: a bare TLD, never checked
            if (containsNormalized(if (start == 0) h else h.substring(start))) return true
            start = dot + 1
        }
    }

    companion object {
        private const val MAGIC = "GBF1"

        /** Prefer a downloaded/updated filter in filesDir; fall back to the
         *  bundled asset. This is what the service should call. */
        fun loadCurrent(ctx: Context): BloomFilter {
            val f = File(ctx.filesDir, FilterUpdater.FILTER_FILE)
            // Use a downloaded filter ONLY if it's genuinely newer than the one
            // bundled in this APK — otherwise a stale download would silently
            // override a fresh install's bigger/newer filter.
            if (f.exists() && f.length() > 24 && FilterUpdater.downloadedIsNewer(ctx)) {
                try { return load(f.inputStream()) } catch (_: Exception) {}
            }
            return load(ctx.assets.open("guardian-default.gbf"))
        }

        /** Load from an InputStream (e.g. assets.open("guardian-default.gbf")).
         *  Reads the 24-byte header, then the bit array straight into ONE
         *  exactly-sized array (no whole-file copy: ~3 MB less peak memory). */
        fun load(input: InputStream): BloomFilter {
            java.io.DataInputStream(input.buffered()).use { stream ->
                val header = ByteArray(24)
                stream.readFully(header)
                val magic = String(header, 0, 4, Charsets.US_ASCII)
                require(magic == MAGIC) { "bad magic: $magic" }
                val k = leInt(header, 4)
                val m = leLong(header, 8)
                val items = leLong(header, 16)
                require(k in 1..64 && m > 0 && (m + 7) / 8 <= Int.MAX_VALUE) { "bad gbf header" }
                val body = ByteArray(((m + 7) / 8).toInt())
                // A truncated file fails here (EOFException); trailing junk fails
                // below — either way loadCurrent() falls back to the bundled list.
                stream.readFully(body)
                require(stream.read() == -1) { "gbf size/header mismatch" }
                return BloomFilter(k, m, items, body)
            }
        }

        /** Header sanity: sensible k, and the body is exactly ceil(m/8) bytes. */
        fun isValidHeader(k: Int, mBits: Long, fileSize: Long): Boolean =
            k in 1..64 && mBits > 0 && fileSize - 24 == (mBits + 7) / 8

        /** Same check on raw file bytes (used before accepting a download). */
        fun isValidFile(bytes: ByteArray): Boolean =
            bytes.size >= 24 && String(bytes, 0, 4, Charsets.US_ASCII) == MAGIC &&
                isValidHeader(leInt(bytes, 4), leLong(bytes, 8), bytes.size.toLong())

        // One digest per thread (the tun loop + resolver workers), reused for
        // every lookup instead of a provider lookup + allocation per hash.
        // (initialValue override, not ThreadLocal.withInitial: that's API 26+, minSdk is 24.)
        private val digest = object : ThreadLocal<MessageDigest>() {
            override fun initialValue(): MessageDigest = MessageDigest.getInstance("SHA-256")
        }

        private fun sha256(s: String): ByteArray =
            digest.get()!!.digest(s.toByteArray(Charsets.UTF_8))   // digest() also resets it

        private fun leInt(b: ByteArray, off: Int): Int {
            var v = 0
            for (i in 0 until 4) v = v or ((b[off + i].toInt() and 0xFF) shl (8 * i))
            return v
        }

        private fun leLong(b: ByteArray, off: Int): Long {
            var v = 0L
            for (i in 0 until 8) v = v or ((b[off + i].toLong() and 0xFF) shl (8 * i))
            return v
        }
    }
}
