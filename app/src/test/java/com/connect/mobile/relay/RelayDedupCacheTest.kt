package com.connect.mobile.relay

import com.connect.mobile.protocol.SosProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** OSP-101 (S6-2, FR-RL-04, AC-09): yineleme önbelleği. Test adları Jira OSP-101 kartının T-2.x numaralarıdır. */
class RelayDedupCacheTest {
    private val expiry = 60_000L

    private fun key(session: Long, seq: Int = 0, seg: Int = 0) = RelayKey(session, seq, seg)

    /** T-2.1: seq, segment ve oturumdan biri farklıysa yeni örnektir. */
    @Test fun t2_1_keyIsSessionSeqSegment() {
        val cache = RelayDedupCache(4, expiry)
        assertTrue(cache.firstSeen(key(1, 7, 0), 0))
        assertFalse(cache.firstSeen(key(1, 7, 0), 0))
        assertTrue(cache.firstSeen(key(1, 8, 0), 0))
        assertTrue(cache.firstSeen(key(1, 7, 1), 0))
        assertTrue(cache.firstSeen(key(2, 7, 0), 0))
    }

    /**
     * T-2.2: anahtar gerçek ayrıştırıcıdan gelir; farklı hop/ttl ve farklı gövde aynı örneği yeni yapmaz.
     * T-2.3'ün "farklı gövdeli hop 2 kopyası" kısmını da kapsar (üçüncü paket).
     */
    @Test fun t2_2_hopAndBodyAreNotPartOfKey() {
        val cache = RelayDedupCache(4, expiry)
        val frames = listOf(
            distinctivePacket(ttl = 5, hop = 0),
            distinctivePacket(ttl = 4, hop = 1),
            distinctivePacket(ttl = 3, hop = 2).copy(headcount = 200, batteryPct = 3),
        )
        val results = frames.map { packet ->
            val header = RelayHeaderParser.parse(SosProtocol.COMPANY_ID, packet.bytes()).okHeader()
            cache.firstSeen(header.key, 0)
        }
        assertEquals(listOf(true, false, false), results)
    }

    /** T-2.4: kapasite ve kapasite + 1. */
    @Test fun t2_4_capacityEvictsOldest() {
        val cache = RelayDedupCache(64, expiry)
        for (i in 1L..64L) assertTrue(cache.firstSeen(key(i), i))
        assertEquals(64, cache.size())
        assertFalse("kapasite tam doluyken hiçbir kayıt atılmamalı", cache.firstSeen(key(1), 64))

        assertTrue(cache.firstSeen(key(65), 65))
        assertEquals(64, cache.size())
        // #2 önce sorulur: #1'in yeniden kaydı o an en eski olan #2'yi atar.
        assertFalse(cache.firstSeen(key(2), 66))
        assertTrue(cache.firstSeen(key(1), 66))
        assertEquals(64, cache.size())
    }

    /** T-2.5: süre − 1 ve süre; false dönen çağrı süreyi uzatmaz. */
    @Test fun t2_5_expiryBoundaryAndNoRefresh() {
        val cache = RelayDedupCache(64, expiry)
        assertTrue(cache.firstSeen(key(1), 0))
        assertFalse(cache.firstSeen(key(1), 59_999))
        assertTrue(cache.firstSeen(key(1), 60_000))
        // Yeniden kaydedildi: yeni süre 60 000'den sayılır.
        assertFalse(cache.firstSeen(key(1), 119_999))
        assertTrue(cache.firstSeen(key(1), 120_000))
    }

    /** false dönen çağrı sırayı da değiştirmez (erişim sıralı bir LRU olsaydı #2 atılırdı). */
    @Test fun duplicateCallDoesNotChangeEvictionOrder() {
        val cache = RelayDedupCache(2, expiry)
        cache.firstSeen(key(1), 0)
        cache.firstSeen(key(2), 1)
        assertFalse(cache.firstSeen(key(1), 2))
        cache.firstSeen(key(3), 3)
        assertFalse("#2 daha yeni, kalmalı", cache.firstSeen(key(2), 4))
        assertTrue("#1 en eski, atılmış olmalı", cache.firstSeen(key(1), 4))
    }

    /** Süresi dolup yeniden kaydedilen anahtar en yeni sıraya geçer; sıradaki atılan o olmaz. */
    @Test fun reRecordedKeyBecomesNewest() {
        val cache = RelayDedupCache(2, expiry)
        cache.firstSeen(key(1), 0)
        cache.firstSeen(key(2), 30_000)
        assertTrue(cache.firstSeen(key(1), 60_000))
        assertEquals(2, cache.size())
        cache.firstSeen(key(3), 60_001)
        assertFalse(cache.firstSeen(key(1), 60_002))
        assertTrue(cache.firstSeen(key(2), 60_002))
    }

    @Test fun clearForgetsEverything() {
        val cache = RelayDedupCache(4, expiry)
        cache.firstSeen(key(1), 0)
        cache.clear()
        assertEquals(0, cache.size())
        assertTrue(cache.firstSeen(key(1), 1))
    }

    @Test fun rejectsNonPositiveLimits() {
        assertThrows(IllegalArgumentException::class.java) { RelayDedupCache(0, expiry) }
        assertThrows(IllegalArgumentException::class.java) { RelayDedupCache(1, 0L) }
    }
}
