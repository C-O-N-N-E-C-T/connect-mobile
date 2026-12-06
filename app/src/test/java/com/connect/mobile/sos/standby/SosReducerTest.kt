package com.connect.mobile.sos.standby

import com.connect.mobile.protocol.SosProtocol
import com.connect.mobile.sos.AdvertisingError
import com.connect.mobile.sos.SosEvent
import com.connect.mobile.sos.SosState
import com.connect.mobile.sos.TriggerSource
import com.connect.mobile.sos.standby.SosEffect.ArmCountdown
import com.connect.mobile.sos.standby.SosEffect.BroadcastStart
import com.connect.mobile.sos.standby.SosEffect.BroadcastStop
import com.connect.mobile.sos.standby.SosEffect.BroadcastUpdate
import com.connect.mobile.sos.standby.SosEffect.CancelAlert
import com.connect.mobile.sos.standby.SosEffect.CancelSelfCheck
import com.connect.mobile.sos.standby.SosEffect.DisarmCountdown
import com.connect.mobile.sos.standby.SosEffect.DisarmCountdownKeepWakeLock
import com.connect.mobile.sos.standby.SosEffect.EnsureAlertChannel
import com.connect.mobile.sos.standby.SosEffect.EnsureHost
import com.connect.mobile.sos.standby.SosEffect.ScheduleSelfCheck
import com.connect.mobile.sos.standby.SosEffect.ShowAlert
import com.connect.mobile.sos.standby.SosEffect.StopHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Ortak test verisi: sabit saatler, sabit yeni sessionId. */
internal object R {
    const val NOW_ELAPSED = 50_000L
    const val NOW_WALL = 1_764_400_000_000L
    const val BOOT = 3
    const val COUNTDOWN_MS = 45_000L
    const val NEW_SID = 0xABCD_1234L

    val countdown = SosState.Countdown(TriggerSource.SHAKE, 100_000L)
    val active = SosState.SosActive(sessionId = 0x1111L, seq = 5, startedAtEpochMs = 1_000L)
    val newActive = SosState.SosActive(sessionId = NEW_SID, seq = 0, startedAtEpochMs = NOW_WALL)

    val OFF = SosMachine(SosState.Off, false)
    val STANDBY = SosMachine(SosState.Standby, true)
    val COUNTDOWN = SosMachine(countdown, true)
    val ACTIVE = SosMachine(active, true)

    fun ctx(hostRunning: Boolean = true, newSid: () -> Long = { NEW_SID }) =
        ReduceContext(NOW_ELAPSED, NOW_WALL, BOOT, COUNTDOWN_MS, newSid, hostRunning)

    val events: List<SosEvent> = listOf(
        SosEvent.StartStandby,
        SosEvent.StopStandby,
        SosEvent.Trigger(TriggerSource.NOTIFICATION),
        SosEvent.ImOk,
        SosEvent.NeedHelp,
        SosEvent.ManualSos,
        SosEvent.StopSos,
        SosEvent.ProfileChanged,
        SosEvent.Heartbeat,
        SosEvent.CountdownExpired,
        SosEvent.AdvertisingStarted,
        SosEvent.AdvertisingFailed(AdvertisingError.BLUETOOTH_OFF),
    )
}

/**
 * OSP-87 (#4): tasarım §4.2 tablosunun 48 hücresi (4 durum × 12 olay), her biri ayrı test. Her hücre
 * sonraki durumu, S bayrağını, tam yan etki listesini, `persist` ve `ignored` bayraklarını doğrular.
 */
@RunWith(Parameterized::class)
class SosReducerTableTest(
    private val name: String,
    private val from: SosMachine,
    private val event: SosEvent,
    private val expected: Transition,
) {
    @Test fun cell() {
        assertEquals(name, expected, SosReducer.reduce(from, event, R.ctx()))
    }

    companion object {
        private fun ign(m: SosMachine, e: SosEvent) =
            Transition(m, listOf(SosEffect.LogIgnored(e, m.state.kind())), persist = false, ignored = true)

        private fun ok(next: SosMachine, vararg effects: SosEffect, persist: Boolean = true) =
            Transition(next, effects.toList(), persist = persist, ignored = false)

        /** Hücre beklentisi; null → yok sayılır. */
        private fun expect(from: SosMachine, e: SosEvent): Transition {
            val s = from.state
            val active = R.newActive
            val result: Transition? = when (s) {
                SosState.Off -> when (e) {
                    SosEvent.StartStandby -> ok(R.STANDBY, EnsureHost, EnsureAlertChannel, ScheduleSelfCheck)
                    SosEvent.ManualSos ->
                        ok(SosMachine(active, false), EnsureHost, ScheduleSelfCheck, BroadcastStart(active))
                    else -> null
                }
                SosState.Standby -> when (e) {
                    SosEvent.StopStandby -> ok(R.OFF, StopHost, CancelSelfCheck)
                    is SosEvent.Trigger -> {
                        val c = SosState.Countdown(TriggerSource.NOTIFICATION, R.NOW_ELAPSED + R.COUNTDOWN_MS)
                        ok(SosMachine(c, true), ArmCountdown(c.deadlineElapsedMs), ShowAlert)
                    }
                    SosEvent.ManualSos -> ok(SosMachine(active, true), BroadcastStart(active))
                    else -> null
                }
                is SosState.Countdown -> when (e) {
                    SosEvent.StopStandby -> ok(R.OFF, DisarmCountdown, CancelAlert, StopHost, CancelSelfCheck)
                    SosEvent.ImOk -> ok(R.STANDBY, DisarmCountdown, CancelAlert)
                    // OSP-88 R1 (a): süre dolunca/NeedHelp'te kilit ilk yayın sonucuna kadar kalır.
                    SosEvent.NeedHelp, SosEvent.CountdownExpired ->
                        ok(SosMachine(active, true), DisarmCountdownKeepWakeLock, CancelAlert, BroadcastStart(active))
                    SosEvent.ManualSos -> ok(SosMachine(active, true), DisarmCountdown, CancelAlert, BroadcastStart(active))
                    else -> null
                }
                is SosState.SosActive -> when (e) {
                    SosEvent.StopStandby -> ok(SosMachine(R.active, false))
                    SosEvent.StopSos -> ok(R.STANDBY, BroadcastStop)
                    SosEvent.ProfileChanged, SosEvent.Heartbeat -> {
                        val next = R.active.copy(seq = 6)
                        ok(SosMachine(next, true), BroadcastUpdate(next, heartbeat = e == SosEvent.Heartbeat))
                    }
                    SosEvent.AdvertisingStarted -> ok(R.ACTIVE, persist = false)
                    is SosEvent.AdvertisingFailed ->
                        ok(SosMachine(R.active.copy(advertisingError = e.error), true), persist = false)
                    else -> null
                }
            }
            return result ?: ign(from, e)
        }

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun cells(): List<Array<Any>> = listOf(R.OFF, R.STANDBY, R.COUNTDOWN, R.ACTIVE).flatMap { m ->
            R.events.map { e -> arrayOf<Any>("${m.state.kind()} + ${e.name()}", m, e, expect(m, e)) }
        }
    }
}

/** OSP-87 (#4): adlandırılmış senaryolar ve §4.2 değişmezleri. */
class SosReducerTest {
    private val ctx = R.ctx()

    private fun reduceAll(start: SosMachine, vararg events: SosEvent): List<Transition> {
        var m = start
        return events.map { e -> SosReducer.reduce(m, e, ctx).also { m = it.next } }
    }

    @Test fun tableHas48Cells() {
        assertEquals(48, SosReducerTableTest.cells().size)
    }

    @Test fun triggerDuringCountdownKeepsDeadline() {
        val t = SosReducer.reduce(R.COUNTDOWN, SosEvent.Trigger(TriggerSource.NOTIFICATION), ctx)
        assertEquals(R.COUNTDOWN, t.next)
        assertTrue(t.ignored)
        assertTrue(t.effects.none { it is ArmCountdown })
    }

    @Test fun triggerDuringSosActiveIsIgnoredAndLogged() {
        val e = SosEvent.Trigger(TriggerSource.SHAKE)
        val t = SosReducer.reduce(R.ACTIVE, e, ctx)
        assertEquals(R.ACTIVE, t.next)
        assertTrue(t.ignored)
        assertFalse(t.persist)
        assertEquals(listOf(SosEffect.LogIgnored(e, "SosActive")), t.effects)
    }

    @Test fun secondTriggerDoesNotArmSecondTimer() {
        val ts = reduceAll(R.STANDBY, SosEvent.Trigger(TriggerSource.SHAKE), SosEvent.Trigger(TriggerSource.NOTIFICATION))
        assertEquals(1, ts.flatMap { it.effects }.count { it is ArmCountdown })
        assertEquals(TriggerSource.SHAKE, (ts.last().next.state as SosState.Countdown).source)
    }

    @Test fun staleExpireTokenIgnored() {
        val stale = SosReducer.expire(R.COUNTDOWN, R.countdown.deadlineElapsedMs - 1, ctx)
        assertTrue(stale.ignored)
        assertEquals(R.COUNTDOWN, stale.next)
        assertTrue(SosReducer.expire(R.STANDBY, R.countdown.deadlineElapsedMs, ctx).ignored)
        val fresh = SosReducer.expire(R.COUNTDOWN, R.countdown.deadlineElapsedMs, ctx)
        assertEquals(SosMachine(R.newActive, true), fresh.next)
        assertEquals(listOf(DisarmCountdownKeepWakeLock, CancelAlert, BroadcastStart(R.newActive)), fresh.effects)
    }

    @Test fun manualSosFromOffStartsHost() {
        val t = SosReducer.reduce(R.OFF, SosEvent.ManualSos, ctx)
        assertEquals(SosMachine(R.newActive, false), t.next)
        assertEquals(EnsureHost, t.effects.first())
        assertTrue(ScheduleSelfCheck in t.effects)
        assertTrue(t.persist)
    }

    @Test fun stopSosReturnsToStandbyOnlyIfEnabled() {
        val enabled = SosReducer.reduce(R.ACTIVE, SosEvent.StopSos, ctx)
        assertEquals(R.STANDBY, enabled.next)
        assertEquals(listOf(BroadcastStop), enabled.effects)
        val disabled = SosReducer.reduce(R.ACTIVE.copy(standbyEnabled = false), SosEvent.StopSos, ctx)
        assertEquals(R.OFF, disabled.next)
        assertEquals(listOf(BroadcastStop, StopHost, CancelSelfCheck), disabled.effects)
    }

    @Test fun startStandbyDuringSosActiveRemembersStandby() {
        val t = SosReducer.reduce(R.ACTIVE.copy(standbyEnabled = false), SosEvent.StartStandby, ctx)
        assertEquals(R.ACTIVE, t.next)
        assertTrue(t.persist)
        assertFalse(t.ignored)
        // N2: StopSos sonra Standby'a döneceği için SOS uyarı kanalı da garanti edilir.
        assertEquals(listOf(EnsureAlertChannel), t.effects)
    }

    @Test fun heartbeatIncrementsSeqOnlyInSosActive() {
        val t = SosReducer.reduce(R.ACTIVE, SosEvent.Heartbeat, ctx)
        val next = t.next.state as SosState.SosActive
        assertEquals(R.active.sessionId, next.sessionId)
        assertEquals(R.active.seq + 1, next.seq)
        assertEquals(R.active.startedAtEpochMs, next.startedAtEpochMs)
        assertTrue(t.persist)
        assertEquals(listOf(BroadcastUpdate(next, heartbeat = true)), t.effects)
    }

    /** OSP-88 R12: profil güncellemesi kalp atışı olarak etiketlenmez. */
    @Test fun profileChangedUpdateIsNotMarkedAsHeartbeat() {
        val t = SosReducer.reduce(R.ACTIVE, SosEvent.ProfileChanged, ctx)
        assertEquals(listOf(BroadcastUpdate(t.next.state as SosState.SosActive, heartbeat = false)), t.effects)
    }

    @Test fun heartbeatIgnoredInOffStandbyCountdown() {
        for (m in listOf(R.OFF, R.STANDBY, R.COUNTDOWN)) {
            val t = SosReducer.reduce(m, SosEvent.Heartbeat, ctx)
            assertEquals(m, t.next)
            assertTrue(t.ignored)
            assertFalse(t.persist)
        }
    }

    @Test fun heartbeatAt65535RotatesSession() {
        val atMax = SosMachine(R.active.copy(seq = SosProtocol.UINT16_MAX), true)
        val t = SosReducer.reduce(atMax, SosEvent.Heartbeat, ctx)
        val next = t.next.state as SosState.SosActive
        assertEquals(R.NEW_SID, next.sessionId)
        assertEquals(0, next.seq)
        assertEquals(listOf(BroadcastUpdate(next, heartbeat = true)), t.effects)
    }

    @Test fun profileChangedAt65535RotatesSession() {
        val below = SosReducer.reduce(SosMachine(R.active.copy(seq = SosProtocol.UINT16_MAX - 1), true), SosEvent.ProfileChanged, ctx)
        assertEquals(SosProtocol.UINT16_MAX, (below.next.state as SosState.SosActive).seq) // 65535 bir kez yayınlanır
        val t = SosReducer.reduce(below.next, SosEvent.ProfileChanged, ctx)
        val next = t.next.state as SosState.SosActive
        assertNotEquals(R.active.sessionId, next.sessionId)
        assertEquals(0, next.seq)
    }

    @Test fun startStandbyEnsuresAlertChannel() {
        val t = SosReducer.reduce(R.OFF, SosEvent.StartStandby, ctx)
        assertTrue(EnsureAlertChannel in t.effects)
    }

    @Test fun alertShownOnlyOnCountdownEntryAndCancelledOnEveryExit() {
        for (m in listOf(R.OFF, R.STANDBY, R.COUNTDOWN, R.ACTIVE)) {
            for (e in R.events) {
                val t = SosReducer.reduce(m, e, ctx)
                val entered = m.state !is SosState.Countdown && t.next.state is SosState.Countdown
                val exited = m.state is SosState.Countdown && t.next.state !is SosState.Countdown
                assertEquals("ShowAlert ${m.state.kind()}+${e.name()}", entered, ShowAlert in t.effects)
                assertEquals("CancelAlert ${m.state.kind()}+${e.name()}", exited, CancelAlert in t.effects)
            }
        }
    }

    /** §4.2 değişmezleri 1–5, tüm hücrelerde ve D8 geçişlerinde. */
    @Test fun invariantsHoldForEveryCell() {
        val transitions = listOf(R.OFF, R.STANDBY, R.COUNTDOWN, R.ACTIVE).flatMap { m ->
            R.events.map { e -> Triple(m, e.name(), SosReducer.reduce(m, e, ctx)) } +
                Triple(m, "hostFailed", SosReducer.hostFailed(m))
        }
        for ((m, label, t) in transitions) {
            val cell = "${m.state.kind()}+$label"
            val from = m.state
            val to = t.next.state
            // 1. Off'tan çıkışta EnsureHost, Off'a girişte StopHost.
            assertEquals("EnsureHost $cell", from == SosState.Off && to != SosState.Off, EnsureHost in t.effects)
            assertEquals("StopHost $cell", from != SosState.Off && to == SosState.Off, StopHost in t.effects)
            // 2–3. WakeLock/zamanlayıcı yalnızca Countdown'a girişte kurulur, her çıkışta kaldırılır.
            val entered = from !is SosState.Countdown && to is SosState.Countdown
            val exited = from is SosState.Countdown && to !is SosState.Countdown
            assertEquals("Arm $cell", entered, t.effects.any { it is ArmCountdown })
            assertEquals("Disarm $cell", exited, DisarmCountdown in t.effects || DisarmCountdownKeepWakeLock in t.effects)
            assertTrue("tek disarm $cell", !(DisarmCountdown in t.effects && DisarmCountdownKeepWakeLock in t.effects))
            assertTrue("en çok bir zamanlayıcı $cell", t.effects.count { it is ArmCountdown } <= 1)
            // 4. Trigger Countdown/SosActive değerini (bitiş dahil) değiştirmez.
            if (label.startsWith("Trigger") && from !is SosState.Standby) assertEquals(cell, m, t.next)
            // 5. ShowAlert yalnızca girişte, CancelAlert her çıkışta.
            assertEquals("Show $cell", entered, ShowAlert in t.effects)
            assertEquals("Cancel $cell", exited, CancelAlert in t.effects)
            // Yok sayılan olay durumu değiştirmez.
            if (t.ignored) assertEquals(cell, m.state, t.next.state)
        }
    }

    @Test fun hostFailedFollowsD8() {
        assertEquals(SosReducer.hostFailed(R.STANDBY).next, R.OFF)
        val cd = SosReducer.hostFailed(R.COUNTDOWN)
        assertEquals(R.OFF, cd.next)
        assertEquals(listOf(DisarmCountdown, CancelAlert, StopHost, CancelSelfCheck), cd.effects)
        val active = SosReducer.hostFailed(R.ACTIVE)
        assertEquals(R.active.copy(advertisingError = AdvertisingError.PERMISSION_MISSING), active.next.state)
        assertTrue(active.next.standbyEnabled)
        assertTrue(active.persist)
        assertTrue(SosReducer.hostFailed(R.OFF).ignored)
    }

    // ---- OSP-88 Q2 (c): advertisingError'ın iki yazarı ------------------------------------------------

    private val permissionMissing = SosMachine(R.active.copy(advertisingError = AdvertisingError.PERMISSION_MISSING), true)

    @Test fun advertisingStartedKeepsPermissionMissingWhileHostIsDown() {
        val t = SosReducer.reduce(permissionMissing, SosEvent.AdvertisingStarted, R.ctx(hostRunning = false))
        assertEquals(permissionMissing, t.next)
        assertTrue(t.effects.isEmpty())
        assertFalse(t.persist)
    }

    @Test fun advertisingStartedClearsPermissionMissingWhileHostRuns() {
        val t = SosReducer.reduce(permissionMissing, SosEvent.AdvertisingStarted, R.ctx(hostRunning = true))
        assertEquals(R.ACTIVE, t.next)
        assertFalse(t.persist)
    }

    @Test fun advertisingStartedClearsOtherErrorsEvenWhileHostIsDown() {
        AdvertisingError.entries.filter { it != AdvertisingError.PERMISSION_MISSING }.forEach { err ->
            val m = SosMachine(R.active.copy(advertisingError = err), true)
            val t = SosReducer.reduce(m, SosEvent.AdvertisingStarted, R.ctx(hostRunning = false))
            assertEquals("$err", R.ACTIVE, t.next)
        }
    }

    /** Review R9: servis yokken araya giren BLUETOOTH_OFF ve ardından gelen AdvertisingStarted hatayı silmez. */
    @Test fun permissionMissingSurvivesBluetoothOffThenStartedWhileHostIsDown() {
        val down = R.ctx(hostRunning = false)
        AdvertisingError.entries.forEach { err ->
            val failed = SosReducer.reduce(permissionMissing, SosEvent.AdvertisingFailed(err), down)
            assertEquals("$err", permissionMissing, failed.next)
            assertFalse(failed.persist)
            assertTrue(failed.effects.isEmpty())
        }
        val off = SosReducer.reduce(permissionMissing, SosEvent.AdvertisingFailed(AdvertisingError.BLUETOOTH_OFF), down).next
        val on = SosReducer.reduce(off, SosEvent.AdvertisingStarted, down)
        assertEquals(permissionMissing, on.next)
    }

    @Test fun otherErrorReplacesPermissionMissingWhileHostRuns() {
        val t = SosReducer.reduce(permissionMissing, SosEvent.AdvertisingFailed(AdvertisingError.BLUETOOTH_OFF), R.ctx(hostRunning = true))
        assertEquals(AdvertisingError.BLUETOOTH_OFF, (t.next.state as SosState.SosActive).advertisingError)
    }

    @Test fun errorsStillReplaceEachOtherWhileHostIsDown() {
        val m = SosMachine(R.active.copy(advertisingError = AdvertisingError.BLUETOOTH_OFF), true)
        val t = SosReducer.reduce(m, SosEvent.AdvertisingFailed(AdvertisingError.INTERNAL_ERROR), R.ctx(hostRunning = false))
        assertEquals(AdvertisingError.INTERNAL_ERROR, (t.next.state as SosState.SosActive).advertisingError)
    }

    @Test fun hostStartedClearsPermissionMissingAndEnsuresBroadcastWithSameSessionAndSeq() {
        val t = SosReducer.hostStarted(permissionMissing)
        assertEquals(R.ACTIVE, t.next)
        // Aynı sessionId, seq ve başlangıç: yeni aktivasyon değil, "yayında olduğundan emin ol".
        assertEquals(listOf(BroadcastStart(R.active)), t.effects)
        assertEquals(R.active.sessionId, (t.effects.single() as BroadcastStart).active.sessionId)
        assertEquals(R.active.seq, (t.effects.single() as BroadcastStart).active.seq)
        assertFalse(t.persist)
        assertFalse(t.ignored)
    }

    @Test fun hostStartedWithoutPermissionMissingEmitsNothing() {
        listOf(R.OFF, R.STANDBY, R.COUNTDOWN, R.ACTIVE, SosMachine(R.active.copy(advertisingError = AdvertisingError.BLUETOOTH_OFF), true))
            .forEach { m ->
                val t = SosReducer.hostStarted(m)
                assertTrue("$m", t.ignored)
                assertTrue("$m", t.effects.isEmpty())
                assertEquals(m, t.next)
            }
    }

    @Test fun sessionIdIsCreatedLazilyOnlyOnActivation() {
        var calls = 0
        val counting = R.ctx { calls++; R.NEW_SID }
        var m = R.OFF
        for (e in listOf(SosEvent.StartStandby, SosEvent.Trigger(TriggerSource.SHAKE), SosEvent.ImOk, SosEvent.Heartbeat)) {
            m = SosReducer.reduce(m, e, counting).next
        }
        assertEquals(0, calls)
        SosReducer.reduce(m, SosEvent.ManualSos, counting)
        assertEquals(1, calls)
    }
}
