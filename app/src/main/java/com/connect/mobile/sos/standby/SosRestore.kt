package com.connect.mobile.sos.standby

import com.connect.mobile.auth.grant.MonotonicClock
import com.connect.mobile.protocol.SosProtocol
import com.connect.mobile.sos.SosDefaults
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
 * Off olmayan her geri yükleme öz denetimi de planlar (KEEP: zaten planlıysa etkisiz).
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
        // N5: bitiş en çok bir tam geri sayım ileride olabilir; daha uzağı bozuk kayıttır (çok uzun WakeLock
        // olmasın), taze geri sayım gibi ele alınır.
        val plausible = deadline <= ctx.nowElapsedMs + SosDefaults.COUNTDOWN_MAX_MS
        if (sameBoot && plausible && deadline > ctx.nowElapsedMs) {
            // Aynı bitiş: kalan süre kadar (+15 sn) WakeLock, uyarı yeniden gösterilir.
            return Transition(
                SosMachine(SosState.Countdown(source, deadline), p.standbyEnabled),
                listOf(ArmCountdown(deadline), ShowAlert, EnsureHost, ScheduleSelfCheck),
                persist = false,
                ignored = false,
            )
        }
        if (sameBoot && plausible && ctx.nowElapsedMs - deadline <= OVERDUE_GRACE_MS) {
            val active = SosReducer.activate(ctx)
            return Transition(
                SosMachine(active, p.standbyEnabled),
                listOf(CancelAlert, EnsureHost, ScheduleSelfCheck, BroadcastStart(active)),
                persist = true,
                ignored = false,
            )
        }
        // D5 (> 10 sn gecikme), D6 (başka/bilinmeyen açılış) ve N5 (akla yatmayan bitiş): yeni ve tam bir geri sayım.
        val fresh = SosState.Countdown(source, ctx.nowElapsedMs + ctx.countdownMs)
        return Transition(
            SosMachine(fresh, p.standbyEnabled),
            listOf(ArmCountdown(fresh.deadlineElapsedMs), ShowAlert, EnsureHost, ScheduleSelfCheck),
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
        // N5: aralık dışı değer bozuk kayıttır (OSP-88'in SosPacket doğrulaması BroadcastStart'ta patlamasın).
        if (restored.sessionId !in 1L..SosProtocol.UINT32_MAX || restored.seq !in 0..SosProtocol.UINT16_MAX) return off()
        // D7: aynı sessionId, seq + 1 (65535'te D11 ile yeni oturum); yayından önce yazılır.
        val next = SeqPolicy.onRestore(restored, ctx.newSessionId)
        return Transition(
            SosMachine(next, p.standbyEnabled),
            listOf(EnsureHost, ScheduleSelfCheck, BroadcastStart(next)),
            persist = true,
            ignored = false,
        )
    }

    private fun off() = Transition(SosMachine.OFF, emptyList(), persist = false, ignored = false)
}
