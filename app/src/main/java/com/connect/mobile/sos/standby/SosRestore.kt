package com.connect.mobile.sos.standby

import com.connect.mobile.auth.grant.MonotonicClock
import com.connect.mobile.sos.SosState
import com.connect.mobile.sos.standby.SosEffect.ArmCountdown
import com.connect.mobile.sos.standby.SosEffect.BroadcastStart
import com.connect.mobile.sos.standby.SosEffect.CancelAlert
import com.connect.mobile.sos.standby.SosEffect.EnsureAlertChannel
import com.connect.mobile.sos.standby.SosEffect.EnsureHost
import com.connect.mobile.sos.standby.SosEffect.ScheduleSelfCheck
import com.connect.mobile.sos.standby.SosEffect.ShowAlert

/**
 * OSP-87 (#4): süreç başında kalıcı kayıttan geri yükleme kuralları (tasarım §4.4, D5–D7, D11).
 * Saf; dönen geçiş Off'tan başlar. `persist = true` ise yeni kayıt yan etkilerden (ör. BroadcastStart)
 * ÖNCE yazılmalıdır (D7).
 */
object SosRestore {
    /** D5: aynı açılışta süresi en çok bu kadar geçmiş geri sayım hemen SOS'a döner. */
    const val OVERDUE_GRACE_MS = 10_000L

    fun restore(p: PersistedSos?, ctx: ReduceContext): Transition {
        if (p == null || p.schemaVersion != PersistedSos.SCHEMA_VERSION) return off()
        return when (p.kind) {
            PersistedSos.Kind.OFF -> off()
            PersistedSos.Kind.STANDBY -> Transition(
                SosMachine(SosState.Standby, standbyEnabled = true),
                listOf(EnsureHost, EnsureAlertChannel, ScheduleSelfCheck),
                persist = false,
                ignored = false,
            )
            PersistedSos.Kind.COUNTDOWN -> countdown(p, ctx)
            PersistedSos.Kind.SOS_ACTIVE -> sosActive(p, ctx)
        }
    }

    private fun countdown(p: PersistedSos, ctx: ReduceContext): Transition {
        val source = p.countdownSource ?: return off()
        val deadline = p.countdownDeadlineElapsedMs ?: return off()
        val sameBoot = p.countdownBootCount != null &&
            p.countdownBootCount != MonotonicClock.UNKNOWN_BOOT &&
            p.countdownBootCount == ctx.bootCount
        if (sameBoot && deadline > ctx.nowElapsedMs) {
            // Aynı bitiş: kalan süre kadar (+15 sn) WakeLock, uyarı yeniden gösterilir.
            return Transition(
                SosMachine(SosState.Countdown(source, deadline), p.standbyEnabled),
                listOf(ArmCountdown(deadline), ShowAlert, EnsureHost),
                persist = false,
                ignored = false,
            )
        }
        if (sameBoot && ctx.nowElapsedMs - deadline <= OVERDUE_GRACE_MS) {
            val active = SosReducer.activate(ctx)
            return Transition(
                SosMachine(active, p.standbyEnabled),
                listOf(CancelAlert, EnsureHost, BroadcastStart(active)),
                persist = true,
                ignored = false,
            )
        }
        // D5 (> 10 sn gecikme) ve D6 (başka/bilinmeyen açılış): yeni ve tam bir geri sayım.
        val fresh = SosState.Countdown(source, ctx.nowElapsedMs + ctx.countdownMs)
        return Transition(
            SosMachine(fresh, p.standbyEnabled),
            listOf(ArmCountdown(fresh.deadlineElapsedMs), ShowAlert, EnsureHost),
            persist = true,
            ignored = false,
        )
    }

    private fun sosActive(p: PersistedSos, ctx: ReduceContext): Transition {
        val restored = SosState.SosActive(
            sessionId = p.sessionId ?: return off(),
            seq = p.seq ?: return off(),
            startedAtEpochMs = p.startedAtEpochMs ?: return off(),
        )
        // D7: aynı sessionId, seq + 1 (65535'te D11 ile yeni oturum); yayından önce yazılır.
        val next = SeqPolicy.onRestore(restored, ctx.newSessionId)
        return Transition(
            SosMachine(next, p.standbyEnabled),
            listOf(EnsureHost, BroadcastStart(next)),
            persist = true,
            ignored = false,
        )
    }

    private fun off() = Transition(SosMachine.OFF, emptyList(), persist = false, ignored = false)
}
