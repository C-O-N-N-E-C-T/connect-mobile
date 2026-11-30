package com.connect.mobile.sos

import com.connect.mobile.auth.grant.SchedulerMonotonicClock
import com.connect.mobile.protocol.SosProtocol
import com.connect.mobile.sos.standby.Records
import com.connect.mobile.sos.standby.Rig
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

/**
 * OSP-87 (D20): K4 sözleşmesi. FakeSosControllerTest'in 14 senaryosu hem [FakeSosController] hem
 * [com.connect.mobile.sos.standby.StandbySosController] için aynı gözlenen durum dizisini vermelidir.
 *
 * Gerçek denetleyici durumu yazma sonrası (birkaç ms geç) yayınlar (D3); bu yüzden her olaydan sonra
 * [runCurrent] çağrılır (sanal zamanı ilerletmez; sahte için etkisizdir).
 */
@OptIn(ExperimentalCoroutinesApi::class)
abstract class SosControllerContractTest {
    protected val wallNow = 1_764_400_000_000L

    /** Off'ta yeni denetleyici. */
    protected abstract fun TestScope.create(random: Random = Random(1)): SosController

    /**
     * Verilen durumda başlayan denetleyici (sahte: forceState; gerçek: kalıcı kayıttan geri yükleme).
     * Countdown nöbeti açık sayar, SosActive saymaz (FakeSosController.forceState ile aynı).
     */
    protected abstract fun TestScope.createIn(state: SosState, random: Random = Random(1)): SosController

    private fun TestScope.step(c: SosController, e: SosEvent) {
        c.send(e)
        runCurrent()
    }

    private fun SosController.active() = state.value as SosState.SosActive

    @Test fun startsOffAndTogglesStandby() = runTest {
        val c = create()
        assertEquals(SosState.Off, c.state.value)
        step(c, SosEvent.StartStandby)
        assertEquals(SosState.Standby, c.state.value)
        step(c, SosEvent.StopStandby)
        assertEquals(SosState.Off, c.state.value)
    }

    @Test fun triggerIsIgnoredWhenOff() = runTest {
        val c = create()
        step(c, SosEvent.Trigger(TriggerSource.SHAKE))
        assertEquals(SosState.Off, c.state.value)
    }

    @Test fun triggerStartsCountdownWithMonotonicDeadline() = runTest {
        val clock = SchedulerMonotonicClock(testScheduler)
        val c = create()
        step(c, SosEvent.StartStandby)
        step(c, SosEvent.Trigger(TriggerSource.NOTIFICATION))
        val s = c.state.value as SosState.Countdown
        assertEquals(TriggerSource.NOTIFICATION, s.source)
        assertEquals(clock.elapsedRealtimeMillis() + SosDefaults.COUNTDOWN_DEFAULT_MS, s.deadlineElapsedMs)
    }

    @Test fun countdownExpiresIntoSosActive() = runTest {
        val c = create()
        step(c, SosEvent.StartStandby)
        step(c, SosEvent.Trigger(TriggerSource.SHAKE))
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
        val c = create()
        step(c, SosEvent.StartStandby)
        step(c, SosEvent.Trigger(TriggerSource.SHAKE))
        val first = c.state.value
        advanceTimeBy(30_000)
        step(c, SosEvent.Trigger(TriggerSource.NOTIFICATION))
        assertEquals(first, c.state.value)
        advanceTimeBy(15_000)
        runCurrent()
        assertTrue(c.state.value is SosState.SosActive)
    }

    @Test fun imOkCancelsCountdownAndReturnsToStandby() = runTest {
        val c = create()
        step(c, SosEvent.StartStandby)
        step(c, SosEvent.Trigger(TriggerSource.SHAKE))
        step(c, SosEvent.ImOk)
        assertEquals(SosState.Standby, c.state.value)
        advanceTimeBy(SosDefaults.COUNTDOWN_DEFAULT_MS * 2)
        runCurrent()
        assertEquals(SosState.Standby, c.state.value)
    }

    @Test fun needHelpActivatesImmediately() = runTest {
        val c = create()
        step(c, SosEvent.StartStandby)
        step(c, SosEvent.Trigger(TriggerSource.SHAKE))
        step(c, SosEvent.NeedHelp)
        val active = c.active()
        advanceTimeBy(SosDefaults.COUNTDOWN_DEFAULT_MS)
        runCurrent()
        assertEquals(active, c.state.value)
    }

    @Test fun manualSosFromOffStopsBackToOff() = runTest {
        val c = create()
        step(c, SosEvent.ManualSos)
        assertTrue(c.state.value is SosState.SosActive)
        step(c, SosEvent.StopSos)
        assertEquals(SosState.Off, c.state.value)
    }

    @Test fun manualSosFromStandbyStopsBackToStandby() = runTest {
        val c = create()
        step(c, SosEvent.StartStandby)
        step(c, SosEvent.ManualSos)
        val first = c.active()
        step(c, SosEvent.ManualSos)
        assertEquals(first, c.state.value)
        step(c, SosEvent.StopSos)
        assertEquals(SosState.Standby, c.state.value)
    }

    @Test fun eachActivationGetsANewNonZeroSessionId() = runTest {
        val values = ArrayDeque(listOf(0, 0x1234_5678, -1))
        val c = create(random = object : Random() {
            override fun nextInt(): Int = values.removeFirst()
        })
        step(c, SosEvent.ManualSos)
        assertEquals(0x1234_5678L, c.active().sessionId)
        step(c, SosEvent.StopSos)
        step(c, SosEvent.ManualSos)
        assertEquals(0xFFFF_FFFFL, c.active().sessionId)
    }

    @Test fun profileChangeIncrementsSeqAndRotatesSessionAtMax() = runTest {
        val c = create()
        step(c, SosEvent.ProfileChanged)
        assertEquals(SosState.Off, c.state.value)
        step(c, SosEvent.ManualSos)
        val session = c.active().sessionId
        step(c, SosEvent.ProfileChanged)
        assertEquals(1, c.active().seq)
        assertEquals(session, c.active().sessionId)
        // forceState eşdeğeri: 65535'teki oturumdan başlayan denetleyici.
        val atMax = createIn(SosState.SosActive(session, SosProtocol.UINT16_MAX, wallNow), random = Random(2))
        step(atMax, SosEvent.ProfileChanged)
        assertEquals(0, atMax.active().seq)
        assertNotEquals(session, atMax.active().sessionId)
    }

    @Test fun advertisingResultUpdatesOnlyActiveState() = runTest {
        val c = create()
        step(c, SosEvent.AdvertisingFailed(AdvertisingError.BLUETOOTH_OFF))
        assertEquals(SosState.Off, c.state.value)
        step(c, SosEvent.ManualSos)
        step(c, SosEvent.AdvertisingFailed(AdvertisingError.BLUETOOTH_OFF))
        assertEquals(AdvertisingError.BLUETOOTH_OFF, c.active().advertisingError)
        step(c, SosEvent.AdvertisingStarted)
        assertNull(c.active().advertisingError)
    }

    @Test fun stopStandbyDuringCountdownCancelsIt() = runTest {
        val c = create()
        step(c, SosEvent.StartStandby)
        step(c, SosEvent.Trigger(TriggerSource.SHAKE))
        step(c, SosEvent.StopStandby)
        assertEquals(SosState.Off, c.state.value)
        advanceTimeBy(SosDefaults.COUNTDOWN_DEFAULT_MS * 2)
        runCurrent()
        assertEquals(SosState.Off, c.state.value)
    }

    @Test fun forcedCountdownExpiresAtItsDeadline() = runTest {
        val clock = SchedulerMonotonicClock(testScheduler)
        val c = createIn(SosState.Countdown(TriggerSource.SHAKE, clock.elapsedRealtimeMillis() + 10_000))
        advanceTimeBy(10_001)
        runCurrent()
        assertTrue(c.state.value is SosState.SosActive)
        step(c, SosEvent.StopSos)
        assertEquals(SosState.Standby, c.state.value)
    }

    /** D9a: Heartbeat her iki denetleyicide de ProfileChanged gibi davranır. */
    @Test fun heartbeatBehavesLikeProfileChanged() = runTest {
        val c = create()
        step(c, SosEvent.Heartbeat)
        assertEquals(SosState.Off, c.state.value)
        step(c, SosEvent.ManualSos)
        val session = c.active().sessionId
        step(c, SosEvent.Heartbeat)
        assertEquals(SosState.SosActive(session, 1, wallNow), c.state.value)
    }
}

class FakeSosControllerContractTest : SosControllerContractTest() {
    override fun TestScope.create(random: Random): SosController = FakeSosController(
        scope = backgroundScope,
        monotonicClock = SchedulerMonotonicClock(testScheduler),
        wallClock = { wallNow },
        random = random,
    )

    override fun TestScope.createIn(state: SosState, random: Random): SosController =
        (create(random) as FakeSosController).also { it.forceState(state) }
}

@OptIn(ExperimentalCoroutinesApi::class)
class StandbySosControllerContractTest : SosControllerContractTest() {
    override fun TestScope.create(random: Random): SosController =
        Rig(this, random = random, wallNow = wallNow).controller

    override fun TestScope.createIn(state: SosState, random: Random): SosController {
        val record = when (state) {
            is SosState.Countdown -> Records.countdown(state)
            // D7: geri yükleme seq'i bir artırır; istenen değere ulaşmak için bir eksiği kaydedilir.
            is SosState.SosActive -> Records.active(state.copy(seq = state.seq - 1))
            SosState.Standby -> Records.standby()
            SosState.Off -> null
        }
        val c = Rig(this, record = record, random = random, wallNow = wallNow).controller
        runCurrent()
        assertEquals(state, c.state.value)
        return c
    }
}
