package com.guardian.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.17 (audit of 28 Nov 2026): the pure rules behind the fixes. */
class V117Test {
    private val day = 24L * 60 * 60 * 1000
    private val now = 1_795_500_000_000L                                  // 24 Nov 2026

    // ---- a list "from the future" is never taken ---------------------------------
    @Test fun aListDatedInTheFutureIsRefused() {
        assertTrue(FilterSanity.fromTheFuture("9999-01-01 00:00:00", now))
        assertTrue(FilterSanity.fromTheFuture("2027-01-01 00:00:00", now))
        assertFalse(FilterSanity.fromTheFuture("2026-11-24 04:17:00", now))   // today's real build
        assertFalse(FilterSanity.fromTheFuture("2026-12-10 10:00:00", now))   // a phone clock weeks behind is fine
        assertFalse(FilterSanity.fromTheFuture("", now))
    }

    // ---- "couldn't download" only after a real failure ----------------------------
    @Test fun staleWarningOnlyWhenTheSourceIsReallyUnreachable() {
        assertFalse(FilterUpdater.downloadFailing(10, now - 3 * day, 0L, now))          // not old enough
        assertFalse(FilterUpdater.downloadFailing(20, 0L, 0L, now))                     // never tried yet
        assertFalse(FilterUpdater.downloadFailing(20, now - 60_000, 0L, now))           // still downloading
        assertFalse(FilterUpdater.downloadFailing(20, now - 3 * day, now - day, now))   // source answered: nothing new published
        assertTrue(FilterUpdater.downloadFailing(20, now - 2 * 60 * 60 * 1000, now - 3 * day, now))
    }

    // ---- bedtime on Android 7-9 -----------------------------------------------------
    @Test fun bedtimeAllAppsCatchesUnknownLookupsOnlyWhereThatIsAllThereIs() {
        assertFalse(Bedtime.blocks(AppStats.UNKNOWN, active = true, all = true, chosen = emptySet()))   // Android 10+
        assertTrue(Bedtime.blocks(AppStats.UNKNOWN, active = true, all = true, chosen = emptySet(), unknownCounts = true))
        assertFalse(Bedtime.blocks(AppStats.UNKNOWN, active = true, all = false, chosen = setOf("a.b"), unknownCounts = true))
        assertFalse(Bedtime.blocks(AppStats.UNKNOWN, active = false, all = true, chosen = emptySet(), unknownCounts = true))
        assertTrue(Bedtime.blocks("com.game", active = true, all = false, chosen = setOf("com.game")))
        assertFalse(Bedtime.blocks("com.other", active = true, all = false, chosen = setOf("com.game")))
    }

    @Test fun aClockJumpIsMoreThanANetworkCorrection() {
        assertFalse(Bedtime.clockJumped(Long.MIN_VALUE, 5L))                  // nothing noted yet
        assertFalse(Bedtime.clockJumped(1_000_000L, 1_000_000L + 30_000))       // 30 s: the network fixing it
        assertTrue(Bedtime.clockJumped(1_000_000L, 1_000_000L + 3 * 60 * 60 * 1000))   // 3 hours forward
        assertTrue(Bedtime.clockJumped(1_000_000_000L, 1_000_000_000L - 20 * 60 * 1000)) // 20 min back
    }

    @Test fun onlyAClockChangedByHandIsReported() {
        val up = 60L * 60 * 1000                                              // an hour after a restart
        assertTrue(Bedtime.reportClockChange(false, jumped = true, autoTime = false, autoZone = true, sinceBootMs = up))
        assertFalse(Bedtime.reportClockChange(false, jumped = true, autoTime = true, autoZone = true, sinceBootMs = up))   // the network
        assertFalse(Bedtime.reportClockChange(false, jumped = false, autoTime = false, autoZone = true, sinceBootMs = up)) // seconds only
        assertFalse(Bedtime.reportClockChange(false, jumped = true, autoTime = false, autoZone = true, sinceBootMs = 60_000)) // just booted
        assertTrue(Bedtime.reportClockChange(true, jumped = false, autoTime = true, autoZone = false, sinceBootMs = up))   // zone by hand
        assertFalse(Bedtime.reportClockChange(true, jumped = false, autoTime = true, autoZone = true, sinceBootMs = up))   // travel
    }

    // ---- DNS: a dot inside a label, a reply without a question -----------------------
    @Test fun aDotInsideOneLabelIsNotAName() {
        val p = TestPackets.ipv4Query("example.com", 0x1234)
        assertNotNull(DnsPacket.parseQuery(p, p.size))
        val i = 20 + 8 + 12                                   // first length byte of the name
        assertEquals(7, p[i].toInt())
        p[i] = 11                                             // "example.com" as ONE label of 11 characters
        p[i + 8] = '.'.code.toByte()                          // where the length byte of "com" was
        assertNull(DnsPacket.parseQuery(p, p.size))
    }

    @Test fun aReplyWithoutAQuestionIsNeverCached() {
        val noQuestion = byteArrayOf(0xAB.toByte(), 0xCD.toByte(), 0x81.toByte(), 0x83.toByte(), 0, 0, 0, 0, 0, 0, 0, 0)
        assertNull(DnsCache.cacheTtlSeconds(noQuestion))
        val withQuestion = TestPackets.reply("example.com", 60)
        assertEquals(60L, DnsCache.cacheTtlSeconds(withQuestion))
    }

    // ---- home report: one more key, only added -----------------------------------------
    @Test fun clockChangeIsAnAddedKey() {
        fun facts(clock: Long) = HomeReport.Facts("id", "Tablet", "M", "11", "1.17", true, null, "2026-11-24 04:17:00", 0,
            5L, listOf(1L, 2L), emptyMap(), emptyList(), emptyList(), now, clockChangedAt = clock)
        assertFalse(HomeReport.payload(facts(0L)).getJSONObject("protection").has("clock_changed_at"))
        assertEquals((now - 1000) / 1000,
            HomeReport.payload(facts(now - 1000)).getJSONObject("protection").getLong("clock_changed_at"))
    }
}
