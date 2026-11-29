package com.connect.mobile.sos

/**
 * OSP-84 (#1, K4): afetzede SOS durum makinesinin ortak durumları.
 *
 * Geçişler: Off → Standby → Countdown(kaynak, bitiş) → SosActive. Tek gerçek sahibi #4 nöbetçi servisidir
 * (StateFlow + send); #5 tetikleyicileri, #7 ekranı ve #9 yayın motoru yalnızca [SosController] üzerinden
 * konuşur. Bu PR'da yerine [FakeSosController] durur.
 */
sealed interface SosState {
    /** Nöbetçi servis kapalı, SOS yok. Mod değiştirmeye yalnızca bu durumda izin verilir. */
    data object Off : SosState

    /** Nöbetçi servis açık; sarsıntı (#5) veya resmi deprem bildirimi (#5) bekleniyor. */
    data object Standby : SosState

    /**
     * Tetikleme sonrası "İyiyim / Yardım Lazım" geri sayımı (#4 serviste işletir, #7 gösterir).
     * [deadlineElapsedMs] monoton saattir (SystemClock.elapsedRealtime); duvar saati değişse de kaymaz.
     * Kalan süre = deadlineElapsedMs - şimdiki elapsedRealtime.
     */
    data class Countdown(val source: TriggerSource, val deadlineElapsedMs: Long) : SosState

    /**
     * SOS yayını aktif (#9). [sessionId] her aktivasyonda SecureRandom ile yeni, sıfırdan farklı
     * 32 bitlik anonim kimliktir; [seq] pakete giden seqNum'dur. [startedAtEpochMs] sosDurationMin
     * hesabı için kalıcı başlangıç zamanıdır. [advertisingError] null değilse yayın başlatılamamıştır
     * (#7 kullanıcıya gösterir, #3 hazırlık ekranına yönlendirir).
     */
    data class SosActive(
        val sessionId: Long,
        val seq: Int,
        val startedAtEpochMs: Long,
        val advertisingError: AdvertisingError? = null,
    ) : SosState
}

/** Geri sayımı başlatan kaynak (#5). */
enum class TriggerSource {
    /** İvmeölçer şiddetli sarsıntı algılayıcısı. */
    SHAKE,

    /** Beyaz listeli resmi deprem bildirimi (NotificationListenerService). */
    NOTIFICATION,
}

/** #9 yayın motorunun bildirdiği hata türleri; AdvertisingSetCallback hata kodlarına eşlenir. */
enum class AdvertisingError {
    BLUETOOTH_OFF,
    PERMISSION_MISSING,
    NOT_SUPPORTED,
    DATA_TOO_LARGE,
    TOO_MANY_ADVERTISERS,
    INTERNAL_ERROR,
}
