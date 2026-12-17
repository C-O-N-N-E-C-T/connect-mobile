package com.connect.mobile.relay

import com.connect.mobile.ble.scan.ScanStartThrottle
import com.connect.mobile.protocol.RejectReason
import com.connect.mobile.protocol.SosProtocol
import com.connect.mobile.relay.RelayEngineEvent.AdvertiserFailed
import com.connect.mobile.relay.RelayEngineEvent.CycleStarted
import com.connect.mobile.relay.RelayEngineEvent.Dropped
import com.connect.mobile.relay.RelayEngineEvent.Duplicate
import com.connect.mobile.relay.RelayEngineEvent.Forwarded
import com.connect.mobile.relay.RelayEngineEvent.Replaced
import com.connect.mobile.relay.RelayEngineEvent.ScannerFailed
import com.connect.mobile.relay.RelayEngineEvent.Transmitted
import com.connect.mobile.sos.broadcast.AdvParams
import com.connect.mobile.sos.broadcast.AdvPhase
import com.connect.mobile.sos.broadcast.BleFailure
import com.connect.mobile.sos.broadcast.BleSosBroadcaster
import com.connect.mobile.sos.broadcast.BleStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * OSP-102 (S6-3): RelayEngine, tamamen sanal zamanda (runTest + StandardTestDispatcher). Test adları Jira OSP-102
 * kartının T-3.x numaralarıdır; E1–E10 tasarım §7.2'deki ek testlerdir. Varsayılan ayar + FixedRandom(100):
 * her jitter 100 ms, pencere 2 000 ms (1. yayın 100–2 100, 2. 2 200–4 200, 3. 4 300–6 300).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RelayEngineTest {

    private fun packet(ttl: Int = 5, hop: Int = 0, sessionId: Long = 0xA1B2C3D4L, seq: Int = 0x1234): ByteArray =
        distinctivePacket(ttl = ttl, hop = hop, sessionId = sessionId, seq = seq).bytes()

    /** Motoru başlatır ve taramanın açılmasını bekler (t = 0). */
    private fun TestScope.started(rig: EngineRig) = rig.start().also { runCurrent() }

    private fun TestScope.advance(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    private fun sessionOf(data: ByteArray): Long =
        RelayHeaderParser.parse(SosProtocol.COMPANY_ID, data).okHeader().sessionId

    // --- T-3.1 / AC-S6-3.1 ---

    @Test fun t3_1_validFrameIsAdvertisedThreeTimesWithOnlyTheRoutingByteRewritten() = runTest {
        val rig = EngineRig(this)
        started(rig)
        val input = packet(ttl = 5, hop = 0)

        rig.scanner.emit(input)
        advance(20_000)

        val starts = rig.advertiser.starts
        assertEquals(3, starts.size)
        for (s in starts) {
            assertEquals(0x41.toByte(), s.data[RelayHeaderParser.ROUTING_INDEX])
            for (i in input.indices) {
                if (i != RelayHeaderParser.ROUTING_INDEX) assertEquals("bayt $i", input[i], s.data[i])
            }
            assertEquals(AdvParams(AdvPhase.LOW_LATENCY, RelayEngine.TX_POWER_LEVEL), s.params)
        }
        assertEquals(listOf(100L, 2_200L, 4_300L), rig.advertiser.startTimes.map { it.second })
        for ((gen, at) in rig.advertiser.startTimes) {
            val stoppedAt = rig.advertiser.stopTimes.first { it.first == gen }.second
            assertEquals("kuşak $gen", at + 2_000L, stoppedAt)
        }
        val gens = starts.map { it.gen }
        assertEquals(gens.sorted().distinct(), gens)
        assertEquals(1, rig.of<Forwarded>().size)
    }

    // --- T-3.2 / AC-S6-3.2 (Q10 (b)) ---

    @Test fun t3_2_duplicatesAtAnyHopNeverAddAdvertisements() = runTest {
        val rig = EngineRig(this)
        started(rig)

        rig.scanner.emit(packet(ttl = 5, hop = 0)) // ilk görülme
        repeat(100) { rig.scanner.emit(packet(ttl = 5, hop = 0)) }
        runCurrent()
        rig.scanner.emit(packet(ttl = 4, hop = 1)) // başka aktarıcıların kopyaları
        rig.scanner.emit(packet(ttl = 3, hop = 2))
        advance(20_000)

        assertEquals(3, rig.advertiser.starts.size)
        assertEquals(1, rig.of<Forwarded>().size)
        assertEquals(102, rig.of<Duplicate>().size)
        assertEquals(setOf(0, 1, 2), rig.of<Duplicate>().map { it.hop }.toSet())
        assertEquals(103L, rig.engine.processedFrames)
    }

    // --- T-3.3 / AC-S6-3.2 ---

    @Test fun t3_3_ruleDropsNeverAdvertise() = runTest {
        val rig = EngineRig(this, config = RelayConfig(hopLimit = 3))
        started(rig)

        // M16: farklı anahtarlar; aynı anahtar olsaydı ikincisi Duplicate olurdu.
        rig.scanner.emit(packet(ttl = 2, hop = 3, sessionId = 1L))
        rig.scanner.emit(packet(ttl = 0, hop = 2, sessionId = 2L))
        advance(20_000)

        assertEquals(0, rig.advertiser.starts.size)
        assertEquals(listOf(DropReason.HOP_LIMIT, DropReason.TTL_EXHAUSTED), rig.of<Dropped>().map { it.why })
        assertEquals(listOf(3, 2), rig.of<Dropped>().map { it.hop })
    }

    // --- T-3.4 / AC-S6-3.2 (Jira numaralandırması) ---

    @Test fun t3_4_parseRejectsNeverAdvertise() = runTest {
        val rig = EngineRig(this)
        started(rig)
        val badMagic = packet().also { it[0] = 'X'.code.toByte() }
        // Oturum 0: kodlayıcı reddeder, o yüzden oturum baytları (3..6) elle sıfırlanır.
        val sessionZero = packet().also { b -> for (i in 3..6) b[i] = 0 }

        rig.scanner.emit(badMagic, rssi = -71)
        rig.scanner.emit(sessionZero)
        advance(20_000)

        assertEquals(0, rig.advertiser.starts.size)
        assertEquals(
            listOf(
                Dropped(DropReason.PARSE, null, null, null, -71, RejectReason.MAGIC),
                Dropped(DropReason.PARSE, null, null, null, -60, RejectReason.SESSION_ZERO),
            ),
            rig.of<Dropped>(),
        )
    }

    // --- T-3.5 (i, ii) / AC-S6-3.3: paylaşılan sınırlayıcı ---

    @Test fun t3_5_scanStartGoesThroughTheSharedThrottle() = runTest {
        val rig = EngineRig(this)
        started(rig)

        assertEquals(1, rig.scanner.starts)
        assertTrue(rig.scanner.scanning)
        assertEquals(4, rig.throttle.remainingStarts(rig.clock()))
    }

    @Test fun t3_5_exhaustedSharedThrottleDelaysTheScanStart() = runTest {
        val throttle = ScanStartThrottle()
        repeat(5) { assertTrue(throttle.tryAcquire(0L)) } // ör. kurtarıcının az önceki başlatmaları
        val rig = EngineRig(this, throttle = throttle)
        started(rig)
        advance(29_999)
        assertEquals(0, rig.scanner.starts)

        advance(1)
        assertEquals(1, rig.scanner.starts)
    }

    // --- T-3.7 / AC-S6-3.5 ---

    @Test fun t3_7_startFailuresAreBoundedAndTheThirdIsFatal() = runTest {
        val rig = EngineRig(this)
        repeat(3) { rig.advertiser.startFailures.addLast(BleFailure.Other) }
        val job = started(rig)

        rig.scanner.emit(packet())
        advance(20_000)

        assertEquals(3, rig.advertiser.starts.size)
        val failures = rig.of<AdvertiserFailed>()
        assertEquals(List(3) { BleFailure.Other }, failures.map { it.failure })
        assertEquals(listOf(false, false, true), failures.map { it.fatal })
        assertEquals(listOf(1, 2, 3), failures.map { it.attempt })
        assertEquals(List(3) { false }, rig.of<Transmitted>().map { it.onAir })
        assertEquals(0, rig.scheduler.pendingCount())
        assertTrue(job.isActive)
    }

    // --- T-3.8 / AC-S6-3.5 ---

    @Test fun t3_8_successResetsTheConsecutiveFailureCounter() = runTest {
        val rig = EngineRig(this)
        rig.advertiser.autoStartStatuses.addLast(BleStatus.INTERNAL_ERROR)
        started(rig)

        rig.scanner.emit(packet(sessionId = 1L))
        advance(20_000)
        assertEquals(3, rig.advertiser.starts.size)
        assertEquals(
            listOf(AdvertiserFailed(BleFailure.Status(BleStatus.INTERNAL_ERROR), false, RelayKey(1L, 0x1234, 0), 1)),
            rig.of<AdvertiserFailed>(),
        )

        // İkinci örnek: iki hata daha. Sayaç sıfırlanmasaydı ikincisi 3. ardışık hata (fatal) olurdu.
        rig.advertiser.autoStartStatuses.addAll(listOf(BleStatus.INTERNAL_ERROR, BleStatus.INTERNAL_ERROR))
        rig.scanner.emit(packet(sessionId = 2L))
        advance(20_000)
        assertEquals(6, rig.advertiser.starts.size)
        assertEquals(listOf(false, false, false), rig.of<AdvertiserFailed>().map { it.fatal })
    }

    // --- T-3.9 / AC-S6-3.5 ---

    @Test fun t3_9_scannerErrorIsReportedAndTheEngineKeepsRunning() = runTest {
        val rig = EngineRig(this)
        val job = started(rig)

        rig.scanner.fail(2)
        runCurrent()
        assertEquals(listOf(ScannerFailed(2, fatal = false)), rig.of<ScannerFailed>())
        assertFalse(rig.scanner.scanning)

        advance(60_000)
        assertTrue(job.isActive)
        assertTrue(rig.scanner.starts >= 2)
        assertTrue(rig.scanner.scanning)
    }

    // --- T-3.10 / AC-S6-3.6 ---

    @Test fun t3_10_cancelInsideAWindowStopsAdvertiserAndScannerInTheSameCall() = runTest {
        val rig = EngineRig(this)
        val job = started(rig)
        rig.scanner.emit(packet())
        advance(1_000) // 1. yayın 100'de başladı, penceresi 2 100'e kadar
        val gen = rig.advertiser.lastGen
        assertTrue(rig.advertiser.stops.isEmpty())
        val scannerStopsBefore = rig.scanner.stops

        job.cancelAndJoin()

        assertEquals(listOf(gen), rig.advertiser.stops)
        assertEquals(scannerStopsBefore + 1, rig.scanner.stops)
        assertFalse(rig.scanner.scanning)
        advance(60_000)
        assertEquals(1, rig.advertiser.starts.size)
    }

    // --- T-3.11 / AC-S6-3.6: geri basınç ---

    @Test fun t3_11_tenThousandFramesAtOnceKeepMemoryBounded() = runTest {
        val rig = EngineRig(this)
        val job = started(rig)
        val frames = List(10_000) { packet(sessionId = it + 1L) }

        frames.forEach { rig.scanner.emit(it) } // tek eşzamanlı döngü: "1 ms içinde"
        runCurrent()

        assertTrue(job.isActive)
        assertEquals(10_000L, rig.engine.receivedFrames)
        val processed = rig.engine.processedFrames
        assertTrue("işlenen $processed", processed <= 10_000L)
        // Kanal 256 (DROP_OLDEST); bekleyen alıcıya doğrudan verilen ilk çerçeve tamponun dışındadır (§4.8).
        assertTrue("işlenen $processed", processed in RelayEngine.FRAME_CHANNEL_CAPACITY.toLong()..RelayEngine.FRAME_CHANNEL_CAPACITY + 1L)
        assertTrue(rig.scheduler.pendingCount() <= rig.config.maxPending)
        assertTrue(rig.dedup.size() <= rig.config.dedupCapacity)
        assertEquals(processed, (rig.of<Forwarded>().size + rig.of<Duplicate>().size + rig.of<Dropped>().size).toLong())
    }

    // --- Ek testler (tasarım §7.2) ---

    @Test fun e1_missingOnStartedIsAWatchdogFailureAndTheSetStopsAtTheWindowEnd() = runTest {
        val rig = EngineRig(this, autoStart = null)
        started(rig)
        rig.scanner.emit(packet())
        advance(2_100)

        assertEquals(listOf(BleFailure.Watchdog), rig.of<AdvertiserFailed>().map { it.failure })
        assertEquals(listOf(1 to 2_100L), rig.advertiser.stopTimes)
        assertEquals(listOf(Transmitted(RelayKey(0xA1B2C3D4L, 0x1234, 0), 1, 1, onAir = false)), rig.of<Transmitted>())
    }

    @Test fun e2_lateSuccessOfAnOldGenerationIsStoppedAgain() = runTest {
        val rig = EngineRig(this, autoStart = null)
        started(rig)
        rig.scanner.emit(packet())
        advance(2_150) // 1. kuşak bekçiyle 2 100'de durdu; 2. yayın 2 200'de
        assertEquals(listOf(1), rig.advertiser.stops)

        rig.advertiser.completeStart(gen = 1, status = BleStatus.SUCCESS)

        assertEquals(listOf(1, 1), rig.advertiser.stops)
    }

    @Test fun e3_framesAreProcessedDuringATransmissionWindow() = runTest {
        val rig = EngineRig(this)
        started(rig)
        rig.scanner.emit(packet(sessionId = 1L))
        advance(1_000) // 1. yayının penceresi içinde

        rig.scanner.emit(packet(sessionId = 2L))
        runCurrent()

        val second = rig.events.indexOfFirst { it is Forwarded && it.key.sessionId == 2L }
        assertEquals(1_000L, rig.eventTimes[second])
    }

    @Test fun e4_offerOutcomesQueueFullStaleAndReplaced() = runTest {
        val rig = EngineRig(this, config = RelayConfig(maxPending = 1))
        started(rig)

        rig.scanner.emit(packet(sessionId = 1L, seq = 10))
        rig.scanner.emit(packet(sessionId = 2L, seq = 10))
        rig.scanner.emit(packet(sessionId = 1L, seq = 9))
        rig.scanner.emit(packet(sessionId = 1L, seq = 11))
        runCurrent()

        assertEquals(
            listOf(
                Forwarded(RelayKey(1L, 10, 0), 0, 5, -60),
                Dropped(DropReason.QUEUE_FULL, RelayKey(2L, 10, 0), 0, 5, -60),
                Dropped(DropReason.STALE, RelayKey(1L, 9, 0), 0, 5, -60),
                Forwarded(RelayKey(1L, 11, 0), 0, 5, -60),
                Replaced(sessionId = 1L, segIdx = 0, oldSeq = 10, newSeq = 11),
            ),
            rig.events,
        )
        advance(20_000)
        assertEquals(listOf(CycleStarted(RelayKey(1L, 11, 0), hop = 1, ttl = 4)), rig.of<CycleStarted>())
        assertEquals(3, rig.advertiser.starts.size)
    }

    @Test fun e5_throwingListenerAndSecondRunDoNotBreakTheEngine() = runTest {
        val rig = EngineRig(this, listener = { throw IllegalStateException("log bozuk") })
        val job = started(rig)
        rig.scanner.emit(packet())
        advance(20_000)
        assertEquals(3, rig.advertiser.starts.size)
        assertTrue(job.isActive)

        try {
            rig.engine.run()
            fail("ikinci run() IllegalStateException atmalıydı")
        } catch (_: IllegalStateException) {
            // beklenen
        }
    }

    @Test fun e6_txPowerLevelEqualsTheVictimBroadcaster() {
        assertEquals(BleSosBroadcaster.TX_POWER_HIGH_DBM, RelayEngine.TX_POWER_LEVEL)
    }

    @Test fun e7_refusedScanStartsBackOffAndTheThirdIsFatal() = runTest {
        val rig = EngineRig(this)
        rig.scanner.startResults.addAll(listOf(false, false, false))
        started(rig)
        advance(35_000)

        val code = RelayEngine.SCAN_START_FAILED_CODE
        assertEquals(
            listOf(ScannerFailed(code, false), ScannerFailed(code, false), ScannerFailed(code, true)),
            rig.of<ScannerFailed>(),
        )
        assertEquals(listOf(0L, 5_000L, 15_000L), rig.events.indices.filter { rig.events[it] is ScannerFailed }.map { rig.eventTimes[it] })
        assertEquals(4, rig.scanner.starts)
        assertTrue(rig.scanner.scanning)
    }

    @Test fun e8_twoSessionsAtTimeZeroGiveSixNonOverlappingStartsInFifoOrder() = runTest {
        val rig = EngineRig(this)
        started(rig)
        rig.scanner.emit(packet(sessionId = 1L))
        rig.scanner.emit(packet(sessionId = 2L))
        advance(20_000)

        assertEquals(6, rig.advertiser.starts.size)
        // Tek yuva: her start'tan önce bir önceki kuşak durdurulmuştur.
        val radioCalls = rig.advertiser.calls.filter { it.startsWith("start:") || it.startsWith("stop:") }
        assertEquals(List(6) { listOf("start", "stop") }.flatten(), radioCalls.map { it.substringBefore(':') })
        val times = rig.advertiser.startTimes.map { it.second }
        val stops = rig.advertiser.stopTimes.map { it.second }
        for (i in 1 until times.size) assertTrue("start $i", times[i] >= stops[i - 1])
        // FIFO: 1. oturumun ilk yayını önce; eşit planlanan anlarda kabul sırası korunur.
        assertEquals(listOf(1L, 2L, 1L, 2L, 1L, 2L), rig.advertiser.starts.map { sessionOf(it.data) })
    }

    @Test fun e9_eventsCarryTheRelayLogFieldsAndNeverBodyBytes() = runTest {
        val rig = EngineRig(this)
        started(rig)
        rig.scanner.emit(packet(ttl = 5, hop = 0), rssi = -77)
        advance(20_000)

        val key = RelayKey(0xA1B2C3D4L, 0x1234, 0)
        assertEquals(listOf(Forwarded(key, hop = 0, ttl = 5, rssi = -77)), rig.of<Forwarded>())
        assertEquals(listOf(CycleStarted(key, hop = 1, ttl = 4)), rig.of<CycleStarted>())
        assertEquals(listOf(1, 2, 3), rig.of<Transmitted>().map { it.attempt })
        assertTrue(rig.of<Transmitted>().all { it.onAir })
        assertEquals(rig.advertiser.starts.map { it.gen }, rig.of<Transmitted>().map { it.generation })
        // cycle, ilk tx'ten önce gelir.
        assertTrue(rig.events.indexOfFirst { it is CycleStarted } < rig.events.indexOfFirst { it is Transmitted })

        // Hiçbir olay türü bayt dizisi taşımaz (NFR-SEC-07).
        val eventTypes = RelayEngineEvent::class.java.declaredClasses.filter { RelayEngineEvent::class.java.isAssignableFrom(it) }
        assertEquals(8, eventTypes.size)
        for (type in eventTypes) {
            assertTrue(type.simpleName, type.declaredFields.none { it.type == ByteArray::class.java })
        }
    }

    @Test fun e10_hopFilterSeamRunsBeforeDedup() = runTest {
        val rig = EngineRig(this, relayAccepts = { it == 1 })
        started(rig)

        rig.scanner.emit(packet(ttl = 5, hop = 0, sessionId = 1L))
        rig.scanner.emit(packet(ttl = 4, hop = 1, sessionId = 2L))
        rig.scanner.emit(packet(ttl = 3, hop = 2, sessionId = 3L))
        runCurrent()
        assertEquals(listOf(2L), rig.of<Forwarded>().map { it.key.sessionId })
        assertEquals(
            listOf(
                // OSP-108 (S6-9): deney süzgecinin nedeni artık DropReason.EXP_FILTER.
                Dropped(DropReason.EXP_FILTER, RelayKey(1L, 0x1234, 0), 0, 5, -60),
                Dropped(DropReason.EXP_FILTER, RelayKey(3L, 0x1234, 0), 2, 3, -60),
            ),
            rig.of<Dropped>(),
        )

        // Süzülen örnek dedup'a yazılmadı: aynı anahtar kabul edilen hop'la gelince iletilir.
        rig.scanner.emit(packet(ttl = 4, hop = 1, sessionId = 1L))
        runCurrent()
        assertEquals(listOf(2L, 1L), rig.of<Forwarded>().map { it.key.sessionId })
        assertTrue(rig.of<Duplicate>().isEmpty())
    }

    /**
     * OSP-108 T-9.5 (aktarıcı yarısı, AC-S6-9.3): relayAcceptHop [1]; hop 0, 1, 2 çerçeveleri → yalnızca hop 1
     * iletilir (3 yayın), diğerleri Dropped(EXP_FILTER) ve hiç yayın üretmez.
     */
    @Test fun t9_5_relayHopFilterForwardsOnlyTheConfiguredHop() = runTest {
        val accepted = setOf(1)
        val rig = EngineRig(this, relayAccepts = { it in accepted })
        started(rig)

        for (hop in 0..2) rig.scanner.emit(packet(ttl = 5 - hop, hop = hop, sessionId = 10L + hop))
        advance(20_000)

        assertEquals(listOf(11L), rig.of<Forwarded>().map { it.key.sessionId })
        assertEquals(listOf(DropReason.EXP_FILTER, DropReason.EXP_FILTER), rig.of<Dropped>().map { it.why })
        assertEquals(listOf(0, 2), rig.of<Dropped>().map { it.hop })
        assertEquals(3, rig.advertiser.starts.size)
        assertTrue(rig.advertiser.starts.all { sessionOf(it.data) == 11L })
    }

    // --- Review bulguları (OSP-102 bağımsız inceleme) ---

    @Test fun reviewR6_frameWhoseHandlingThrowsStillGivesExactlyOneRxEvent() = runTest {
        var calls = 0
        val rig = EngineRig(this, relayAccepts = { calls++; if (calls == 1) error("kanca bozuk") else true })
        val job = started(rig)

        rig.scanner.emit(packet(sessionId = 1L), rssi = -66)
        rig.scanner.emit(packet(sessionId = 2L))
        advance(20_000)

        assertEquals(2L, rig.engine.processedFrames)
        assertEquals(
            listOf(Dropped(null, null, null, null, -66, local = LocalDropReason.INTERNAL_ERROR)),
            rig.of<Dropped>(),
        )
        assertEquals(listOf(2L), rig.of<Forwarded>().map { it.key.sessionId })
        assertEquals(rig.engine.processedFrames, (rig.of<Forwarded>().size + rig.of<Duplicate>().size + rig.of<Dropped>().size).toLong())
        assertTrue(job.isActive)
    }
}
