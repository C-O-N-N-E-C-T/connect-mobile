package com.connect.mobile.relay

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * OSP-102 (S6-3): RelayRunner, sanal zamanda. R1–R5 tasarım §7.2; servis kapsamı yerine `backgroundScope`.
 * Yayıncı ve tarayıcı sahteleri bütün motorlarda ortaktır (üretimdeki tek aktarıcı örnekleri gibi).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RelayRunnerTest {

    private fun packet(sessionId: Long = 0xA1B2C3D4L) = distinctivePacket(sessionId = sessionId).bytes()

    private fun TestScope.advance(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    /** want + attach + taramanın açılması. */
    private fun TestScope.startRun(rig: RunnerRig) {
        rig.runner.want()
        assertTrue(rig.runner.attach(backgroundScope))
        runCurrent()
    }

    @Test fun r1_attachWithoutWantMakesNoEngine() = runTest {
        val rig = RunnerRig(this)

        assertFalse(rig.runner.attach(backgroundScope))

        assertEquals(0, rig.enginesMade)
        assertFalse(rig.runner.running.value)
    }

    @Test fun r2_wantThenAttachRunsOneEngine() = runTest {
        val rig = RunnerRig(this)
        startRun(rig)

        assertTrue(rig.runner.running.value)
        assertTrue(rig.runner.isWanted())
        assertEquals(1, rig.scanner.starts)
        // Tekrarlanan onStartCommand: aynı motor sürer.
        assertTrue(rig.runner.attach(backgroundScope))
        runCurrent()
        assertEquals(1, rig.enginesMade)
        assertEquals(1, rig.scanner.starts)
    }

    @Test fun r3_stopReturnsOnlyAfterAdvertiserAndScannerWereStopped() = runTest {
        val rig = RunnerRig(this, stopCallsBack = true)
        startRun(rig)
        rig.scanner.emit(packet())
        advance(1_000) // 1. yayın penceresinde
        val gen = rig.advertiser.lastGen

        rig.runner.stop()

        assertEquals(listOf(gen), rig.advertiser.stops)
        assertEquals(1, rig.scanner.stops)
        assertFalse(rig.scanner.scanning)
        assertFalse(rig.runner.running.value)
        assertFalse(rig.runner.isWanted())
        // Sonraki yapışkan yeniden başlatma / geç onStartCommand motoru yeniden başlatmaz.
        assertFalse(rig.runner.attach(backgroundScope))
        assertEquals(1, rig.enginesMade)
    }

    @Test fun r4_stopWaitsAtMostTwoSecondsForOnStopped() = runTest {
        val confirmed = RunnerRig(this, stopCallsBack = true)
        startRun(confirmed)
        confirmed.scanner.emit(packet())
        advance(1_000)
        val t0 = currentTime
        confirmed.runner.stop()
        assertEquals("onStopped hemen geldi", t0, currentTime)

        val silent = RunnerRig(this, stopCallsBack = false)
        startRun(silent)
        silent.scanner.emit(packet())
        advance(1_000)
        val t1 = currentTime
        silent.runner.stop()
        assertEquals("onStopped hiç gelmedi", t1 + RelayRunner.STOP_CONFIRM_MS, currentTime)
    }

    @Test fun r5_generationsKeepIncreasingAcrossRuns() = runTest {
        val rig = RunnerRig(this)
        startRun(rig)
        rig.scanner.emit(packet(sessionId = 1L))
        advance(20_000)
        rig.runner.stop()
        val firstRun = rig.advertiser.starts.map { it.gen }

        startRun(rig)
        rig.scanner.emit(packet(sessionId = 1L)) // yeni motor, yeni dedup: aynı örnek yeniden iletilir
        advance(20_000)
        rig.runner.stop()

        assertEquals(2, rig.enginesMade)
        val gens = rig.advertiser.starts.map { it.gen }
        assertEquals(6, gens.size)
        assertEquals(listOf(1, 2, 3), firstRun)
        assertEquals((1..6).toList(), gens)
    }

    @Test fun r6_engineEventsReachTheEventsFlow() = runTest {
        val rig = RunnerRig(this)
        val seen = mutableListOf<RelayEngineEvent>()
        backgroundScope.launch { rig.runner.events.collect { seen += it } }
        runCurrent()
        startRun(rig)

        rig.scanner.emit(packet())
        runCurrent()

        assertTrue(seen.first() is RelayEngineEvent.Forwarded)
    }

    @Test fun r7_stopAfterDetachStillJoinsAndWaits() = runTest {
        val rig = RunnerRig(this, stopCallsBack = false)
        startRun(rig)
        rig.scanner.emit(packet())
        advance(1_000)

        rig.runner.detach() // servis onDestroy: iptal, bekleme yok
        assertFalse(rig.runner.isWanted())
        val t0 = currentTime
        rig.runner.stop()

        assertEquals(listOf(rig.advertiser.lastGen), rig.advertiser.stops)
        assertFalse(rig.runner.running.value)
        assertEquals(t0 + RelayRunner.STOP_CONFIRM_MS, currentTime)
    }

    // --- Review R4 ---

    @Test fun reviewR4_newEngineWaitsForTheCancelledOneAndStopWaitsForBoth() = runTest {
        val rig = RunnerRig(this, stopCallsBack = true)
        val manual = ManualDispatcher()
        val oldScope = CoroutineScope(SupervisorJob() + manual)
        rig.runner.want()
        assertTrue(rig.runner.attach(oldScope))
        manual.drain()
        assertEquals(1, rig.scanner.starts)

        rig.runner.detach() // eski motor iptal edildi ama finally'si henüz çalışmadı (kuyrukta)
        assertEquals(0, rig.scanner.stops)
        rig.runner.want()
        assertTrue(rig.runner.attach(backgroundScope))
        runCurrent()
        assertEquals("yeni motor eskisi bitmeden başladı", 1, rig.scanner.starts)

        val stopping = launch { rig.runner.stop() }
        runCurrent()
        assertFalse("stop() bitmemiş eski motoru beklemedi", stopping.isCompleted)

        manual.drain()
        runCurrent()
        assertTrue(stopping.isCompleted)
        assertEquals(1, rig.scanner.stops)
        assertFalse(rig.runner.running.value)
        oldScope.cancel()
    }

    // --- OSP-103: çalıştırma kimliği, kullanılan ayar ve eşzamanlı olay kancası ---

    @Test fun activeRunCarriesTheConfigTheEngineReallyUses() = runTest {
        var config = RelayConfig(hopLimit = 3)
        val rig = RunnerRig(this, config = { config })
        assertEquals(null, rig.runner.activeRun.value)

        startRun(rig)
        config = RelayConfig(hopLimit = 4) // dosya çalışırken değişti: süren motoru etkilemez
        assertEquals(ActiveRun(1, RelayConfig(hopLimit = 3)), rig.runner.activeRun.value)
        rig.runner.stop()
        assertEquals(null, rig.runner.activeRun.value)

        startRun(rig)
        assertEquals(ActiveRun(2, RelayConfig(hopLimit = 4)), rig.runner.activeRun.value)
    }

    @Test fun everyEventIsDeliveredWithItsRunIdBeforeStopReturns() = runTest {
        val seen = mutableListOf<Pair<Int, RelayEngineEvent>>()
        val rig = RunnerRig(this, onEvent = { id, e -> seen += id to e })
        startRun(rig)
        // events akışının 256'lık tamponundan çok daha fazla olay; toplayıcı yok.
        repeat(1_000) {
            rig.scanner.emit(packet())
            runCurrent()
        }
        rig.runner.stop()
        val atStop = seen.size
        runCurrent()
        assertEquals(atStop, seen.size)
        assertEquals(999, seen.count { it.second is RelayEngineEvent.Duplicate })
        assertEquals(setOf(1), seen.map { it.first }.toSet())

        startRun(rig)
        rig.scanner.emit(packet())
        runCurrent()
        assertEquals(2, seen.last().first)
    }
}
