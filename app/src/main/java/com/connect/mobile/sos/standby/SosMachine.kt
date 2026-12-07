package com.connect.mobile.sos.standby

import com.connect.mobile.sos.SosEvent
import com.connect.mobile.sos.SosState

/**
 * OSP-87 (#4): durum makinesinin tam modeli. [standbyEnabled], SOS durdurulunca Standby'a mı Off'a mı
 * dönüleceğini söyler (FakeSosController'daki gizli bayrağın aynısı); kalıcı tutulur.
 */
data class SosMachine(val state: SosState, val standbyEnabled: Boolean) {
    companion object {
        val OFF = SosMachine(SosState.Off, standbyEnabled = false)
    }
}

/**
 * OSP-87: indirgeyicinin istediği yan etkiler (tasarım §3.5). Denetleyici bunları yayından SONRA sırayla
 * çalıştırır; indirgeyici hiçbir yan etki yapmaz.
 */
sealed interface SosEffect {
    /** D19: yok sayılan olay yalnızca debug logcat'e yazılır (olay adı + durum türü, sağlık verisi yok). */
    data class LogIgnored(val event: SosEvent, val stateKind: String) : SosEffect
    data object EnsureHost : SosEffect
    data object StopHost : SosEffect

    /** D16: nöbet başlarken SOS uyarı kanalı oluşturulur (OSP-86 D1 kontrolü kanalı görebilsin). */
    data object EnsureAlertChannel : SosEffect
    data class ArmCountdown(val deadlineElapsedMs: Long) : SosEffect
    data object DisarmCountdown : SosEffect

    /**
     * OSP-88 review R1 (a): geri sayım SÜRE DOLUNCA (ya da NeedHelp ile) SosActive'e geçerken zamanlayıcı
     * kaldırılır ama geri sayım WakeLock'u bırakılmaz: yayıncının ilk sonucuna (`AdvertisingStarted` ya da
     * `AdvertisingFailed`) ya da SosActive'den çıkışa kadar tutulur. Üst sınır kilidin mevcut süreli
     * alınışıdır (kalan süre + 15 sn); daha uzun kilit alınmaz, SosActive boyunca kilit yoktur (D18).
     */
    data object DisarmCountdownKeepWakeLock : SosEffect
    data object ShowAlert : SosEffect
    data object CancelAlert : SosEffect
    data class BroadcastStart(val active: SosState.SosActive) : SosEffect
    /** @param heartbeat OSP-88 R12: güncellemeyi #9'un kalp atışı doğurdu (yayıncı günlüğü doğru etiketlesin). */
    data class BroadcastUpdate(val active: SosState.SosActive, val heartbeat: Boolean = false) : SosEffect
    data object BroadcastStop : SosEffect
    data object ScheduleSelfCheck : SosEffect
    data object CancelSelfCheck : SosEffect
}

/**
 * Saf indirgeyicinin girdisi: o anki saatler ve ayar. [newSessionId] yalnızca yeni oturum gerektiğinde
 * çağrılır (sessionId üreteci tembel; FakeSosController ile aynı rastgele sayı sırası).
 *
 * @param hostRunning OSP-88 Q2 (c): nöbetçi servis şu an çalışıyor mu; servis yokken `AdvertisingStarted`
 *   D8'in `PERMISSION_MISSING`'ini silmez.
 */
data class ReduceContext(
    val nowElapsedMs: Long,
    val nowWallMs: Long,
    val bootCount: Int,
    val countdownMs: Long,
    val newSessionId: () -> Long,
    val hostRunning: Boolean,
)

/**
 * Bir geçişin sonucu.
 *
 * @param persist kayıt değişti; yayından ÖNCE yazılmalı (D3).
 * @param ignored olay bu durumda geçersizdi (D19: yalnızca loglanır).
 */
data class Transition(
    val next: SosMachine,
    val effects: List<SosEffect>,
    val persist: Boolean,
    val ignored: Boolean,
)

/** Log ve kayıt için durum türü adı (sağlık verisi, sessionId vb. içermez). */
fun SosState.kind(): String = when (this) {
    SosState.Off -> "Off"
    SosState.Standby -> "Standby"
    is SosState.Countdown -> "Countdown"
    is SosState.SosActive -> "SosActive"
}

/** Log için olay adı (veri taşımaz; R8 sınıf adlarını değiştirse de okunur kalır). */
fun SosEvent.name(): String = when (this) {
    SosEvent.StartStandby -> "StartStandby"
    SosEvent.StopStandby -> "StopStandby"
    is SosEvent.Trigger -> "Trigger(${source.name})"
    SosEvent.ImOk -> "ImOk"
    SosEvent.NeedHelp -> "NeedHelp"
    SosEvent.ManualSos -> "ManualSos"
    SosEvent.StopSos -> "StopSos"
    SosEvent.ProfileChanged -> "ProfileChanged"
    SosEvent.Heartbeat -> "Heartbeat"
    SosEvent.CountdownExpired -> "CountdownExpired"
    SosEvent.AdvertisingStarted -> "AdvertisingStarted"
    is SosEvent.AdvertisingFailed -> "AdvertisingFailed(${error.name})"
}
