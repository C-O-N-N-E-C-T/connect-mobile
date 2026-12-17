package com.connect.mobile.rescuer.scan

import com.connect.mobile.data.victims.DiscoveredVictim
import com.connect.mobile.data.victims.FieldNote
import com.connect.mobile.data.victims.VictimRepository
import com.connect.mobile.protocol.ActivityState
import com.connect.mobile.protocol.RejectReason
import com.connect.mobile.protocol.SosCodec
import com.connect.mobile.protocol.SosPacket
import com.connect.mobile.protocol.SosProtocol
import com.connect.mobile.util.AppLogger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import kotlin.random.Random

/**
 * OSP-89: [ScanPacketProcessor] ile 13 red kuralı, 18-bayt ham yük kaydı, sınırlı LRU
 * yineleme bastırma, 30 sn RSSI seyreltme (K5) ve DB/log hata dayanıklılığı testleri.
 */
class ScanPacketProcessorTest {

    private class FakeVictimRepository : VictimRepository {
        data class CaptureCall(
            val packet: SosPacket,
            val rssi: Int,
            val rawPayload: ByteArray,
            val observedAtMs: Long,
        )

        val captures = mutableListOf<CaptureCall>()
        val hops: List<Int> get() = captures.map { it.packet.hopCount }
        var failNextWrite: Boolean = false

        override suspend fun recordCapture(
            packet: SosPacket,
            rssi: Int,
            rawPayload: ByteArray,
            observedAtMs: Long,
        ) {
            if (failNextWrite) {
                failNextWrite = false
                throw IOException("simulated encrypted db error")
            }
            captures += CaptureCall(packet, rssi, rawPayload.copyOf(), observedAtMs)
        }

        override suspend fun addFieldNote(sessionId: Long, text: String): String = "note-id"
        override suspend fun purgeExpiredRecords(cutoffEpochMs: Long): Int = 0
        override fun observeVictims(): Flow<List<DiscoveredVictim>> = emptyFlow()
        override fun observeVictim(sessionId: Long): Flow<DiscoveredVictim?> = emptyFlow()
        override fun observeFieldNotes(sessionId: Long): Flow<List<FieldNote>> = emptyFlow()
    }

    private class RecordingLogSink : ObservationLogSink {
        val capturedEvents = mutableListOf<CaptureEventKind>()
        val capturedRssis = mutableListOf<Int>()
        val capturedHops = mutableListOf<Int>()
        val rejectedReasons = mutableListOf<RejectReason>()
        var throwOnLog: Boolean = false

        override fun recordCapture(
            eventKind: CaptureEventKind,
            sessionId: Long,
            seqNum: Int,
            segIdx: Int,
            rssi: Int,
            hopCount: Int,
            wallTimeMs: Long,
            elapsedTimeMs: Long,
        ) {
            if (throwOnLog) throw IllegalStateException("disk full")
            capturedEvents += eventKind
            capturedRssis += rssi
            capturedHops += hopCount
        }

        override fun recordRejected(
            reason: RejectReason,
            companyId: Int,
            payloadSize: Int,
            wallTimeMs: Long,
            elapsedTimeMs: Long,
        ) {
            if (throwOnLog) throw IllegalStateException("disk full")
            rejectedReasons += reason
        }
    }

    private fun validPacket(
        sessionId: Long = 0x10203040L,
        seqNum: Int = 1,
        hopCount: Int = 0,
        batteryPct: Int = 85,
    ) = SosPacket(
        sessionId = sessionId,
        seqNum = seqNum,
        hopCount = hopCount,
        batteryPct = batteryPct,
        activityState = ActivityState.INCONCLUSIVE,
    )

    private fun validMfgData(packet: SosPacket = validPacket()): ByteArray =
        SosCodec.encodeManufacturerData(packet)

    @Test
    fun rejectsAll13RedRulesWithStructuredReasonsAndZeroDbWrites() = runTest {
        val repo = FakeVictimRepository()
        val sink = RecordingLogSink()
        val loggerMessages = mutableListOf<String>()
        val processor = ScanPacketProcessor(
            repository = repo,
            logSink = sink,
            logger = AppLogger { loggerMessages += it },
            wallClockMs = { 1_000L },
            elapsedClockMs = { 100L },
        )

        val base = validMfgData()
        val cases: List<Pair<RejectReason, Pair<Int, ByteArray?>>> = listOf(
            RejectReason.COMPANY_ID to (0x004C to base.copyOf()),
            RejectReason.MAGIC to (SosProtocol.COMPANY_ID to byteArrayOf(0x43, 0x00) + ByteArray(18)),
            RejectReason.LEN to (SosProtocol.COMPANY_ID to (SosProtocol.magic() + ByteArray(17))),
            RejectReason.VERSION to (SosProtocol.COMPANY_ID to base.copyOf().apply { this[2] = 0x21 }),
            RejectReason.SEGMENT to (SosProtocol.COMPANY_ID to base.copyOf().apply { this[2] = 0x10 }),
            RejectReason.SESSION_ZERO to (SosProtocol.COMPANY_ID to base.copyOf().apply {
                this[3] = 0; this[4] = 0; this[5] = 0; this[6] = 0
            }),
            RejectReason.HEADCOUNT_ZERO to (SosProtocol.COMPANY_ID to base.copyOf().apply { this[10] = 0 }),
            RejectReason.BATTERY_RANGE to (SosProtocol.COMPANY_ID to base.copyOf().apply { this[11] = 101 }),
            RejectReason.ROUTING_ZERO to (SosProtocol.COMPANY_ID to base.copyOf().apply { this[9] = 0 }),
            RejectReason.HOPS_EXCEEDED to (SosProtocol.COMPANY_ID to base.copyOf().apply { this[9] = 0x56 }),
            RejectReason.ACTIVITY_INVALID to (SosProtocol.COMPANY_ID to base.copyOf().apply { this[16] = 0xC0.toByte() }),
            RejectReason.BLOOD_RANGE to (SosProtocol.COMPANY_ID to base.copyOf().apply { this[18] = 0x90.toByte() }),
            RejectReason.AGE_RANGE to (SosProtocol.COMPANY_ID to base.copyOf().apply { this[18] = 0x06 }),
        )

        assertEquals(RejectReason.entries.size, cases.size)
        for ((expectedReason, input) in cases) {
            val res = processor.process(input.first, input.second, rssi = -70)
            assertEquals(ScanFrameResult.Rejected(expectedReason), res)
        }

        assertTrue(repo.captures.isEmpty())
        assertEquals(cases.map { it.first }, sink.rejectedReasons)
        assertEquals(cases.size, loggerMessages.size)
        assertTrue(loggerMessages.zip(cases).all { (msg, c) -> msg.contains(c.first.name) })
    }

    @Test
    fun firstSightPersists18BytePayloadWithoutMagicAndLogsFirstReception() = runTest {
        val repo = FakeVictimRepository()
        val sink = RecordingLogSink()
        val processor = ScanPacketProcessor(
            repository = repo,
            logSink = sink,
            wallClockMs = { 50_000L },
            elapsedClockMs = { 1_000L },
        )

        val packet = validPacket()
        val res = processor.process(SosProtocol.COMPANY_ID, validMfgData(packet), rssi = -62)

        assertEquals(ScanFrameResult.AcceptedFirstSight(packet, CaptureEventKind.FIRST_RECEPTION), res)
        assertEquals(1, repo.captures.size)
        assertEquals(-62, repo.captures.single().rssi)
        assertEquals(50_000L, repo.captures.single().observedAtMs)
        assertEquals(18, repo.captures.single().rawPayload.size)
        assertArrayEquals(SosCodec.encodePayload(packet), repo.captures.single().rawPayload)
        assertEquals(listOf(CaptureEventKind.FIRST_RECEPTION), sink.capturedEvents)
    }

    @Test
    fun suppressesDuplicatesInside30sWindowAndSamplesRssiAt30s() = runTest {
        val repo = FakeVictimRepository()
        val sink = RecordingLogSink()
        var wall = 10_000L
        var elapsed = 1_000L
        val processor = ScanPacketProcessor(
            repository = repo,
            logSink = sink,
            wallClockMs = { wall },
            elapsedClockMs = { elapsed },
        )

        val p1 = validPacket(seqNum = 1)
        val raw1 = validMfgData(p1)

        assertTrue(processor.process(SosProtocol.COMPANY_ID, raw1, -60) is ScanFrameResult.AcceptedFirstSight)

        elapsed += 10_000L; wall += 10_000L
        assertTrue(processor.process(SosProtocol.COMPANY_ID, raw1, -61) is ScanFrameResult.SuppressedDuplicate)

        elapsed += 19_999L; wall += 19_999L // +29_999 ms
        assertTrue(processor.process(SosProtocol.COMPANY_ID, raw1, -63) is ScanFrameResult.SuppressedDuplicate)
        assertEquals(1, repo.captures.size)

        elapsed += 1L; wall += 1L // tam +30_000 ms
        val rssiRes = processor.process(SosProtocol.COMPANY_ID, raw1, -64)
        assertEquals(ScanFrameResult.AcceptedRssiSample(p1), rssiRes)
        assertEquals(2, repo.captures.size)

        // Hemen ardından gelen tekrar yine 30 sn bastırılır.
        elapsed += 15_000L; wall += 15_000L
        assertTrue(processor.process(SosProtocol.COMPANY_ID, raw1, -65) is ScanFrameResult.SuppressedDuplicate)
        assertEquals(2, repo.captures.size)

        // Aynı oturum için daha yeni seqNum 30 sn beklemeden hemen işlenir.
        val p2 = validPacket(seqNum = 2)
        val seqUpdate = processor.process(SosProtocol.COMPANY_ID, validMfgData(p2), -58)
        assertEquals(ScanFrameResult.AcceptedFirstSight(p2, CaptureEventKind.SEQ_UPDATE), seqUpdate)
        assertEquals(3, repo.captures.size)

        // Eski seqNum=0 (LRU'da yok) geldiğinde STALE_SEQ olarak yine yakalanır.
        val p0 = validPacket(seqNum = 0)
        val stale = processor.process(SosProtocol.COMPANY_ID, validMfgData(p0), -72)
        assertEquals(ScanFrameResult.AcceptedFirstSight(p0, CaptureEventKind.STALE_SEQ), stale)
        assertEquals(4, repo.captures.size)

        assertEquals(
            listOf(
                CaptureEventKind.FIRST_RECEPTION,
                CaptureEventKind.RSSI_SAMPLE,
                CaptureEventKind.SEQ_UPDATE,
                CaptureEventKind.STALE_SEQ,
            ),
            sink.capturedEvents,
        )
    }

    @Test
    fun distinctSegmentsAreTrackedIndependentlyInLru() = runTest {
        val repo = FakeVictimRepository()
        val processor = ScanPacketProcessor(repository = repo, elapsedClockMs = { 500L })

        val seg0 = SosPacket(sessionId = 99L, seqNum = 1, segIdx = 0, segTotal = 2, batteryPct = 90)
        val seg1 = SosPacket(sessionId = 99L, seqNum = 1, segIdx = 1, segTotal = 2, batteryPct = 90)

        assertTrue(processor.process(SosProtocol.COMPANY_ID, validMfgData(seg0), -60) is ScanFrameResult.AcceptedFirstSight)
        assertTrue(processor.process(SosProtocol.COMPANY_ID, validMfgData(seg1), -61) is ScanFrameResult.AcceptedFirstSight)
        assertEquals(2, repo.captures.size)
    }

    @Test
    fun dbFailureDoesNotPoisonLruAndLogFailureDoesNotDropCapture() = runTest {
        val repo = FakeVictimRepository().apply { failNextWrite = true }
        val sink = RecordingLogSink().apply { throwOnLog = true }
        val processor = ScanPacketProcessor(
            repository = repo,
            logSink = sink,
            elapsedClockMs = { 1_000L },
        )

        val packet = validPacket()
        val mfg = validMfgData(packet)

        // İlk denemede DB hata atar; istisna yukarı çıkar ama LRU kirlenmez.
        var threw = false
        try {
            processor.process(SosProtocol.COMPANY_ID, mfg, -70)
        } catch (_: IOException) {
            threw = true
        }
        assertTrue(threw)
        assertTrue(repo.captures.isEmpty())

        // İkinci denemede DB düzelir; log sink hata atsa bile yakalama başarılı olur.
        val retry = processor.process(SosProtocol.COMPANY_ID, mfg, -68)
        assertEquals(ScanFrameResult.AcceptedFirstSight(packet, CaptureEventKind.FIRST_RECEPTION), retry)
        assertEquals(1, repo.captures.size)
    }

    @Test
    fun normalizesRssiNotAvailableAndOutOfRangeValues() = runTest {
        val repo = FakeVictimRepository()
        val sink = RecordingLogSink()
        val processor = ScanPacketProcessor(
            repository = repo,
            logSink = sink,
            elapsedClockMs = { 1_000L },
        )

        // rssi = 127 (Android RSSI_NOT_AVAILABLE) -> -127
        processor.process(SosProtocol.COMPANY_ID, validMfgData(validPacket(sessionId = 1L)), 127)
        // rssi = 200 -> 126 (backend üst sınırı)
        processor.process(SosProtocol.COMPANY_ID, validMfgData(validPacket(sessionId = 2L)), 200)
        // rssi = -200 -> -127 (backend alt sınırı)
        processor.process(SosProtocol.COMPANY_ID, validMfgData(validPacket(sessionId = 3L)), -200)

        assertEquals(listOf(-127, 126, -127), repo.captures.map { it.rssi })
        assertEquals(listOf(-127, 126, -127), sink.capturedRssis)
    }

    // --- OSP-106 (S6-7): doğrudan / aktarılmış kopya sınıfları ---

    /** Sanal saatli işlemci; [elapsed] testin kendisi ilerletir. */
    private class Rig(lruCapacity: Int = 1_024) {
        val repo = FakeVictimRepository()
        val sink = RecordingLogSink()
        var elapsed = 0L
        val processor = ScanPacketProcessor(
            repository = repo,
            logSink = sink,
            wallClockMs = { 1_700_000_000_000L + elapsed },
            elapsedClockMs = { elapsed },
            lruCapacity = lruCapacity,
        )

        suspend fun at(t: Long, packet: SosPacket): ScanFrameResult {
            elapsed = t
            return processor.process(SosProtocol.COMPANY_ID, SosCodec.encodeManufacturerData(packet), -60)
        }
    }

    private fun copy(hop: Int, sessionId: Long = 0x10203040L, seqNum: Int = 7) =
        validPacket(sessionId = sessionId, seqNum = seqNum, hopCount = hop)

    /** T-7.1 (AC-S6-7.1): aktarılmış kopyadan (hop 2) 1 sn sonra gelen doğrudan kopya kabul edilir, RSSI_SAMPLE. */
    @Test fun t7_1_directAfterRelayedIsAcceptedAsRssiSample() = runTest {
        val r = Rig()
        assertTrue(r.at(0, copy(hop = 2)) is ScanFrameResult.AcceptedFirstSight)
        val result = r.at(1_000, copy(hop = 0))
        assertTrue("sonuç: $result", result is ScanFrameResult.AcceptedRssiSample)
        assertEquals(listOf(2, 0), r.repo.hops)
        assertEquals(listOf(CaptureEventKind.FIRST_RECEPTION, CaptureEventKind.RSSI_SAMPLE), r.sink.capturedEvents)
        // S6: CSV'ye giden satır RSSI_SAMPLE ve hop_count = 0.
        assertEquals(listOf(2, 0), r.sink.capturedHops)
    }

    /** T-7.2 (AC-S6-7.1): doğrudan sınıfın 30 sn'si kendi ilk kabulünden sayılır; sınır tam 30 000 ms. */
    @Test fun t7_2_directClassHasItsOwn30sWindow() = runTest {
        val r = Rig()
        r.at(0, copy(hop = 2))
        r.at(1_000, copy(hop = 0))
        assertTrue(r.at(2_000, copy(hop = 0)) is ScanFrameResult.SuppressedDuplicate)
        assertTrue(r.at(30_999, copy(hop = 0)) is ScanFrameResult.SuppressedDuplicate)
        assertTrue(r.at(31_000, copy(hop = 0)) is ScanFrameResult.AcceptedRssiSample)
        assertEquals(listOf(2, 0, 0), r.repo.hops)
        assertEquals(CaptureEventKind.RSSI_SAMPLE, r.sink.capturedEvents.last())
    }

    /** T-7.3 (AC-S6-7.2, AC-S6-7.3): doğrudan t=0, hop 1 t=10, hop 2 t=20 → 1 mantıksal kayıt, 1 örnek, 1 bastırma. */
    @Test fun t7_3_hop1AndHop2ShareTheRelayedClass() = runTest {
        val r = Rig()
        assertTrue(r.at(0, copy(hop = 0)) is ScanFrameResult.AcceptedFirstSight)
        assertTrue(r.at(10, copy(hop = 1)) is ScanFrameResult.AcceptedRssiSample)
        assertTrue(r.at(20, copy(hop = 2)) is ScanFrameResult.SuppressedDuplicate)
        assertEquals(listOf(CaptureEventKind.FIRST_RECEPTION, CaptureEventKind.RSSI_SAMPLE), r.sink.capturedEvents)
        assertEquals(1, r.sink.capturedEvents.count { it != CaptureEventKind.RSSI_SAMPLE })
    }

    /**
     * T-7.4 (AC-S6-7.3, AC-09, özellik testi): tohum 5; 20 örnek, örnek başına 1–50 kopya, hop 0–5, 5 dk içinde
     * karışık sıra. Her örnek için tam bir mantıksal kayıt; recordCapture çağrıları başvuru modeliyle birebir:
     * bir kopya ancak aynı sınıftaki son KABUL edilen kopyadan en az 30 sn sonra gelirse yazılır (sınıf başına
     * 30 sn'de en çok bir yazma, yani örnek başına 30 sn'de en çok iki).
     */
    @Test fun t7_4_propertyOneLogicalRecordPerInstance() = runTest {
        val random = Random(5)
        data class Copy(val t: Long, val instance: Int, val hop: Int)
        val sessions = listOf(0x1000_0001L, 0x1000_0002L, 0x1000_0003L, 0x1000_0004L, 0x1000_0005L)
        val instances = List(20) { i -> sessions[i % sessions.size] to (i / sessions.size) + 1 } // (oturum, seq)
        val copies = instances.indices.flatMap { i ->
            List(random.nextInt(1, 51)) { Copy(random.nextLong(0, 300_000), i, random.nextInt(0, 6)) }
        }.sortedWith(compareBy({ it.t }, { it.instance }))

        val r = Rig()
        val expectedWrites = mutableMapOf<Int, Int>()
        val lastAccepted = mutableMapOf<Pair<Int, Boolean>, Long>()
        val logicalByInstance = mutableMapOf<Int, Int>()
        for (c in copies) {
            val (session, seq) = instances[c.instance]
            val before = r.sink.capturedEvents.size
            r.at(c.t, validPacket(sessionId = session, seqNum = seq, hopCount = c.hop))

            val cls = c.instance to (c.hop == 0)
            val prev = lastAccepted[cls]
            if (prev == null || c.t - prev >= 30_000L) {
                lastAccepted[cls] = c.t
                expectedWrites.merge(c.instance, 1, Int::plus)
            }
            if (r.sink.capturedEvents.size > before && r.sink.capturedEvents.last() != CaptureEventKind.RSSI_SAMPLE) {
                logicalByInstance.merge(c.instance, 1, Int::plus)
            }
        }
        for (i in instances.indices) {
            assertEquals("örnek $i mantıksal kayıt", 1, logicalByInstance[i])
            val (session, seq) = instances[i]
            val written = r.repo.captures.count { it.packet.sessionId == session && it.packet.seqNum == seq }
            assertEquals("örnek $i yazma sayısı", expectedWrites[i], written)
        }
        assertTrue("hem doğrudan hem aktarılmış kopya denenmiş olmalı", copies.any { it.hop == 0 } && copies.any { it.hop > 0 })
    }

    /** T-7.5 (AC-S6-7.4): aktarılmış kopyalar hop sayısı farklı olsa da 30 sn içinde bastırılır (OSP-89 davranışı). */
    @Test fun t7_5_relayedCopiesWithDifferentHopsAreSuppressed() = runTest {
        val r = Rig()
        r.at(0, copy(hop = 1))
        val second = r.at(5_000, copy(hop = 2))
        assertTrue(second is ScanFrameResult.SuppressedDuplicate)
        assertEquals(1, r.repo.captures.size)
    }

    /**
     * T-7.6: kapasite 1 024; 1 025 farklı örnekten sonra ilk örnek (doğrudan) yeniden → çökme yok. Mevcut davranış
     * (OSP-89, belgelendi): atılan anahtar tanınmaz; örnek yeniden yazılır ve oturumu da atıldığı için yeniden
     * FIRST_RECEPTION olarak loglanır. Bellek iki önbellekte de kapasiteyle sınırlıdır (BoundedLruCache).
     */
    @Test fun t7_6_evictedInstanceIsTreatedAsNew() = runTest {
        val r = Rig(lruCapacity = 1_024)
        for (i in 0 until 1_025) r.at(i.toLong(), copy(hop = 0, sessionId = 0x2000_0000L + i, seqNum = 1))
        val again = r.at(2_000, copy(hop = 0, sessionId = 0x2000_0000L, seqNum = 1))
        assertTrue("sonuç: $again", again is ScanFrameResult.AcceptedFirstSight)
        assertEquals(CaptureEventKind.FIRST_RECEPTION, (again as ScanFrameResult.AcceptedFirstSight).eventKind)
        assertEquals(1_026, r.repo.captures.size)
    }

    /**
     * AC-S6-7.3 (PR incelemesi): bastırılan kopya örneğin LRU sırasını da tazeler. Kapasite 2: A yazılır, B yazılır,
     * A'nın kopyası bastırılır (A tazelenir), C yazılır (B atılır). 30 sn sonra A'nın kopyası ikinci mantıksal kayıt
     * değil RSSI_SAMPLE olmalı.
     */
    @Test fun suppressedCopyKeepsInstanceRecentInLru() = runTest {
        val r = Rig(lruCapacity = 2)
        val a = copy(hop = 0, sessionId = 0x3000_0001L, seqNum = 1)
        assertTrue(r.at(0, a) is ScanFrameResult.AcceptedFirstSight)
        assertTrue(r.at(1_000, copy(hop = 0, sessionId = 0x3000_0002L, seqNum = 1)) is ScanFrameResult.AcceptedFirstSight)
        assertTrue(r.at(2_000, a) is ScanFrameResult.SuppressedDuplicate)
        assertTrue(r.at(3_000, copy(hop = 0, sessionId = 0x3000_0003L, seqNum = 1)) is ScanFrameResult.AcceptedFirstSight)

        val again = r.at(31_000, a)
        assertTrue("sonuç: $again", again is ScanFrameResult.AcceptedRssiSample)
        assertEquals(3, r.sink.capturedEvents.count { it != CaptureEventKind.RSSI_SAMPLE })
    }

    /** DB yazımı başarısızsa iki önbellek de güncellenmez: aynı doğrudan kopya hemen yeniden denenebilir. */
    @Test fun failedWriteLeavesBothCachesUntouched() = runTest {
        val r = Rig()
        r.at(0, copy(hop = 2))
        r.repo.failNextWrite = true
        val failed = runCatching { r.at(1_000, copy(hop = 0)) }
        assertTrue(failed.isFailure)
        val retry = r.at(1_001, copy(hop = 0))
        assertTrue("sonuç: $retry", retry is ScanFrameResult.AcceptedRssiSample)
        assertNotNull(r.repo.captures.lastOrNull { it.packet.hopCount == 0 })
        assertFalse(r.sink.capturedEvents.drop(1).any { it != CaptureEventKind.RSSI_SAMPLE })
    }

    // --- OSP-108 (S6-9): kurtarıcı deney hop süzgeci ---

    /**
     * T-9.5 (kurtarıcı yarısı, AC-S6-9.3): rescuerAcceptHop [2]; hop 0, 2, 3 kopyaları → yalnızca hop 2 kaydedilir,
     * diğerleri FilteredHop.
     */
    @Test fun t9_5_rescuerHopFilterRecordsOnlyTheConfiguredHop() = runTest {
        val repo = FakeVictimRepository()
        val sink = RecordingLogSink()
        val processor = ScanPacketProcessor(
            repository = repo,
            logSink = sink,
            elapsedClockMs = { 0L },
            rescuerAccepts = { it in setOf(2) },
        )
        val results = listOf(0, 2, 3).map { hop ->
            processor.process(SosProtocol.COMPANY_ID, validMfgData(validPacket(sessionId = 0x5000_0000L + hop, hopCount = hop)), -60)
        }
        assertEquals(ScanFrameResult.FilteredHop(0), results[0])
        assertTrue(results[1] is ScanFrameResult.AcceptedFirstSight)
        assertEquals(ScanFrameResult.FilteredHop(3), results[2])
        assertEquals(listOf(2), repo.hops)
        assertEquals(listOf(2), sink.capturedHops)
    }

    /**
     * T-9.6 (AC-S6-9.3): kabul edilmeyen hop'lar için depo hiç çağrılmaz ve gerçek CSV'de satır yoktur. Süzülen kopya
     * dedup önbelleğine de girmez: aynı örnek kabul edilen hop'la hemen gelince ilk görülme olarak kaydedilir.
     */
    @Test fun t9_6_filteredHopsNeverReachRepositoryOrCsv() = runTest {
        val csv = java.io.File.createTempFile("osp108-observations", ".csv").apply { delete(); deleteOnExit() }
        val repo = FakeVictimRepository()
        val processor = ScanPacketProcessor(
            repository = repo,
            logSink = FileObservationLogSink(csv),
            elapsedClockMs = { 0L },
            rescuerAccepts = { it == 0 },
        )
        repeat(5) { processor.process(SosProtocol.COMPANY_ID, validMfgData(validPacket(hopCount = 1)), -60) }
        processor.process(SosProtocol.COMPANY_ID, validMfgData(validPacket(hopCount = 4)), -60)
        assertTrue(repo.captures.isEmpty())
        assertFalse("CSV oluşmamalı ya da boş olmalı", csv.exists() && csv.readLines().any { it.isNotBlank() })

        val accepted = processor.process(SosProtocol.COMPANY_ID, validMfgData(validPacket(hopCount = 0)), -60)
        assertTrue("sonuç: $accepted", accepted is ScanFrameResult.AcceptedFirstSight)
        assertEquals(listOf(0), repo.hops)
        val dataRows = csv.readLines().drop(1).filter { it.isNotBlank() }
        assertEquals(1, dataRows.size)
    }
}
