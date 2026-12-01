package com.connect.mobile.sos.standby

import com.connect.mobile.auth.grant.MonotonicClock
import com.connect.mobile.protocol.SosProtocol
import com.connect.mobile.sos.SosDefaults
import com.connect.mobile.sos.SosState
import com.connect.mobile.sos.TriggerSource
import com.connect.mobile.sos.standby.SosEffect.ArmCountdown
import com.connect.mobile.sos.standby.SosEffect.BroadcastStart
import com.connect.mobile.sos.standby.SosEffect.CancelAlert
import com.connect.mobile.sos.standby.SosEffect.EnsureAlertChannel
import com.connect.mobile.sos.standby.SosEffect.EnsureHost
import com.connect.mobile.sos.standby.SosEffect.ScheduleSelfCheck
import com.connect.mobile.sos.standby.SosEffect.ShowAlert
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** OSP-87 (#4): tasarım §4.4 geri yükleme satırları (D5–D7, D11). */
class SosRestoreTest {
    private val ctx = R.ctx()

    private fun record(
        kind: PersistedSos.Kind,
        standbyEnabled: Boolean = true,
        deadline: Long? = null,
        boot: Int? = R.BOOT,
        sid: Long? = null,
        seq: Int? = null,
        startedAt: Long? = null,
        schema: Int = PersistedSos.SCHEMA_VERSION,
    ) = PersistedSos(
        schemaVersion = schema,
        kind = kind,
        standbyEnabled = standbyEnabled,
        countdownSource = if (kind == PersistedSos.Kind.COUNTDOWN) TriggerSource.NOTIFICATION else null,
        countdownDeadlineElapsedMs = deadline,
        countdownBootCount = if (kind == PersistedSos.Kind.COUNTDOWN) boot else null,
        sessionId = sid,
        seq = seq,
        startedAtEpochMs = startedAt,
        countdownDurationMs = null,
        batteryExemptBaseline = null,
    )

    private fun countdownRecord(deadline: Long, boot: Int? = R.BOOT) =
        record(PersistedSos.Kind.COUNTDOWN, deadline = deadline, boot = boot)

    private fun activeRecord(seq: Int, sid: Long = 0x7777L) =
        record(PersistedSos.Kind.SOS_ACTIVE, sid = sid, seq = seq, startedAt = 42L)

    private fun assertOff(t: Transition) {
        assertEquals(SosMachine.OFF, t.next)
        assertTrue(t.effects.isEmpty())
        assertFalse(t.persist)
    }

    @Test fun missingRecordRestoresOff() = assertOff(SosRestore.restore(null, ctx))

    @Test fun offRecordRestoresOff() = assertOff(SosRestore.restore(record(PersistedSos.Kind.OFF, standbyEnabled = false), ctx))

    @Test fun unknownSchemaRestoresOff() =
        assertOff(SosRestore.restore(record(PersistedSos.Kind.STANDBY, schema = 99), ctx))

    @Test fun corruptRecordsRestoreOff() {
        assertOff(SosRestore.restore(record(PersistedSos.Kind.COUNTDOWN, deadline = null), ctx))
        assertOff(SosRestore.restore(record(PersistedSos.Kind.SOS_ACTIVE, sid = 1L, seq = null, startedAt = 1L), ctx))
        assertOff(SosRestore.restore(record(PersistedSos.Kind.SOS_ACTIVE, sid = null, seq = 1, startedAt = 1L), ctx))
    }

    @Test fun standbyRestoresWithHostChannelAndSelfCheck() {
        val t = SosRestore.restore(record(PersistedSos.Kind.STANDBY), ctx)
        assertEquals(SosMachine(SosState.Standby, true), t.next)
        assertEquals(listOf(EnsureHost, EnsureAlertChannel, ScheduleSelfCheck), t.effects)
        assertFalse(t.persist)
    }

    @Test fun futureDeadlineKeepsSameDeadlineAndShowsAlert() {
        val deadline = R.NOW_ELAPSED + 20_000
        val t = SosRestore.restore(countdownRecord(deadline), ctx)
        assertEquals(SosMachine(SosState.Countdown(TriggerSource.NOTIFICATION, deadline), true), t.next)
        // ArmCountdown(aynı bitiş): denetleyici WakeLock'u kalan süre + 15 sn ile alır.
        assertEquals(listOf(ArmCountdown(deadline), ShowAlert, EnsureHost, ScheduleSelfCheck), t.effects)
        assertFalse(t.persist)
    }

    @Test fun overdueByExactlyGraceActivates() {
        val t = SosRestore.restore(countdownRecord(R.NOW_ELAPSED - SosRestore.OVERDUE_GRACE_MS), ctx)
        assertEquals(SosMachine(R.newActive, true), t.next)
        assertEquals(listOf(CancelAlert, EnsureHost, ScheduleSelfCheck, BroadcastStart(R.newActive)), t.effects)
        assertTrue(t.persist)
    }

    @Test fun deadlineEqualToNowActivates() {
        val t = SosRestore.restore(countdownRecord(R.NOW_ELAPSED), ctx)
        assertTrue(t.next.state is SosState.SosActive)
    }

    @Test fun overdueByMoreThanGraceStartsFreshCountdown() {
        val t = SosRestore.restore(countdownRecord(R.NOW_ELAPSED - SosRestore.OVERDUE_GRACE_MS - 1), ctx)
        assertFreshCountdown(t)
    }

    @Test fun differentBootStartsFreshCountdown() {
        // Bitiş gelecekte görünse bile başka açılışın elapsedRealtime'ı anlamsızdır (D6).
        assertFreshCountdown(SosRestore.restore(countdownRecord(R.NOW_ELAPSED + 5_000, boot = R.BOOT - 1), ctx))
    }

    @Test fun unknownBootStartsFreshCountdown() {
        val unknown = MonotonicClock.UNKNOWN_BOOT
        assertFreshCountdown(SosRestore.restore(countdownRecord(R.NOW_ELAPSED + 5_000, boot = unknown), ctx))
        assertFreshCountdown(SosRestore.restore(countdownRecord(R.NOW_ELAPSED + 5_000, boot = null), ctx))
        // Kayıttaki ve şimdiki sayaç ikisi de -1 olsa bile aynı açılış sayılmaz.
        val both = R.ctx().copy(bootCount = unknown)
        assertFreshCountdown(SosRestore.restore(countdownRecord(R.NOW_ELAPSED + 5_000, boot = unknown), both))
    }

    private fun assertFreshCountdown(t: Transition) {
        val fresh = SosState.Countdown(TriggerSource.NOTIFICATION, R.NOW_ELAPSED + R.COUNTDOWN_MS)
        assertEquals(SosMachine(fresh, true), t.next)
        assertEquals(listOf(ArmCountdown(fresh.deadlineElapsedMs), ShowAlert, EnsureHost, ScheduleSelfCheck), t.effects)
        assertTrue(t.persist)
    }

    @Test fun sosActiveRestoreKeepsSessionAndIncrementsSeqPersistedBeforeBroadcast() {
        val t = SosRestore.restore(activeRecord(seq = 9), ctx)
        val expected = SosState.SosActive(sessionId = 0x7777L, seq = 10, startedAtEpochMs = 42L)
        assertEquals(SosMachine(expected, true), t.next)
        // persist = true: denetleyici kaydı BroadcastStart'tan önce yazar (D7).
        assertTrue(t.persist)
        assertEquals(listOf(EnsureHost, ScheduleSelfCheck, BroadcastStart(expected)), t.effects)
    }

    @Test fun sosActiveRestoreAt65535RotatesSession() {
        val t = SosRestore.restore(activeRecord(seq = SosProtocol.UINT16_MAX), ctx)
        val next = t.next.state as SosState.SosActive
        assertEquals(R.NEW_SID, next.sessionId)
        assertEquals(0, next.seq)
        assertEquals(42L, next.startedAtEpochMs)
    }

    @Test fun twoRestoresInARowIncrementTwice() {
        val first = SosRestore.restore(activeRecord(seq = 3), ctx)
        val persisted = PersistedSos.of(first.next, R.BOOT, batteryExemptBaseline = null)
        val second = SosRestore.restore(persisted, ctx)
        assertEquals(5, (second.next.state as SosState.SosActive).seq)
        assertEquals(0x7777L, (second.next.state as SosState.SosActive).sessionId)
    }

    @Test fun standbyFlagIsRestored() {
        val t = SosRestore.restore(activeRecord(seq = 1).copy(standbyEnabled = false), ctx)
        assertFalse(t.next.standbyEnabled)
    }

    @Test fun recordRoundTripsThroughMachine() {
        val c = SosState.Countdown(TriggerSource.SHAKE, R.NOW_ELAPSED + 1_000)
        val p = PersistedSos.of(SosMachine(c, true), R.BOOT, batteryExemptBaseline = true)
        assertEquals(R.BOOT, p.countdownBootCount)
        assertEquals(true, p.batteryExemptBaseline)
        assertEquals(SosMachine(c, true), SosRestore.restore(p, ctx).next)
    }

    /** N5: aralık dışı sessionId/seq bozuk kayıttır → Off; akla yatmayan uzak bitiş → taze geri sayım. */
    @Test fun outOfRangeSessionOrSeqRestoresOff() {
        assertOff(SosRestore.restore(activeRecord(seq = 1, sid = 0L), ctx))
        assertOff(SosRestore.restore(activeRecord(seq = 1, sid = SosProtocol.UINT32_MAX + 1), ctx))
        assertOff(SosRestore.restore(activeRecord(seq = -1), ctx))
        assertOff(SosRestore.restore(activeRecord(seq = SosProtocol.UINT16_MAX + 1), ctx))
        assertTrue(SosRestore.restore(activeRecord(seq = 1, sid = SosProtocol.UINT32_MAX), ctx).next.state is SosState.SosActive)
    }

    @Test fun implausiblyFarDeadlineStartsFreshCountdown() {
        val far = R.NOW_ELAPSED + SosDefaults.COUNTDOWN_MAX_MS + 1
        assertFreshCountdown(SosRestore.restore(countdownRecord(far), ctx))
        val atMax = R.NOW_ELAPSED + SosDefaults.COUNTDOWN_MAX_MS
        assertEquals(atMax, (SosRestore.restore(countdownRecord(atMax), ctx).next.state as SosState.Countdown).deadlineElapsedMs)
    }

    @Test fun everyNonOffRestoreSchedulesSelfCheck() {
        val records = listOf(
            record(PersistedSos.Kind.STANDBY),
            countdownRecord(R.NOW_ELAPSED + 5_000),
            countdownRecord(R.NOW_ELAPSED - 5_000),
            countdownRecord(R.NOW_ELAPSED - 50_000),
            activeRecord(seq = 2),
        )
        for (p in records) assertTrue(p.toString(), ScheduleSelfCheck in SosRestore.restore(p, ctx).effects)
    }

    @Test fun countdownSettingIsClamped() {
        assertEquals(45_000L, clampCountdownMs(null))
        assertEquals(30_000L, clampCountdownMs(1_000L))
        assertEquals(60_000L, clampCountdownMs(600_000L))
        assertEquals(40_000L, clampCountdownMs(40_000L))
    }
}
