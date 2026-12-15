package com.connect.mobile.rescuer.victims

import com.connect.mobile.data.db.entity.SyncStatus
import com.connect.mobile.data.victims.DiscoveredVictim
import com.connect.mobile.data.victims.FieldNote
import com.connect.mobile.data.victims.VictimRepository
import com.connect.mobile.protocol.ActivityState
import com.connect.mobile.protocol.HealthInfo
import com.connect.mobile.protocol.SosCodec
import com.connect.mobile.protocol.SosPacket
import com.connect.mobile.protocol.SosProtocol
import com.connect.mobile.rescuer.scan.ScanPacketProcessor
import com.connect.mobile.ui.rescuer.victims.TICK_MS
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * OSP-106 (S6-7, T-7.11, AC-S6-7.2, K11): gerçek [ScanPacketProcessor] + durum kuralı, simüle akışta.
 *
 * Depo, bu senaryodaki DB davranışını taklit eder (tek oturum, tek seq, zamanca artan yakalamalar): son yakalamanın
 * hop'u last_hop_count olur (touchLastSeen), hop 0 yakalamalar last_direct_seen_at'i ileri alır (touchDirectSeen).
 * Gerçek SQL davranışı cihaz testi VictimDaoTest'te ayrıca doğrulanır.
 */
class DirectStatusStreamTest {

    private class ModelRepository : VictimRepository {
        var lastHop: Int? = null
        var lastDirectAt: Long? = null
        val directWrites = mutableListOf<Long>()

        override suspend fun recordCapture(packet: SosPacket, rssi: Int, rawPayload: ByteArray, observedAtMs: Long) {
            lastHop = packet.hopCount
            if (packet.hopCount == 0) {
                lastDirectAt = maxOf(lastDirectAt ?: Long.MIN_VALUE, observedAtMs)
                directWrites += observedAtMs
            }
        }

        fun victim(): DiscoveredVictim = DiscoveredVictim(
            sessionId = SESSION,
            lastSeqNum = SEQ,
            seqFirstSeenAtMs = 0L,
            firstSeenAtMs = 0L,
            lastSeenAtMs = 0L,
            headcount = 1,
            batteryPct = 50,
            sosDurationMin = 0,
            baroPressureHpa = null,
            activityState = ActivityState.INCONCLUSIVE,
            health = HealthInfo(),
            lastRssi = -60,
            lastHopCount = lastHop!!,
            syncStatus = SyncStatus.PENDING,
            lastDirectSeenAtMs = lastDirectAt,
        )

        override suspend fun addFieldNote(sessionId: Long, text: String): String = "n"
        override suspend fun purgeExpiredRecords(cutoffEpochMs: Long): Int = 0
        override fun observeVictims(): Flow<List<DiscoveredVictim>> = emptyFlow()
        override fun observeVictim(sessionId: Long): Flow<DiscoveredVictim?> = emptyFlow()
        override fun observeFieldNotes(sessionId: Long): Flow<List<FieldNote>> = emptyFlow()
    }

    /**
     * Doğrudan kopya 10 sn'de bir, aktarılmış kopya 2 sn'de bir, 5 dk: durum her saniye doğrudan (0 geçiş).
     * Doğrudan kopyalar kesilince ekrandaki durum (15 sn'lik tikte hesaplanır) son KAYDEDİLEN doğrudan kopyadan
     * 60–75 sn sonra aktarılmışa döner ve öyle kalır.
     */
    @Test fun t7_11_noFlickerAndRelayedWithinTickAfterFreshnessExpires() = runTest {
        val repo = ModelRepository()
        var now = 0L
        val processor = ScanPacketProcessor(repository = repo, wallClockMs = { now }, elapsedClockMs = { now })
        suspend fun copy(hop: Int) {
            val packet = SosPacket(sessionId = SESSION, seqNum = SEQ, hopCount = hop, batteryPct = 50)
            processor.process(SosProtocol.COMPANY_ID, SosCodec.encodeManufacturerData(packet), -60)
        }

        val directStopsAt = 300_000L
        val end = 600_000L
        var flips = 0
        var previous: Boolean? = null
        var displayedRelayedAt: Long? = null
        var displayed = true
        var lastDirectSent = 0L
        for (t in 0L..end step 1_000L) {
            now = t
            if (t < directStopsAt && t % 10_000L == 0L) {
                copy(hop = 0)
                lastDirectSent = t
            }
            if (t % 2_000L == 1_000L) copy(hop = 1 + (t / 2_000L % 2).toInt())

            val direct = VictimListRules.isDirect(repo.victim(), t)
            if (t < directStopsAt) {
                if (previous != null && previous != direct) flips++
                previous = direct
                assertTrue("t=$t doğrudan olmalı", direct)
            }
            if (t % TICK_MS == 0L) {
                displayed = VictimListRules.isDirect(repo.victim(), t)
                if (!displayed && displayedRelayedAt == null) displayedRelayedAt = t
            }
            if (displayedRelayedAt != null) assertTrue("t=$t aktarılmış kalmalı", !displayed)
        }
        assertEquals(0, flips)

        assertNotNull("aktarılmışa hiç dönmedi", displayedRelayedAt)
        val switchedAt = displayedRelayedAt!!
        val lastRecordedDirect = repo.directWrites.last()
        val afterRecorded = switchedAt - lastRecordedDirect
        assertTrue("son kayıtlı doğrudan kopyadan $afterRecorded ms", afterRecorded in 60_001L..75_000L)
        // Bilgi (raporlandı): doğrudan kopyalar 30 sn'de bir yazıldığı için son GÖNDERİLEN kopyaya göre süre kısalabilir.
        val afterSent = switchedAt - lastDirectSent
        assertTrue("son gönderilen doğrudan kopyadan $afterSent ms", afterSent in 30_001L..75_000L)
    }

    private companion object {
        const val SESSION = 0x0A0B0C0DL
        const val SEQ = 3
    }
}
