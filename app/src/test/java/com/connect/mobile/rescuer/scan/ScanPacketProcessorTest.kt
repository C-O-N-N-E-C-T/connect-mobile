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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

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
}
