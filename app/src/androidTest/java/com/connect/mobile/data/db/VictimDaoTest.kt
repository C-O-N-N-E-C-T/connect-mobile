package com.connect.mobile.data.db

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.connect.mobile.data.victims.RoomVictimRepository
import com.connect.mobile.protocol.ActivityState
import com.connect.mobile.protocol.SosCodec
import com.connect.mobile.protocol.SosPacket
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * OSP-106 (S6-7, T-7.9): bellek içi Room (şifresiz; SQL aynıdır) ile `last_direct_seen_at` ve son hop davranışı.
 * Gerçek veritabanına dokunmaz.
 */
@RunWith(AndroidJUnit4::class)
class VictimDaoTest {

    private val db = Room.inMemoryDatabaseBuilder(
        InstrumentationRegistry.getInstrumentation().targetContext,
        ConnectDatabase::class.java,
    ).build()

    private val repository = RoomVictimRepository(database = { db }, nowMs = { 99_000L })

    @After fun close() = db.close()

    private fun packet(hop: Int, seq: Int = 4) = SosPacket(
        sessionId = SESSION,
        seqNum = seq,
        hopCount = hop,
        batteryPct = 50,
        activityState = ActivityState.INCONCLUSIVE,
    )

    private suspend fun capture(hop: Int, at: Long, seq: Int = 4) {
        val p = packet(hop, seq)
        repository.recordCapture(p, rssi = -60 - hop, rawPayload = SosCodec.encodePayload(p), observedAtMs = at)
    }

    /** T-7.9: hop 2 @1000, hop 0 @2000, hop 1 @3000, eski doğrudan @500 → last_direct 2000, last_hop 1, tek satır. */
    @Test fun t7_9_directSeenMovesOnlyForwardAndHopFollowsLatestCapture() = runBlocking {
        capture(hop = 2, at = 1_000)
        assertNull(db.victimDao().getById(SESSION)!!.lastDirectSeenAt)

        capture(hop = 0, at = 2_000)
        capture(hop = 1, at = 3_000)
        capture(hop = 0, at = 500)

        val row = db.victimDao().getById(SESSION)!!
        assertEquals(2_000L, row.lastDirectSeenAt)
        assertEquals(1, row.lastHopCount)
        // AC-S6-7.1 "updates RSSI": son (zamanca en yeni) yakalama hop 1 → rssi -61; eski @500 doğrudan kopya ezmez.
        assertEquals(-61, row.lastRssi)
        assertEquals(1, db.victimDao().observeAll().first().size)
        assertEquals(4, db.victimDao().observationsFor(SESSION).size)
        assertEquals(2_000L, repository.observeVictim(SESSION).first()!!.lastDirectSeenAtMs)
    }

    /** Eşit an değiştirmez (koşul `<`), sonraki doğrudan kopya ileri alır; eski seq'in doğrudan kopyası da sayılır. */
    @Test fun equalTimeKeepsValueAndOlderSeqDirectCopyStillCounts() = runBlocking {
        capture(hop = 0, at = 5_000, seq = 9)
        capture(hop = 0, at = 5_000, seq = 9)
        assertEquals(5_000L, db.victimDao().getById(SESSION)!!.lastDirectSeenAt)
        capture(hop = 0, at = 6_000, seq = 8)
        val row = db.victimDao().getById(SESSION)
        assertNotNull(row)
        assertEquals(6_000L, row!!.lastDirectSeenAt)
        assertEquals(9, row.lastSeqNum)
    }

    private companion object {
        const val SESSION = 0x0BADF00DL
    }
}
