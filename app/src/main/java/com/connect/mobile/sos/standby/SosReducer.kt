package com.connect.mobile.sos.standby

import com.connect.mobile.sos.AdvertisingError
import com.connect.mobile.sos.SosEvent
import com.connect.mobile.sos.SosState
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

/**
 * OSP-87 (#4): tasarım §4.2 geçiş tablosunun tek uygulaması (saf; Android yok, saat/rastgelelik
 * [ReduceContext] ile gelir). Durum kuralları FakeSosController.reduce ile aynıdır (K4 sözleşmesi);
 * üstüne yan etkiler, kalıcılık bayrağı ve D19 "yok sayıldı" logu eklenir.
 */
object SosReducer {

    fun reduce(m: SosMachine, e: SosEvent, ctx: ReduceContext): Transition {
        val s = m.state
        return when (e) {
            SosEvent.StartStandby -> startStandby(m, e)
            SosEvent.StopStandby -> stopStandby(m, e)
            is SosEvent.Trigger -> if (s is SosState.Standby) {
                // D17: süre her Trigger'da ayardan okunur (ctx.countdownMs, 30–60 sn'ye kısılmış).
                val countdown = SosState.Countdown(e.source, ctx.nowElapsedMs + ctx.countdownMs)
                changed(m.copy(state = countdown), ArmCountdown(countdown.deadlineElapsedMs), ShowAlert)
            } else {
                // Countdown/SosActive: sayaç sıfırlanmaz, ikinci sayaç açılmaz.
                ignored(m, e)
            }
            SosEvent.ImOk -> if (s is SosState.Countdown) {
                changed(m.copy(state = SosState.Standby), DisarmCountdown, CancelAlert)
            } else {
                ignored(m, e)
            }
            SosEvent.NeedHelp, SosEvent.CountdownExpired -> if (s is SosState.Countdown) {
                expireOrHelp(m, ctx)
            } else {
                ignored(m, e)
            }
            SosEvent.ManualSos -> manualSos(m, e, ctx)
            SosEvent.StopSos -> if (s is SosState.SosActive) {
                if (m.standbyEnabled) {
                    changed(m.copy(state = SosState.Standby), BroadcastStop)
                } else {
                    changed(SosMachine.OFF, BroadcastStop, StopHost, CancelSelfCheck)
                }
            } else {
                ignored(m, e)
            }
            SosEvent.ProfileChanged, SosEvent.Heartbeat -> if (s is SosState.SosActive) {
                val next = SeqPolicy.next(s, ctx.newSessionId)
                changed(m.copy(state = next), BroadcastUpdate(next, heartbeat = e == SosEvent.Heartbeat))
            } else {
                ignored(m, e)
            }
            // Yayın hatası kalıcı tutulmaz (#9 geri yüklemeden sonra yeniden bildirir).
            // OSP-88 Q2 (c): servis yokken D8'in PERMISSION_MISSING'i yayın başladı diye silinmez; diğer
            // hatalar her zaman silinir.
            SosEvent.AdvertisingStarted -> if (s is SosState.SosActive) {
                val keep = s.advertisingError == AdvertisingError.PERMISSION_MISSING && !ctx.hostRunning
                val next = if (keep) s else s.copy(advertisingError = null)
                Transition(m.copy(state = next), emptyList(), persist = false, ignored = false)
            } else {
                ignored(m, e)
            }
            // OSP-88 review R9: servis yokken PERMISSION_MISSING başka bir yayın hatasıyla da ezilmez (yoksa araya
            // giren BLUETOOTH_OFF'tan sonraki AdvertisingStarted, servis hâlâ yokken hatayı silerdi). Servis
            // başlayınca hostStarted siler ve BroadcastStart ister; #9 gerçek hatasını o anda yeniden bildirir.
            is SosEvent.AdvertisingFailed -> if (s is SosState.SosActive) {
                val keep = s.advertisingError == AdvertisingError.PERMISSION_MISSING && !ctx.hostRunning
                val next = if (keep) s else s.copy(advertisingError = e.error)
                Transition(m.copy(state = next), emptyList(), persist = false, ignored = false)
            } else {
                ignored(m, e)
            }
        }
    }

    /**
     * Denetleyicinin kendi zamanlayıcısının belirteci: yalnızca durum hâlâ AYNI bitişli Countdown ise
     * süre dolmuş sayılır; arada ImOk/yeni sayaç geldiyse eski belirteç yok sayılır.
     */
    fun expire(m: SosMachine, deadlineElapsedMs: Long, ctx: ReduceContext): Transition {
        val s = m.state
        return if (s is SosState.Countdown && s.deadlineElapsedMs == deadlineElapsedMs) {
            expireOrHelp(m, ctx)
        } else {
            ignored(m, SosEvent.CountdownExpired)
        }
    }

    /**
     * D8: servis başlatılamadı (izin eksik ya da arka plandan başlatma yasak). Standby/Countdown → Off
     * (nöbet yokken arayüz nöbet var demesin); SosActive aynı kalır, `advertisingError = PERMISSION_MISSING`.
     * Uyarı bildirimini Android bağdaştırıcısı gösterir.
     */
    fun hostFailed(m: SosMachine): Transition = when (val s = m.state) {
        SosState.Off -> Transition(m, emptyList(), persist = false, ignored = true)
        SosState.Standby -> changed(SosMachine.OFF, StopHost, CancelSelfCheck)
        is SosState.Countdown -> changed(SosMachine.OFF, DisarmCountdown, CancelAlert, StopHost, CancelSelfCheck)
        is SosState.SosActive -> Transition(
            m.copy(state = s.copy(advertisingError = AdvertisingError.PERMISSION_MISSING)),
            emptyList(),
            persist = true,
            ignored = false,
        )
    }

    /**
     * Review M2: servis yeniden ön plana geçti. D8'in SosActive'e koyduğu `PERMISSION_MISSING` kalkar
     * (yayın hatası kalıcı tutulmaz: persist yok). Diğer durumlarda etkisiz.
     *
     * OSP-88 Q2 (c): hata silinirken AYNI sessionId ve seq ile `BroadcastStart` da istenir; #9 bunu "yayında
     * olduğundan emin ol" sayar ve set yoksa önbellekteki baytlarla hemen dener (yeni aktivasyon değildir).
     */
    fun hostStarted(m: SosMachine): Transition {
        val s = m.state
        return if (s is SosState.SosActive && s.advertisingError == AdvertisingError.PERMISSION_MISSING) {
            val active = s.copy(advertisingError = null)
            Transition(m.copy(state = active), listOf(BroadcastStart(active)), persist = false, ignored = false)
        } else {
            Transition(m, emptyList(), persist = false, ignored = true)
        }
    }

    private fun startStandby(m: SosMachine, e: SosEvent): Transition = when (m.state) {
        SosState.Off -> changed(
            SosMachine(SosState.Standby, standbyEnabled = true),
            EnsureHost,
            EnsureAlertChannel,
            ScheduleSelfCheck,
        )
        // SosActive: durum aynı, yalnızca "SOS bitince Standby'a dön" kaydedilir.
        // N2: StopSos sonra Standby'a dönebilir; D16 kanal garantisi orada da geçerli olsun.
        is SosState.SosActive ->
            if (!m.standbyEnabled) changed(m.copy(standbyEnabled = true), EnsureAlertChannel) else ignored(m, e)
        // Standby/Countdown: durum değişmez, bayrak açılır (normalde zaten açıktır).
        SosState.Standby, is SosState.Countdown -> ignored(m.copy(standbyEnabled = true), e, persist = !m.standbyEnabled)
    }

    private fun stopStandby(m: SosMachine, e: SosEvent): Transition = when (m.state) {
        SosState.Off -> ignored(m.copy(standbyEnabled = false), e, persist = m.standbyEnabled)
        SosState.Standby -> changed(SosMachine.OFF, StopHost, CancelSelfCheck)
        is SosState.Countdown -> changed(SosMachine.OFF, DisarmCountdown, CancelAlert, StopHost, CancelSelfCheck)
        // SosActive: yayın sürer; yalnızca "sonra Standby'a dön" bilgisi silinir.
        is SosState.SosActive -> if (m.standbyEnabled) changed(m.copy(standbyEnabled = false)) else ignored(m, e)
    }

    private fun manualSos(m: SosMachine, e: SosEvent, ctx: ReduceContext): Transition = when (m.state) {
        // Nöbet kapalıyken de çalışır (#7); servisi başlatır, S kapalı kalır (SOS bitince Off).
        SosState.Off -> {
            val active = activate(ctx)
            changed(m.copy(state = active), EnsureHost, ScheduleSelfCheck, BroadcastStart(active))
        }
        SosState.Standby -> {
            val active = activate(ctx)
            changed(m.copy(state = active), BroadcastStart(active))
        }
        is SosState.Countdown -> {
            val active = activate(ctx)
            changed(m.copy(state = active), DisarmCountdown, CancelAlert, BroadcastStart(active))
        }
        // Aktifken tekrar basmak yeni oturum açmaz.
        is SosState.SosActive -> ignored(m, e)
    }

    /**
     * Countdown → SosActive (NeedHelp, süre doldu). OSP-88 review R1 (a): yayın eşzamansız başladığı için
     * geri sayım WakeLock'u ilk yayın sonucuna kadar tutulur (ekran kilitliyken telefon yayın başlamadan
     * uykuya dalmasın).
     */
    private fun expireOrHelp(m: SosMachine, ctx: ReduceContext): Transition {
        val active = activate(ctx)
        return changed(m.copy(state = active), DisarmCountdownKeepWakeLock, CancelAlert, BroadcastStart(active))
    }

    /** Yeni SOS oturumu: yeni sessionId, seq 0, başlangıç zamanı şimdi (duvar saati, sözleşme gereği). */
    internal fun activate(ctx: ReduceContext): SosState.SosActive = SosState.SosActive(
        sessionId = ctx.newSessionId(),
        seq = SeqPolicy.INITIAL_SEQ,
        startedAtEpochMs = ctx.nowWallMs,
    )

    private fun changed(next: SosMachine, vararg effects: SosEffect) =
        Transition(next, effects.toList(), persist = true, ignored = false)

    private fun ignored(m: SosMachine, e: SosEvent, persist: Boolean = false) =
        Transition(m, listOf(SosEffect.LogIgnored(e, m.state.kind())), persist = persist, ignored = true)
}
