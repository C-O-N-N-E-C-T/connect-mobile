package com.connect.mobile.rescuer.victims

import com.connect.mobile.data.db.entity.SyncStatus
import com.connect.mobile.data.victims.DiscoveredVictim
import com.connect.mobile.protocol.ActivityState
import com.connect.mobile.protocol.HealthInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** OSP-93: sıralama, canlı süre, sinyal kaybı, hop ve not kuralları. */
class VictimListRulesTest {

    private fun victim(
        id: Long,
        lastSeen: Long = 1_000_000L,
        firstSeq: Long = 1_000_000L,
        sosMin: Int = 0,
        hop: Int = 0,
    ) = DiscoveredVictim(
        sessionId = id,
        lastSeqNum = 0,
        seqFirstSeenAtMs = firstSeq,
        firstSeenAtMs = firstSeq,
        lastSeenAtMs = lastSeen,
        headcount = 1,
        batteryPct = 50,
        sosDurationMin = sosMin,
        baroPressureHpa = null,
        activityState = ActivityState.INCONCLUSIVE,
        health = HealthInfo(),
        lastRssi = -60,
        lastHopCount = hop,
        syncStatus = SyncStatus.PENDING,
    )

    @Test fun sortsByLastSeenDescendingOnly() {
        val a = victim(1, lastSeen = 100)
        val b = victim(2, lastSeen = 300)
        val c = victim(3, lastSeen = 200)
        assertEquals(listOf(2L, 3L, 1L), VictimListRules.sortForList(listOf(a, b, c)).map { it.sessionId })
    }

    @Test fun equalLastSeenFallsBackToSessionId() {
        val a = victim(9, lastSeen = 500)
        val b = victim(4, lastSeen = 500)
        assertEquals(listOf(4L, 9L), VictimListRules.sortForList(listOf(a, b)).map { it.sessionId })
    }

    @Test fun liveDurationAddsElapsedMinutesSinceFirstSeq() {
        val v = victim(1, firstSeq = 0L, sosMin = 2)
        assertEquals(2L, VictimListRules.liveSosDurationMin(v, nowMs = 0L))
        // 3 dk 30 sn geçti: tam dakika 3 → 2 + 3 = 5
        assertEquals(5L, VictimListRules.liveSosDurationMin(v, nowMs = 3 * 60_000L + 30_000L))
        assertEquals(5L, VictimListRules.liveSosDurationMin(v, nowMs = 3 * 60_000L))
    }

    @Test fun liveDurationNeverGoesNegativeOnClockSkew() {
        val v = victim(1, firstSeq = 10_000L, sosMin = 4)
        assertEquals(4L, VictimListRules.liveSosDurationMin(v, nowMs = 0L))
    }

    @Test fun signalLostAfterFiveMinutesWithoutPacket() {
        val v = victim(1, lastSeen = 0L)
        assertFalse(VictimListRules.isSignalLost(v, nowMs = VictimListRules.SIGNAL_LOST_MS - 1))
        assertTrue(VictimListRules.isSignalLost(v, nowMs = VictimListRules.SIGNAL_LOST_MS))
    }

    @Test fun hopZeroIsDirectAndPositiveIsRelayed() {
        assertFalse(VictimListRules.isRelayed(victim(1, hop = 0)))
        assertTrue(VictimListRules.isRelayed(victim(1, hop = 2)))
    }

    @Test fun shortSessionIdIsAnonymousSixHexDigits() {
        assertEquals("00ABCD", VictimListRules.shortSessionId(0x12_00ABCDL))
        assertEquals("000001", VictimListRules.shortSessionId(1L))
    }

    @Test fun notesAreTrimmedAndBounded() {
        assertEquals("ilk ekip geldi", VictimListRules.validNote("  ilk ekip geldi  "))
        assertNull(VictimListRules.validNote("   "))
        assertNull(VictimListRules.validNote("a".repeat(VictimListRules.NOTE_MAX_CHARS + 1)))
        assertEquals("a".repeat(VictimListRules.NOTE_MAX_CHARS), VictimListRules.validNote("a".repeat(VictimListRules.NOTE_MAX_CHARS)))
    }
}
