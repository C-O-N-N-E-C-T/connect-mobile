package com.connect.mobile.relay

import com.connect.mobile.mode.AppMode
import com.connect.mobile.sos.SosState
import com.connect.mobile.sos.TriggerSource
import org.junit.Assert.assertEquals
import org.junit.Test

/** OSP-100 (S6-1, AC-S6-1.6): sahte aktarıcı denetleyicisinin geçişleri ve olay kaydı (T-1.19). */
class FakeRelayControllerTest {
    private val active = RelayState.Active(0, 0, 0)

    @Test fun startsOffWithNoEvents() {
        val c = FakeRelayController()
        assertEquals(RelayState.Off, c.state.value)
        assertEquals(emptyList<RelayEvent>(), c.events)
    }

    /** T-1.19: story'deki olay dizisi ve beklenen durumlar, olay listesi sırasıyla. */
    @Test fun t1_19_storySequence() {
        val c = FakeRelayController()
        val sosActive = SosState.SosActive(sessionId = 0x12345678L, seq = 0, startedAtEpochMs = 1L)
        val sent = listOf(
            RelayEvent.Enable,
            RelayEvent.Battery(14),
            RelayEvent.Battery(null),
            RelayEvent.Bluetooth(false),
            RelayEvent.Sos(sosActive),
            RelayEvent.Disable,
        )
        val expected = listOf(
            active,
            RelayState.Suspended(SuspendReason.BATTERY_LOW, 14),
            RelayState.Suspended(SuspendReason.BATTERY_UNKNOWN, null),
            RelayState.Suspended(SuspendReason.BLUETOOTH_OFF, null),
            RelayState.Suspended(SuspendReason.OWN_SOS, null),
            RelayState.Off,
        )
        val seen = sent.map { e ->
            c.send(e)
            c.state.value
        }
        assertEquals(expected, seen)
        assertEquals(sent, c.events)
    }

    @Test fun consentWithdrawnTurnsOff() {
        val c = FakeRelayController()
        c.send(RelayEvent.Enable)
        c.send(RelayEvent.ConsentWithdrawn)
        assertEquals(RelayState.Off, c.state.value)
    }

    @Test fun countdownAlsoSuspendsForOwnSosWithLastBattery() {
        val c = FakeRelayController()
        c.send(RelayEvent.Enable)
        c.send(RelayEvent.Battery(80))
        c.send(RelayEvent.Sos(SosState.Countdown(TriggerSource.SHAKE, 45_000L)))
        assertEquals(RelayState.Suspended(SuspendReason.OWN_SOS, 80), c.state.value)
    }

    @Test fun batteryAtFifteenDoesNotSuspend() {
        val c = FakeRelayController()
        c.send(RelayEvent.Enable)
        c.send(RelayEvent.Battery(15))
        assertEquals(active, c.state.value) // %15 askı sınırının altında değil
    }

    /** Ticket listesine ek geçiş: izin geri alınınca askı; izin geri gelince otomatik devam YOK. */
    @Test fun permissionsFalseSuspendsAndTrueDoesNotResume() {
        val c = FakeRelayController()
        c.send(RelayEvent.Enable)
        c.send(RelayEvent.Permissions(false))
        assertEquals(RelayState.Suspended(SuspendReason.PERMISSION_MISSING, null), c.state.value)
        c.send(RelayEvent.Permissions(true))
        assertEquals(RelayState.Suspended(SuspendReason.PERMISSION_MISSING, null), c.state.value)
    }

    /** Regresyon (a): kendi SOS'u bitince sahte sınıf kendiliğinden Active'e DÖNMEZ. */
    @Test fun regression_a_endingOwnSosDoesNotAutoResume() {
        val c = FakeRelayController()
        c.send(RelayEvent.Enable)
        c.send(RelayEvent.Battery(14))
        c.send(RelayEvent.Sos(SosState.Countdown(TriggerSource.SHAKE, 45_000L)))
        c.send(RelayEvent.Sos(SosState.Standby))
        assertEquals(RelayState.Suspended(SuspendReason.OWN_SOS, 14), c.state.value)
    }

    /** Regresyon (b): Bluetooth geri açılınca da otomatik devam yok (pil hâlâ düşük olabilir). */
    @Test fun regression_b_bluetoothBackOnDoesNotAutoResume() {
        val c = FakeRelayController()
        c.send(RelayEvent.Enable)
        c.send(RelayEvent.Battery(14))
        c.send(RelayEvent.Bluetooth(false))
        c.send(RelayEvent.Bluetooth(true))
        assertEquals(RelayState.Suspended(SuspendReason.BLUETOOTH_OFF, 14), c.state.value)
    }

    /** Regresyon (c): askıdayken yüksek pil askıyı kaldırmaz; çıkış yalnızca Enable ile. */
    @Test fun regression_c_onlyEnableLeavesSuspension() {
        val c = FakeRelayController()
        c.send(RelayEvent.Enable)
        c.send(RelayEvent.Battery(14))
        c.send(RelayEvent.Battery(80))
        assertEquals(RelayState.Suspended(SuspendReason.BATTERY_LOW, 14), c.state.value)
        c.send(RelayEvent.Enable)
        assertEquals(active, c.state.value)
    }

    @Test fun suspensionEventsAreIgnoredWhileOff() {
        val c = FakeRelayController()
        c.send(RelayEvent.Battery(5))
        c.send(RelayEvent.Bluetooth(false))
        c.send(RelayEvent.Sos(SosState.SosActive(1L, 0, 0L)))
        assertEquals(RelayState.Off, c.state.value)
        assertEquals(3, c.events.size) // olaylar yine de kaydedilir
    }

    /** Regresyon (d): ModeChanged durumu değiştirmez (K3 kuralı S6-4'te), yalnızca kaydedilir. */
    @Test fun regression_d_modeChangeIsOnlyRecorded() {
        val c = FakeRelayController()
        c.send(RelayEvent.Enable)
        c.send(RelayEvent.ModeChanged(AppMode.RESCUER))
        assertEquals(active, c.state.value)
        assertEquals(listOf(RelayEvent.Enable, RelayEvent.ModeChanged(AppMode.RESCUER)), c.events)
    }

    @Test fun setStateOverridesWithoutRecordingAnEvent() {
        val c = FakeRelayController()
        val s = RelayState.Active(forwardedCycles = 3, duplicates = 9, dropped = 1)
        c.setState(s)
        assertEquals(s, c.state.value)
        c.setState(RelayState.Starting)
        assertEquals(RelayState.Starting, c.state.value)
        assertEquals(emptyList<RelayEvent>(), c.events)
    }

    @Test fun eventsListIsASnapshot() {
        val c = FakeRelayController()
        val before = c.events
        c.send(RelayEvent.Enable)
        assertEquals(0, before.size) // önceki kopya sonradan değişmez
        assertEquals(listOf<RelayEvent>(RelayEvent.Enable), c.events)
    }
}
