package com.connect.mobile.sos

/**
 * OSP-84 (#1, K4): [SosController.send] ile gönderilen olaylar. Geçersiz bir geçişe yol açan olay
 * sessizce yok sayılır (istisna yok); böylece yarışan kaynaklar (ör. aynı anda iki sarsıntı) güvenlidir.
 */
sealed interface SosEvent {
    /**
     * Off → Standby. Diğer durumlarda durum değişmez; yalnızca SOS durdurulunca Standby'a dönüleceği
     * kaydedilir. Gönderen: #4 (kullanıcı nöbetçi servisi açınca, #3 izinleri doğrulandıktan sonra).
     */
    data object StartStandby : SosEvent

    /**
     * Standby → Off, Countdown → Off (geri sayım iptal). SosActive'de yayın sürer, yalnızca "sonra
     * Standby'a dön" bilgisi silinir. Gönderen: #4 (kullanıcı nöbetçiyi kapatınca).
     */
    data object StopStandby : SosEvent

    /**
     * Yalnızca Standby'da Countdown başlatır; Countdown/SosActive'de yok sayılır, böylece tekrarlanan
     * sarsıntı sayacı sıfırlamaz ve ikinci sayaç açılmaz. Gönderen: #5.
     */
    data class Trigger(val source: TriggerSource) : SosEvent

    /** "İyiyim": Countdown → Standby. Gönderen: #7. */
    data object ImOk : SosEvent

    /** "Yardım Lazım": Countdown → SosActive (süre beklenmez). Gönderen: #7. */
    data object NeedHelp : SosEvent

    /** Tek dokunuşlu manuel SOS: Off/Standby/Countdown → SosActive (nöbetçi kapalıyken de). Gönderen: #7. */
    data object ManualSos : SosEvent

    /** "Yayını Durdur": SosActive → Standby (nöbetçi önceden açıksa) ya da Off. Gönderen: #7. */
    data object StopSos : SosEvent

    /**
     * Kişi sayısı/rıza/sağlık değişti: SosActive'de seq + 1 (K2 donuk paket kuralı). Gönderen: #6;
     * seq artırma yetkisi yine #4'tedir.
     */
    data object ProfileChanged : SosEvent

    /** 5-min heartbeat: seq+1 in SosActive only, ignored elsewhere. Sender: #9. */
    data object Heartbeat : SosEvent

    /** Geri sayım doldu: Countdown → SosActive. Gönderen: #4'ün kendi zamanlayıcısı. */
    data object CountdownExpired : SosEvent

    /** Yayın başladı: SosActive'deki hata temizlenir. Gönderen: #9. */
    data object AdvertisingStarted : SosEvent

    /** Yayın başlatılamadı: SosActive.advertisingError ayarlanır. Gönderen: #9. */
    data class AdvertisingFailed(val error: AdvertisingError) : SosEvent
}
