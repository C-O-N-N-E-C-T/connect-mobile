package com.connect.mobile.relay

import com.connect.mobile.mode.AppMode
import com.connect.mobile.sos.SosState
import kotlinx.coroutines.flow.StateFlow

/**
 * OSP-100 (S6-1): aktarıcı (relay) modunun ortak arayüzü. "Önce sözleşme + sahte" deseni (OSP-84 ile aynı):
 * arayüz (S6-5) bugünden [FakeRelayController] ile geliştirilir; gerçek denetleyici (S6-4) geldiğinde arayüz
 * değişmeden yerine takılır.
 *
 * Tüm girdiler (kullanıcı anahtarı, rıza, pil, Bluetooth, izin, kendi SOS'u, mod) [RelayEvent] olarak gelir;
 * çıktı tek bir [RelayState] akışıdır. Böylece kararlar tek yerde verilir ve JVM'de test edilir.
 */
interface RelayController {
    /** Anlık aktarıcı durumu; UI collectAsStateWithLifecycle ile izler. */
    val state: StateFlow<RelayState>

    /** Olayı işler. Bloklamaz, her iş parçacığından çağrılabilir; geçersiz geçişler yok sayılır. */
    fun send(event: RelayEvent)
}

/** Aktarıcının durumu. Bayrak/sayaç dışında kurbanın hiçbir verisi (gövde baytları) burada tutulmaz. */
sealed interface RelayState {
    /** Kullanıcı anahtarı kapalı ya da rıza yok: tarama ve yayın yapılmaz. */
    data object Off : RelayState

    /** Açılıyor: ön koşullar (pil, Bluetooth, izin) denetleniyor, servis başlatılıyor. */
    data object Starting : RelayState

    /**
     * Aktarım sürüyor. [forwardedCycles] başlatılan iletme döngüsü, [duplicates] yinelenen (zaten görülmüş)
     * paket, [dropped] iletilmeden düşürülen paket sayısıdır. Sayaçlar yalnızca bilgi amaçlıdır (S6-5 ekranı).
     */
    data class Active(val forwardedCycles: Int, val duplicates: Int, val dropped: Int) : RelayState

    /**
     * Geçici olarak askıda: kullanıcı aktarımı açık bıraktı ama bir koşul sağlanmıyor. Koşul düzelince
     * (ör. pil %20'ye çıkınca, K5) gerçek denetleyici kendiliğinden devam eder. [batteryPct] cihazın KENDİ
     * pilidir (bilinmiyorsa null); kurbanın pil baytı değildir.
     */
    data class Suspended(val reason: SuspendReason, val batteryPct: Int?) : RelayState
}

/** Askıya alma nedenleri; relay_log.jsonl "suspend" olayındaki why alanına eşlenir (§6.4). */
enum class SuspendReason {
    /** Pil %15'in altına düştü (FR-RL-02). */
    BATTERY_LOW,

    /** Pil okunamadı; güvenli yön olarak aktarım yapılmaz (K17). */
    BATTERY_UNKNOWN,

    /** Bluetooth kapalı. */
    BLUETOOTH_OFF,

    /** Tarama/yayın izni geri alındı. */
    PERMISSION_MISSING,

    /** Cihazın kendi SOS'u (geri sayım veya aktif yayın) başladı; tek yayın yuvası ona ayrılır (K4). */
    OWN_SOS,

    /** Yayın (advertiser) hata verdi. */
    ADVERTISER_ERROR,

    /** Tarama (scanner) hata verdi. */
    SCANNER_ERROR,
}

/** Denetleyiciye gelen olaylar. Durum makinesi yalnızca bunlarla ilerler. */
sealed interface RelayEvent {
    /** Kullanıcı aktarıcı anahtarını açtı (rıza alınmış olmalı; rıza akışı S6-4/S6-5). */
    data object Enable : RelayEvent

    /** Kullanıcı aktarıcı anahtarını kapattı. */
    data object Disable : RelayEvent

    /** Kullanıcı aktarıcı rızasını geri çekti; aktarım hemen durur. */
    data object ConsentWithdrawn : RelayEvent

    /** Cihazın kendi pil yüzdesi; okunamazsa null. */
    data class Battery(val pct: Int?) : RelayEvent

    /** Bluetooth radyosu açık/kapalı. */
    data class Bluetooth(val on: Boolean) : RelayEvent

    /** Gerekli Bluetooth izinleri verili mi. */
    data class Permissions(val granted: Boolean) : RelayEvent

    /** Cihazın kendi SOS durum makinesindeki değişiklik (K4: Countdown/SosActive'de aktarım durur). */
    data class Sos(val state: SosState) : RelayEvent

    /** Uygulama modu değişti (K3: yalnızca afetzede modunda aktarım yapılır). */
    data class ModeChanged(val mode: AppMode) : RelayEvent
}
