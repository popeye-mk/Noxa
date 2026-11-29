package com.guardian.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** v1.17.1 (detailed check of 29 Nov 2026): the pure rules behind the fixes. */
class V1171Test {

    // ---- a block that is about ONE app is not remembered for all apps ------------------
    @Test fun aPerAppBlockIsNotRemembered() {
        val p = TestPackets.ipv4Query("example.com", 0x1234)
        val q = DnsPacket.parseQuery(p, p.size)!!
        val listBlock = DnsPacket.buildSinkholeResponse(p, p.size, q)!!
        val appBlock = DnsPacket.buildSinkholeResponse(p, p.size, q, ttl = 0)!!
        assertEquals(listBlock.size, appBlock.size)
        // the answer record ends: ... TTL (4 bytes), length (2), 0.0.0.0 (4) - so the TTL's last byte is 7 from the end
        assertEquals(60, listBlock[listBlock.size - 7].toInt())
        assertEquals(0, appBlock[appBlock.size - 7].toInt())
        for (i in 1..4) assertEquals(0, appBlock[appBlock.size - i].toInt())      // still answers 0.0.0.0
    }

    // ---- safe search: "no IPv6 address" instead of the unfiltered site's own -----------
    @Test fun noDataIsAnEmptyAnswerThatIsNotAnError() {
        val p = TestPackets.ipv4Query("www.bing.com", 0x4321)
        val q = DnsPacket.parseQuery(p, p.size)!!
        val r = DnsPacket.buildNoDataResponse(p, p.size, q)
        assertNotNull(r)
        val dns = 20 + 8                                               // IPv4 header + UDP header
        assertEquals(0x43, r!![dns].toInt() and 0xFF); assertEquals(0x21, r[dns + 1].toInt() and 0xFF)   // same ID
        assertEquals(0x80, r[dns + 2].toInt() and 0x80)                // it is a reply
        assertEquals(0, r[dns + 3].toInt() and 0x0F)                   // NOERROR
        assertEquals(0, r[dns + 6].toInt()); assertEquals(0, r[dns + 7].toInt())                         // no answer record
    }

    // ---- safe search touches Google's search sites only ---------------------------------
    @Test fun onlyGooglesOwnCountrySitesGoToSafeSearch() {
        for (g in listOf("google.com", "www.google.com", "google.de", "www.google.co.uk", "google.com.au",
                "www.google.com.mk", "ipv6.google.com"))
            assertEquals(g, "forcesafesearch.google.com", SafeSearch.targetFor(g))
        for (n in listOf("google.github.io", "www.google.github.io", "google.qualtrics.com", "google",
                "www.google.com.evil.example", "mail.google.com"))
            assertNull(n, SafeSearch.targetFor(n))
    }
}
