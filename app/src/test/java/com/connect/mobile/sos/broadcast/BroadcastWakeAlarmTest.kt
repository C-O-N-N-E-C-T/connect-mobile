package com.connect.mobile.sos.broadcast

import com.connect.mobile.sos.SosEvent
import com.connect.mobile.sos.SosState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * OSP-88 Q3 takibi (kullanıcı, 2026-12-07; tasarım §12.5): kalp atışı ve evre zamanlayıcılarının en erkeni için
 * allow-while-idle alarmı. Derin Doze'u [JumpClock.jump] taklit eder (saat ilerler, `delay` sayacı ilerlemez);
 * alarm sahtesi yalnızca [FakeBroadcastWakeAlarm.fire] ile çalar.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BroadcastWakeAlarmTest {
    private val hb = BleSosBroadcaster.HEARTBEAT_MS
    private val tenMin = IntervalPolicy.FIRST_PHASE_MS
    private val tick = BleSosBroadcaster.TICK_MS

    /** JumpClock tabanı: sanal zaman 0'da elapsedRealtime. */
    private val el0 = 3_600_000L

    private fun TestScope.advance(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    private fun TestScope.started(rig: BRig = BRig(this), complete: Boolean = true): BRig {
        rig.broadcaster.start(rig.active)
        runCurrent()
        if (complete) {
            rig.radio.completeStart()
            runCurrent()
        }
        return rig
    }

    /** CPU [ms] uyudu: elapsedRealtime ilerledi, sayaç ilerlemedi; sonra alarm teslim edilir. */
    private fun TestScope.sleepThenAlarm(rig: BRig, ms: Long) {
        rig.clock.jump += ms
        runCurrent()
        rig.alarm.fire()
        runCurrent()
    }

    private fun BRig.assertBounded() {
        assertTrue("timeouts=${wake.timeouts}", wake.timeouts.all { it in 1..BroadcastWakeLock.MAX_TIMEOUT_MS })
        assertTrue("longest=${wake.longestHoldMs}", wake.longestHoldMs <= BroadcastWakeLock.MAX_TIMEOUT_MS)
    }

    // ---- kurma ------------------------------------------------------------------------------------

    @Test fun scheduledAtSessionStartForTheHeartbeatWhenItIsEarlierThanThePhase() = runTest {
        val rig = started(complete = false)
        assertEquals(el0 + hb, rig.alarm.pending)
        assertEquals(listOf(el0 + hb), rig.alarm.schedules)
    }

    @Test fun scheduledForThePhaseWhenItIsEarlierThanTheHeartbeat() = runTest {
        // SOS 8 dk önce başladı (geri yükleme): evre 2 dk sonra, kalp atışı 5 dk sonra.
        val rig = BRig(this, wall = BRig.DEFAULT_ACTIVE.startedAtEpochMs + 480_000L)
        started(rig)
        assertEquals(el0 + 120_000L, rig.alarm.pending)
    }

    @Test fun noPhaseTimerAfterTenMinutesMeansTheHeartbeatOnly() = runTest {
        val rig = BRig(this, wall = BRig.DEFAULT_ACTIVE.startedAtEpochMs + 720_000L)
        started(rig)
        assertEquals(el0 + hb, rig.alarm.pending)
    }

    @Test fun degradedHeartbeatIsStillScheduled() = runTest {
        val rig = BRig(this)
        rig.inputs.fail = true
        started(rig)
        assertEquals(el0 + BleSosBroadcaster.DEGRADED_HEARTBEAT_MS, rig.alarm.pending)
    }

    @Test fun rescheduledAfterEachHeartbeatAndThePhaseChange() = runTest {
        val rig = started()
        rig.controller.echoHeartbeat = false
        advance(hb)
        // Kalp atışı ateşleme anından 5 dk sonraya (10. dk) yeniden kuruldu; evre de 10. dakikada.
        assertEquals(el0 + tenMin, rig.alarm.pending)
        advance(hb)
        assertEquals(2, rig.controller.count(SosEvent.Heartbeat))
        assertEquals(1, rig.radio.calls.count { it == "enable:1:false" })
        // Evre zamanlayıcısı bitti; yalnızca kalp atışı kaldı.
        assertEquals(el0 + 3 * hb, rig.alarm.pending)
    }

    @Test fun updateReschedulesOnlyWhenTheDueTimeChanges() = runTest {
        val rig = started()
        val n = rig.alarm.schedules.size
        // Profil değişimi: seq + 1 → kalp atışı yeniden kurulur (yeni vade).
        advance(60_000L)
        rig.controller.active = rig.active.copy(seq = 1)
        rig.broadcaster.update(rig.controller.active)
        runCurrent()
        assertEquals(n + 1, rig.alarm.schedules.size)
        assertEquals(el0 + 60_000L + hb, rig.alarm.pending)
        // Veri geri çağrısı vadeyi değiştirmez: Android yeniden çağrılmaz.
        rig.radio.completeData()
        runCurrent()
        assertEquals(n + 1, rig.alarm.schedules.size)
    }

    @Test fun notUsedForTheRetryLadderOrTheOpWatchdog() = runTest {
        val rig = BRig(this)
        rig.radio.startFailures += BleFailure.Status(BleStatus.TOO_MANY_ADVERTISERS)
        started(rig, complete = false)
        // Yeniden deneme 5 sn sonra kurulu; alarm yine kalp atışında.
        assertEquals(el0 + hb, rig.alarm.pending)
        advance(RetryPolicy.LADDER_MS[0])
        // İkinci deneme Starting'de: işlem bekçisi (5 sn) kurulu; alarm değişmedi.
        assertEquals(2, rig.radio.starts.size)
        assertEquals(el0 + hb, rig.alarm.pending)
        assertTrue(rig.alarm.schedules.all { it == el0 + hb })
    }

    // ---- AlarmWake ---------------------------------------------------------------------------------

    @Test fun alarmFiresTheDueHeartbeatWhileTheTickerSleepsAndNotAgainWhenItCatchesUp() = runTest {
        val rig = started()
        advance(hb - tick)
        sleepThenAlarm(rig, tick + 74_000L)
        assertEquals(1, rig.controller.count(SosEvent.Heartbeat))
        assertTrue(rig.logs.toString(), rig.logs.contains("sos broadcast alarm wake late=74000ms"))
        rig.radio.completeData()
        runCurrent()
        assertEquals(
            "update sid=${rig.active.sessionId} seq=1 ph=LOW_LATENCY bat=80 air=true hb=true late=74000",
            rig.log.named("update").single(),
        )
        // Sayaç yetişir: eski iş iptal edildi, belirteç geçersiz; ikinci Heartbeat yok.
        advance(2 * tick)
        assertEquals(1, rig.controller.count(SosEvent.Heartbeat))
        // Sonraki kalp atışı ateşleme anından 5 dk sonra (11:14); alarm yeniden kuruldu, ama evre (10. dk) daha erken.
        assertEquals(el0 + tenMin, rig.alarm.pending)
        assertTrue(rig.alarm.schedules.last() < el0 + hb + 74_000L + hb)
    }

    @Test fun tickerFirstThenALateAlarmDeliveryDoesNotFireTwice() = runTest {
        val rig = started()
        rig.controller.echoHeartbeat = false
        advance(hb)
        assertEquals(1, rig.controller.count(SosEvent.Heartbeat))
        // Sayaç önce ateşledi (TimerFired işlendi); eski alarmın geç gelen onReceive'i hiçbir şeyi ateşlemez.
        rig.alarm.fireStale()
        runCurrent()
        assertEquals(1, rig.controller.count(SosEvent.Heartbeat))
        assertEquals(el0 + 2 * hb, rig.alarm.pending)
    }

    @Test fun timerFiredAlreadyQueuedWhenTheAlarmIsHandledFiresOnce() = runTest {
        val rig = started()
        rig.controller.echoHeartbeat = false
        // Sayaç tam vadede uyanır ve TimerFired'ı kuyruğa koyar; aynı anda alarm da çalar.
        advanceTimeBy(hb)
        rig.alarm.fire()
        runCurrent()
        assertEquals(1, rig.controller.count(SosEvent.Heartbeat))
        advance(tick)
        assertEquals(1, rig.controller.count(SosEvent.Heartbeat))
    }

    @Test fun alarmFiresHeartbeatAndPhaseOnceEachWhenBothAreDue() = runTest {
        val rig = started()
        rig.controller.echoHeartbeat = false
        advance(hb)
        rig.broadcaster.heartbeatUpdate(rig.controller.active)
        runCurrent()
        assertEquals(el0 + tenMin, rig.alarm.pending)
        // Derin Doze: 10. dakika 41 sn geçti, sayaç uyumadı.
        sleepThenAlarm(rig, hb + 41_000L)
        assertEquals(2, rig.controller.count(SosEvent.Heartbeat))
        assertEquals(1, rig.radio.calls.count { it.endsWith(":false") && it.startsWith("enable") })
        advance(2 * tick)
        assertEquals(2, rig.controller.count(SosEvent.Heartbeat))
        assertEquals(1, rig.radio.calls.count { it.endsWith(":false") && it.startsWith("enable") })
    }

    @Test fun afterThePhaseFiresTheAlarmFollowsTheHeartbeatAndAnExtraWakeDoesNothing() = runTest {
        val rig = BRig(this, wall = BRig.DEFAULT_ACTIVE.startedAtEpochMs + 480_000L)
        started(rig)
        rig.controller.echoHeartbeat = false
        sleepThenAlarm(rig, 125_000L)
        assertEquals(listOf("enable:1:false"), rig.radio.calls.filter { it.startsWith("enable") })
        rig.radio.completeEnabled(false)
        runCurrent()
        rig.radio.completeParams()
        runCurrent()
        rig.radio.completeEnabled(true)
        runCurrent()
        assertEquals(el0 + hb, rig.alarm.pending)
        val calls = rig.radio.calls.size
        rig.alarm.fireStale()
        runCurrent()
        assertEquals(calls, rig.radio.calls.size)
        assertEquals(0, rig.controller.count(SosEvent.Heartbeat))
        assertEquals(el0 + hb, rig.alarm.pending)
    }

    @Test fun alarmAlsoFlushesADueRetry() = runTest {
        val rig = BRig(this)
        rig.radio.startFailures += BleFailure.Status(BleStatus.TOO_MANY_ADVERTISERS)
        started(rig, complete = false)
        // Merdivenin 5 sn'si uykuda geçti; kalp atışı alarmı erken bir uyanışla gelmez ama başka bir AlarmWake
        // (ör. geç teslim) vadesi gelen yeniden denemeyi de ateşler.
        rig.clock.jump += RetryPolicy.LADDER_MS[0]
        rig.alarm.fireStale()
        runCurrent()
        assertEquals(2, rig.radio.starts.size)
        advance(tick)
        assertEquals(2, rig.radio.starts.size)
    }

    // ---- iptal --------------------------------------------------------------------------------------

    @Test fun cancelledOnStopAndNoAlarmLeftAfterwards() = runTest {
        val rig = started()
        rig.broadcaster.stop()
        runCurrent()
        assertNull(rig.alarm.pending)
        assertEquals(1, rig.alarm.cancels)
        val n = rig.alarm.schedules.size
        rig.radio.completeStopped()
        runCurrent()
        advance(3 * hb)
        assertNull(rig.alarm.pending)
        assertEquals(n, rig.alarm.schedules.size)
        // İptalle yarışan teslim: oturum yok, hiçbir şey olmaz, kilit bırakılır.
        rig.alarm.fireStale()
        runCurrent()
        assertFalse(rig.wake.held)
        assertEquals(0, rig.controller.count(SosEvent.Heartbeat))
        assertNull(rig.alarm.pending)
    }

    @Test fun supersedingStartCancelsTheOldAlarmAndSchedulesOnlyTheNewSession() = runTest {
        val rig = started()
        advance(60_000L)
        val next = SosState.SosActive(sessionId = 0x1234L, seq = 0, startedAtEpochMs = rig.active.startedAtEpochMs + 60_000L)
        rig.wall = next.startedAtEpochMs
        rig.broadcaster.start(next)
        runCurrent()
        assertEquals(1, rig.alarm.cancels)
        assertEquals(el0 + 60_000L + hb, rig.alarm.pending)
    }

    @Test fun aSecondStopWithoutASessionDoesNotCancelAgain() = runTest {
        val rig = started()
        rig.broadcaster.stop()
        runCurrent()
        rig.broadcaster.stop()
        runCurrent()
        // İkinci stop (oturum yok) alarmı yeniden iptal etmez.
        assertEquals(1, rig.alarm.cancels)
    }

    // ---- WakeLock ------------------------------------------------------------------------------------

    @Test fun lockTakenOnDeliveryAndReleasedWhenNothingIsDue() = runTest {
        val rig = started()
        assertFalse(rig.wake.held)
        rig.alarm.fire()
        // onReceive kilidi hemen alır (aktör henüz çalışmadı).
        assertTrue(rig.wake.held)
        runCurrent()
        assertFalse(rig.wake.held)
        assertEquals(0, rig.wake.releasesAfterExpiry)
        rig.assertBounded()
    }

    @Test fun lockHeldThroughTheAlarmHeartbeatRoundTripAndReleasedAfterItsOp() = runTest {
        val rig = started()
        rig.controller.echoHeartbeat = false
        sleepThenAlarm(rig, hb + 30_000L)
        assertEquals(1, rig.controller.count(SosEvent.Heartbeat))
        // F1: #4'ün yanıtı beklenirken kilit sürer.
        assertTrue(rig.wake.held)
        rig.controller.active = rig.active.copy(seq = 1)
        rig.broadcaster.heartbeatUpdate(rig.controller.active)
        runCurrent()
        assertTrue(rig.wake.held)
        rig.radio.completeData()
        runCurrent()
        assertFalse(rig.wake.held)
        rig.assertBounded()
    }

    @Test fun anOpEndingBeforeTheAlarmIsHandledDoesNotDropTheAlarmLock() = runTest {
        val rig = started(complete = false)
        assertTrue(rig.wake.held)
        val releases = rig.wake.releases
        // Started geri çağrısı kuyrukta; alarm onReceive'i ondan sonra kilidi alır ve AlarmWake'i kuyruğa koyar.
        rig.radio.completeStart()
        rig.alarm.fire()
        runCurrent()
        // Started işlemi bitirdi ama AlarmWake beklediği için kilit bırakılmadı; tek bırakma AlarmWake'ten sonra.
        assertEquals(releases + 1, rig.wake.releases)
        assertFalse(rig.wake.held)
        rig.assertBounded()
    }

    @Test fun alarmPortFailuresNeverStopBroadcasting() = runTest {
        val rig = BRig(this, attach = false)
        val throwing = object : BroadcastWakeAlarm {
            override fun schedule(atElapsedMs: Long, onWake: () -> Unit) = throw SecurityException("alarm limit")
            override fun cancel() = throw IllegalStateException("no alarm manager")
        }
        val b = BleSosBroadcaster(
            scope = backgroundScope,
            radio = rig.radio,
            btState = rig.bt,
            battery = rig.battery,
            inputs = rig.inputs,
            broadcastLog = rig.log,
            clock = rig.clock,
            wallClock = { rig.wall },
            log = com.connect.mobile.util.AppLogger { rig.logs += it },
            wakeLock = rig.wake,
            wakeAlarm = throwing,
        )
        val events = mutableListOf<SosEvent>()
        b.attach { events += it }
        b.start(rig.active)
        runCurrent()
        rig.radio.completeStart()
        runCurrent()
        assertEquals(listOf<SosEvent>(SosEvent.AdvertisingStarted), events)
        advance(hb)
        assertEquals(1, events.count { it == SosEvent.Heartbeat })
        b.stop()
        runCurrent()
        assertTrue(rig.logs.any { it.startsWith("sos broadcast alarm schedule failed") })
        assertTrue(rig.logs.any { it.startsWith("sos broadcast alarm cancel failed") })
    }
}
