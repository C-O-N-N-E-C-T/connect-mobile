package com.connect.mobile.sos

import kotlinx.coroutines.flow.StateFlow

/**
 * OSP-84 (#1, K4): afetzede SOS durum makinesinin ortak arayüzü.
 *
 * Gerçek uygulama #4 nöbetçi ön plan servisindedir (durumu ve seqNum'u DataStore'da kalıcı tutar,
 * geri sayımı WakeLock ile serviste işletir). UI (#7) ve #6 bu PR'daki [FakeSosController] ile ilk
 * günden geliştirilebilir; arayüz değişmeden gerçek servise geçilir.
 */
interface SosController {
    /**
     * Anlık durum; UI collectAsStateWithLifecycle ile izler.
     *
     * Sözleşme (#4 için zorunlu): state, kalıcı durum (DataStore'daki aktif SOS, sessionId, seq) yüklendikten
     * sonra GERÇEK değeri yayınlamalıdır. Geri yükleme asenkron ise mümkünse yükleme bitmeden geçici bir Off
     * yayınlanmamalı (ör. ilk değer okunana kadar beklenmeli veya ilk değer senkron okunmalı). Geçici Off
     * yayınlanırsa AppModeViewModel kayıtlı modu (Kurtarıcı dahil) açar, ardından gelen SosActive/Standby/
     * Countdown ile Afetzede moduna geçer; yani güvenlidir ama ekran bir an yanlış modda görünebilir.
     * TODO(#4): Eren — gerçek serviste bu sözleşmeye uyulacak ve bir test ile doğrulanacak.
     */
    val state: StateFlow<SosState>

    /**
     * Olayı işler. Bloklamaz, her iş parçacığından güvenle çağrılabilir; geçersiz geçişler yok sayılır.
     */
    fun send(event: SosEvent)
}

/** Ortak varsayılan süreler (#4 ayarlanabilir yapar; #9 heartbeat için kullanır). */
object SosDefaults {
    /** Varsayılan geri sayım (kart #4: 45 sn). */
    const val COUNTDOWN_DEFAULT_MS: Long = 45_000L

    /** Ayarlanabilir geri sayım alt sınırı (30 sn). */
    const val COUNTDOWN_MIN_MS: Long = 30_000L

    /** Ayarlanabilir geri sayım üst sınırı (60 sn). */
    const val COUNTDOWN_MAX_MS: Long = 60_000L
}
