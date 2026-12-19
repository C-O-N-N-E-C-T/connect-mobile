package com.connect.mobile.relay

/**
 * OSP-103 (S6-4): denetleyicinin telefondan okuduğu gerçekler. Android karşılığı relay/system/AndroidRelayEnvironment'tır;
 * relay/ çekirdeği saf kalsın diye (RelayPurityTest) okuyucu sınıflar yerine bu kapı kullanılır. Hiçbir yöntem istisna
 * atmaz ve bloklamaz.
 */
interface RelayEnvironment {
    /** Bu telefonun KENDİ pil yüzdesi (ACTION_BATTERY_CHANGED değeri); okunamazsa null. */
    fun batteryPct(): Int?

    fun bluetoothOn(): Boolean

    /** Aktarıcının zorunlu izinlerinin hepsi verili mi. */
    fun permissionsGranted(): Boolean

    /** Pil ve Bluetooth değişikliklerini bildirir; dönen nesne kapatılınca alıcılar kalkar. */
    fun observe(onBattery: (Int?) -> Unit, onBluetooth: (Boolean) -> Unit): AutoCloseable
}
