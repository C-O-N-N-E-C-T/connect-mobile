package com.connect.mobile.sos.standby

import com.connect.mobile.readiness.ReadinessItemId
import com.connect.mobile.sos.SosState
import java.io.IOException

// OSP-87 (#4): denetleyicinin dış dünyaya açılan kapıları (tasarım §6.1). Gerçekleri
// `sos/standby/system/` (Android) ve `sos/broadcast/` altındadır; testlerde sahteleri kullanılır.

/** D2, D3: kalıcı SOS kaydı. */
interface SosStateStore {
    /**
     * D2: süreç başında en çok [timeoutMs] bekleyen senkron okuma. Süre dolarsa, kayıt yoksa ya da
     * okunamazsa null döner (asla istisna atmaz).
     */
    fun readBlocking(timeoutMs: Long): PersistedSos?

    /** Süresiz okuma; [readBlocking] null döndüyse denetleyici geç gelen kaydı bununla alır. */
    @Throws(IOException::class)
    suspend fun read(): PersistedSos?

    /** D3: tek atomik yazma; başarısızlıkta IOException (denetleyici bellekte sürer ve yeniden dener). */
    @Throws(IOException::class)
    suspend fun write(record: PersistedSos)
}

/** D17: geri sayım süresi; her zaman SosDefaults MIN..MAX aralığına kısılmış. */
fun interface CountdownSettings {
    fun countdownMs(): Long
}

/** Ön plan servisinin (barındırıcı) başlatma sonucu. */
sealed interface HostStart {
    data object Started : HostStart

    /** `SERVICE_START` kapısı engelledi (ör. BT izni geri alındı). */
    data class Blocked(val missing: Set<ReadinessItemId>) : HostStart

    /** Sistem başlatmaya izin vermedi (arka plandan FGS yasağı, SecurityException); [reason] istisna türü. */
    data class NotAllowed(val reason: String) : HostStart
}

/** Nöbetçi ön plan servisi (§3.6). */
interface StandbyHost {
    fun ensureRunning(): HostStart
    fun stop()
    fun isRunning(): Boolean
}

/** D18: yalnızca Countdown'da tutulan, süre sınırlı PARTIAL_WAKE_LOCK. */
interface CountdownWakeLock {
    fun acquire(timeoutMs: Long)
    fun release()
}

/** D16: #7'nin "İyi misiniz?" uyarısı (SosAlertNotifier). */
interface CountdownAlert {
    fun ensureChannel()
    fun show()
    fun cancel()
}

/** D12: #9 / OSP-88 BLE yayın motoru; OSP-88'de BleSosBroadcaster uygular. */
interface SosBroadcaster {
    fun start(active: SosState.SosActive)
    fun update(active: SosState.SosActive)
    fun stop()

    /**
     * OSP-88 review R12: #9'un kendi kalp atışının yol açtığı güncelleme (D9). Yalnızca yayın günlüğündeki
     * `hb`/`late` etiketi ve K5 yeniden deneme noktası için ayrıdır; varsayılanı [update].
     */
    fun heartbeatUpdate(active: SosState.SosActive) = update(active)
}

/**
 * D8/D13: tek `standby_health` uyarısı (Android tarafı bildirimi gösterir). Denetleyici çağırır; böylece
 * uyarı yalnızca Off olmayan bir durum servisini kaybettiğinde gösterilir (review N4).
 */
interface HealthAlerts {
    /** D8 uygulandı: nöbet/SOS servisi başlatılamadı. Gösterilen diğer nedenler korunur. */
    fun hostFailed(result: HostStart)

    /** Kullanıcı nöbeti/SOS'u kapattı: artık geçerli olmayan nedenler kaldırılır (review N6). */
    fun standbyEnded()

    companion object {
        val NONE = object : HealthAlerts {
            override fun hostFailed(result: HostStart) = Unit
            override fun standbyEnded() = Unit
        }
    }
}

/** D13, D14: periyodik öz denetim işi. */
interface SelfCheckScheduler {
    fun schedule()
    fun cancel()

    companion object {
        /** 87.5'e kadar ve testlerde: hiçbir şey planlamaz. */
        val NONE = object : SelfCheckScheduler {
            override fun schedule() = Unit
            override fun cancel() = Unit
        }
    }
}
