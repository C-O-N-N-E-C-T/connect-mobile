package com.connect.mobile.sos

import com.connect.mobile.auth.grant.SchedulerMonotonicClock
import com.connect.mobile.protocol.SosProtocol
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** OSP-84 (#1, K4): sahte SOS durum makinesinin geçiş kuralları (sanal zamanla, gerçek bekleme yok). */
@OptIn(ExperimentalCoroutinesApi::class)
class FakeSosControllerTest {
    private val wallNow = 1_764_400_000_000L

    private fun TestScope.controller(random: Random = Random(1)) = FakeSosController(
        scope = backgroundScope,
        monotonicClock = SchedulerMonotonicClock(testScheduler),
        wallClock = { wallNow },
        random = random,
    )

    private fun FakeSosController.active() = state.value as SosState.SosActive

    @Test fun startsOffAndTogglesStandby() = runTest {
        val c = controller()
        assertEquals(SosState.Off, c.state.value)
        c.send(SosEvent.StartStandby)
        assertEquals(SosState.Standby, c.state.value)
        c.send(SosEvent.StopStandby)
        assertEquals(SosState.Off, c.state.value)
    }

    @Test fun triggerIsIgnoredWhenOff() = runTest {
        val c = controller()
        c.send(SosEvent.Trigger(TriggerSource.SHAKE))
        assertEquals(SosState.Off, c.state.value)
    }

    @Test fun triggerStartsCountdownWithMonotonicDeadline() = runTest {
        val clock = SchedulerMonotonicClock(testScheduler)
        val c = controller()
        c.send(SosEvent.StartStandby)
        c.send(SosEvent.Trigger(TriggerSource.NOTIFICATION))
        val s = c.state.value as SosState.Countdown
        assertEquals(TriggerSource.NOTIFICATION, s.source)
        assertEquals(clock.elapsedRealtimeMillis() + SosDefaults.COUNTDOWN_DEFAULT_MS, s.deadlineElapsedMs)
    }

    @Test fun countdownExpiresIntoSosActive() = runTest {
        val c = controller()
        c.send(SosEvent.StartStandby)
        c.send(SosEvent.Trigger(TriggerSource.SHAKE))
        advanceTimeBy(SosDefaults.COUNTDOWN_DEFAULT_MS - 1)
        runCurrent()
        assertTrue(c.state.value is SosState.Countdown)
        advanceTimeBy(1)
        runCurrent()
        val active = c.active()
        assertNotEquals(0L, active.sessionId)
        assertEquals(0, active.seq)
        assertEquals(wallNow, active.startedAtEpochMs)
        assertNull(active.advertisingError)
    }

    @Test fun repeatedTriggerDoesNotResetCountdown() = runTest {
        val c = controller()
        c.send(SosEvent.StartStandby)
        c.send(SosEvent.Trigger(TriggerSource.SHAKE))
        val first = c.state.value
        advanceTimeBy(30_000)
        c.send(SosEvent.Trigger(TriggerSource.NOTIFICATION))
        assertEquals(first, c.state.value) // kaynak ve bitiş aynı kaldı
        advanceTimeBy(15_000)
        runCurrent()
        assertTrue(c.state.value is SosState.SosActive) // toplam 45 sn'de doldu, ikinci sayaç yok
    }

    @Test fun imOkCancelsCountdownAndReturnsToStandby() = runTest {
        val c = controller()
        c.send(SosEvent.StartStandby)
        c.send(SosEvent.Trigger(TriggerSource.SHAKE))
        c.send(SosEvent.ImOk)
        assertEquals(SosState.Standby, c.state.value)
        advanceTimeBy(SosDefaults.COUNTDOWN_DEFAULT_MS * 2)
        runCurrent()
        assertEquals(SosState.Standby, c.state.value) // iptal edilen sayaç sonradan SOS başlatmaz
    }

    @Test fun needHelpActivatesImmediately() = runTest {
        val c = controller()
        c.send(SosEvent.StartStandby)
        c.send(SosEvent.Trigger(TriggerSource.SHAKE))
        c.send(SosEvent.NeedHelp)
        val active = c.active()
        advanceTimeBy(SosDefaults.COUNTDOWN_DEFAULT_MS)
        runCurrent()
        assertEquals(active, c.state.value) // eski sayaç ikinci bir aktivasyon üretmez
    }

    @Test fun manualSosFromOffStopsBackToOff() = runTest {
        val c = controller()
        c.send(SosEvent.ManualSos)
        assertTrue(c.state.value is SosState.SosActive)
        c.send(SosEvent.StopSos)
        assertEquals(SosState.Off, c.state.value)
    }

    @Test fun manualSosFromStandbyStopsBackToStandby() = runTest {
        val c = controller()
        c.send(SosEvent.StartStandby)
        c.send(SosEvent.ManualSos)
        val first = c.active()
        c.send(SosEvent.ManualSos) // aktifken tekrar basmak yeni oturum açmaz
        assertEquals(first, c.state.value)
        c.send(SosEvent.StopSos)
        assertEquals(SosState.Standby, c.state.value)
    }

    @Test fun eachActivationGetsANewNonZeroSessionId() = runTest {
        // İlk rastgele değer 0 ise yeniden üretilmeli; sonraki aktivasyon farklı kimlik almalı.
        val values = ArrayDeque(listOf(0, 0x1234_5678, -1))
        val c = controller(random = object : Random() {
            override fun nextInt(): Int = values.removeFirst()
        })
        c.send(SosEvent.ManualSos)
        assertEquals(0x1234_5678L, c.active().sessionId)
        c.send(SosEvent.StopSos)
        c.send(SosEvent.ManualSos)
        assertEquals(0xFFFF_FFFFL, c.active().sessionId) // -1 işaretsiz UInt32'ye çevrilir
    }

    @Test fun profileChangeIncrementsSeqAndRotatesSessionAtMax() = runTest {
        val c = controller()
        c.send(SosEvent.ProfileChanged) // Off'ta etkisiz
        assertEquals(SosState.Off, c.state.value)
        c.send(SosEvent.ManualSos)
        val session = c.active().sessionId
        c.send(SosEvent.ProfileChanged)
        assertEquals(1, c.active().seq)
        assertEquals(session, c.active().sessionId)
        c.forceState(c.active().copy(seq = SosProtocol.UINT16_MAX))
        c.send(SosEvent.ProfileChanged)
        assertEquals(0, c.active().seq)
        assertNotEquals(session, c.active().sessionId)
    }

    @Test fun advertisingResultUpdatesOnlyActiveState() = runTest {
        val c = controller()
        c.send(SosEvent.AdvertisingFailed(AdvertisingError.BLUETOOTH_OFF))
        assertEquals(SosState.Off, c.state.value)
        c.send(SosEvent.ManualSos)
        c.send(SosEvent.AdvertisingFailed(AdvertisingError.BLUETOOTH_OFF))
        assertEquals(AdvertisingError.BLUETOOTH_OFF, c.active().advertisingError)
        c.send(SosEvent.AdvertisingStarted)
        assertNull(c.active().advertisingError)
    }

    @Test fun stopStandbyDuringCountdownCancelsIt() = runTest {
        val c = controller()
        c.send(SosEvent.StartStandby)
        c.send(SosEvent.Trigger(TriggerSource.SHAKE))
        c.send(SosEvent.StopStandby)
        assertEquals(SosState.Off, c.state.value)
        advanceTimeBy(SosDefaults.COUNTDOWN_DEFAULT_MS * 2)
        runCurrent()
        assertEquals(SosState.Off, c.state.value)
    }

    @Test fun forcedCountdownExpiresAtItsDeadline() = runTest {
        val clock = SchedulerMonotonicClock(testScheduler)
        val c = controller()
        c.forceState(SosState.Countdown(TriggerSource.SHAKE, clock.elapsedRealtimeMillis() + 10_000))
        advanceTimeBy(10_001)
        runCurrent()
        assertTrue(c.state.value is SosState.SosActive)
        c.send(SosEvent.StopSos)
        assertEquals(SosState.Standby, c.state.value) // zorlanan geri sayım nöbeti açık sayar
    }
}
