package com.connect.mobile.sos.broadcast

import com.connect.mobile.readiness.RadioState
import com.connect.mobile.sos.AdvertisingError
import com.connect.mobile.sos.SosDefaults
import com.connect.mobile.sos.SosEvent
import com.connect.mobile.sos.SosState
import com.connect.mobile.sos.TriggerSource
import com.connect.mobile.sos.standby.Calls
import com.connect.mobile.sos.standby.FakeAlert
import com.connect.mobile.sos.standby.FakeHealthAlerts
import com.connect.mobile.sos.standby.FakeHost
import com.connect.mobile.sos.standby.FakeScheduler
import com.connect.mobile.sos.standby.FakeSosStateStore
import com.connect.mobile.sos.standby.FakeWakeLock
import com.connect.mobile.sos.standby.HostStart
import com.connect.mobile.sos.standby.StandbySosController
import com.connect.mobile.util.AppLogger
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
import java.util.Random

/**
 * OSP-88 review R11.4: GERÇEK [StandbySosController] (SosReducer dahil) GERÇEK [BleSosBroadcaster]'a
 * StandbyModule'deki gibi bağlıdır (havuzsuz kur → denetleyici → attach); yalnızca Android kapıları sahtedir.
 * Kalp atışı yankısı (D9), Q2 (c), R9 ve R1 (a)+(b) kilit devri iki yarı ayrı ayrı değil, birlikte kanıtlanır.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ControllerBroadcasterIntegrationTest {
    private val d = SosDefaults.COUNTDOWN_DEFAULT_MS
    private val hb = BleSosBroadcaster.HEARTBEAT_MS

    private class Wired(scope: TestScope) {
        val calls = Calls()
        val logs = mutableListOf<String>()
        val clock = JumpClock(scope.testScheduler)
        val wall = 1_764_400_000_000L
        val radio = FakeBleAdvertiser()
        val bt = FakeBtState()
        val bLog = RecordingBroadcastLog()
        val bWake = FakeBroadcastWakeLock { scope.testScheduler.currentTime }
        val countdownWake = FakeWakeLock(calls)
        val host = FakeHost(calls)
        val store = FakeSosStateStore(null, calls)
        val log = AppLogger { logs += it }
        val broadcaster = BleSosBroadcaster(
            scope = scope.backgroundScope,
            radio = radio,
            btState = bt,
            battery = FakeBattery(80),
            inputs = FakeInputs(),
            broadcastLog = bLog,
            clock = clock,
            wallClock = { wall },
            log = log,
            wakeLock = bWake,
        )
        val controller = StandbySosController(
            scope = scope.backgroundScope,
            store = store,
            clock = clock,
            wallClock = { wall },
            settings = { SosDefaults.COUNTDOWN_DEFAULT_MS },
            host = host,
            wakeLock = countdownWake,
            alert = FakeAlert(calls),
            broadcaster = broadcaster,
            selfCheck = FakeScheduler(calls),
            log = log,
            random = Random(1),
            healthAlerts = FakeHealthAlerts(calls),
        )

        init {
            broadcaster.attach(controller::send)
        }

        val active: SosState.SosActive get() = controller.state.value as SosState.SosActive

        /** Herhangi bir kilit tutuluyor mu (R1: süre dolduktan yayına kadar boşluk olmamalı). */
        val anyLockHeld: Boolean get() = countdownWake.held || bWake.held
    }

    private fun TestScope.send(sys: Wired, e: SosEvent) {
        sys.controller.send(e)
        runCurrent()
    }

    private fun TestScope.advance(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    /** Ekran kilitliyken cevapsız geri sayım: süre dolar → yayın, kilitler arasında boşluk olmadan. */
    @Test fun countdownExpiryGoesOnAirWithoutAGapBetweenWakeLocks() = runTest {
        val sys = Wired(this)
        runCurrent()
        send(sys, SosEvent.StartStandby)
        send(sys, SosEvent.Trigger(TriggerSource.SHAKE))
        assertTrue(sys.countdownWake.held)
        advance(d)
        assertTrue(sys.controller.state.value is SosState.SosActive)
        // Denetleyici turu bitti, yayıncı startAdvertisingSet'i çağırdı: iki kilit de tutuluyor.
        assertEquals(1, sys.radio.starts.size)
        assertTrue(sys.countdownWake.held)
        assertTrue(sys.bWake.held)
        sys.radio.completeStart()
        runCurrent()
        // Yayında: AdvertisingStarted denetleyiciye ulaştı, iki kilit de bırakıldı (SosActive'de kilit yok, D18).
        assertNull(sys.active.advertisingError)
        assertFalse(sys.anyLockHeld)
        assertEquals(sys.active.sessionId, sys.bLog.named("on_air").single().substringAfter("sid=").substringBefore(" ").toLong())
        assertTrue(sys.logs.any { it.startsWith("AC01 expire=") })
        assertTrue(sys.logs.any { it.startsWith("AC01 broadcaster.start=") })
        assertTrue(sys.logs.any { it.startsWith("AC01 onair=") })
    }

    @Test fun countdownLockIsReleasedOnFailureToo() = runTest {
        val sys = Wired(this)
        sys.bt.state = RadioState.OFF
        runCurrent()
        send(sys, SosEvent.StartStandby)
        send(sys, SosEvent.Trigger(TriggerSource.SHAKE))
        advance(d)
        assertEquals(AdvertisingError.BLUETOOTH_OFF, sys.active.advertisingError)
        assertFalse(sys.anyLockHeld)
    }

    /** D9: kalp atışı #9'dan gelir, seq'i #4 artırır ve kaydeder, yeni seq aynı sette yerinde yayınlanır. */
    @Test fun heartbeatRoundTripIncrementsPersistsAndUpdatesInPlace() = runTest {
        val sys = Wired(this)
        runCurrent()
        send(sys, SosEvent.ManualSos)
        sys.radio.completeStart()
        runCurrent()
        val gen = sys.radio.lastGen
        advance(hb)
        assertEquals(1, sys.active.seq)
        assertEquals(1, sys.store.writes.last().seq)
        assertEquals(gen, sys.radio.dataSets.single().first)
        sys.radio.completeData()
        runCurrent()
        assertEquals(
            "update sid=${sys.active.sessionId} seq=1 ph=LOW_LATENCY bat=80 air=true hb=true late=0",
            sys.bLog.named("update").single(),
        )
        assertFalse(sys.bWake.held)
        // Profil değişimi kalp atışı sayılmaz (R12).
        send(sys, SosEvent.ProfileChanged)
        sys.radio.completeData()
        runCurrent()
        assertTrue(sys.bLog.named("update").last().endsWith("seq=2 ph=LOW_LATENCY bat=80 air=true hb=false late=null"))
    }

    /** Q2 (c) + R9: servis yokken BT kapanıp açılsa da PERMISSION_MISSING kalır; servis gelince aynı sid/seq. */
    @Test fun hostDownBluetoothToggleThenHostStartsKeepsSessionAndSeq() = runTest {
        val sys = Wired(this)
        sys.host.result = HostStart.NotAllowed("ForegroundServiceStartNotAllowedException")
        runCurrent()
        send(sys, SosEvent.ManualSos)
        assertEquals(AdvertisingError.PERMISSION_MISSING, sys.active.advertisingError)
        sys.radio.completeStart()
        runCurrent()
        assertEquals(AdvertisingError.PERMISSION_MISSING, sys.active.advertisingError)
        sys.bt.emit(RadioState.OFF)
        runCurrent()
        assertEquals(AdvertisingError.PERMISSION_MISSING, sys.active.advertisingError)
        sys.bt.emit(RadioState.ON)
        runCurrent()
        sys.radio.completeStart()
        runCurrent()
        assertEquals(AdvertisingError.PERMISSION_MISSING, sys.active.advertisingError)
        val before = sys.active
        val starts = sys.radio.starts.size
        sys.host.running = true
        sys.controller.onHostStarted()
        runCurrent()
        assertNull(sys.active.advertisingError)
        assertEquals(before.sessionId, sys.active.sessionId)
        assertEquals(before.seq, sys.active.seq)
        // Set zaten yayında: "emin ol" yeni set, yeni oturum ya da yeni `start` kaydı üretmez.
        assertEquals(starts, sys.radio.starts.size)
        assertEquals(1, sys.bLog.named("start").size)
    }

    /** Q2 (c): servis gelince set yoksa önbellekteki baytlarla hemen denenir. */
    @Test fun hostStartWhileOffAirRetriesAtOnceWithSameSessionAndSeq() = runTest {
        val sys = Wired(this)
        sys.host.result = HostStart.NotAllowed("ForegroundServiceStartNotAllowedException")
        sys.radio.startFailures.addLast(BleFailure.PermissionDenied)
        runCurrent()
        send(sys, SosEvent.ManualSos)
        assertEquals(1, sys.radio.starts.size)
        sys.host.running = true
        sys.controller.onHostStarted()
        runCurrent()
        assertEquals(2, sys.radio.starts.size)
        assertTrue(sys.radio.starts[0].data.contentEquals(sys.radio.starts[1].data))
        sys.radio.completeStart()
        runCurrent()
        assertNull(sys.active.advertisingError)
    }

    @Test fun stopSosStopsTheSetAndLogsStopped() = runTest {
        val sys = Wired(this)
        sys.radio.stopCallsBack = true
        runCurrent()
        send(sys, SosEvent.ManualSos)
        sys.radio.completeStart()
        runCurrent()
        val gen = sys.radio.lastGen
        send(sys, SosEvent.StopSos)
        assertEquals(SosState.Off, sys.controller.state.value)
        assertEquals(listOf(gen), sys.radio.stops)
        assertEquals(1, sys.bLog.named("stopped").size)
        assertFalse(sys.bt.isObserving)
        assertFalse(sys.anyLockHeld)
        advance(3 * hb)
        assertEquals(0, sys.radio.dataSets.size)
    }
}
