package com.connect.mobile.readiness

/**
 * OSP-86 (#3): hazırlık listesinin kullandığı izin adları ve API eşikleri. Saf paket `android.Manifest`
 * ve `Build.VERSION_CODES`'u import etmediği için değerler burada string/int sabit olarak tutulur.
 */
object ReadinessPermissions {
    const val BLUETOOTH_ADVERTISE = "android.permission.BLUETOOTH_ADVERTISE"
    const val BLUETOOTH_SCAN = "android.permission.BLUETOOTH_SCAN"
    const val BLUETOOTH_CONNECT = "android.permission.BLUETOOTH_CONNECT"
    const val ACCESS_FINE_LOCATION = "android.permission.ACCESS_FINE_LOCATION"
    const val POST_NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"

    /** Android 12+ Bluetooth çalışma zamanı izinleri ("Yakındaki cihazlar" grubu, tek diyalog). */
    val BLUETOOTH_RUNTIME: List<String> = listOf(BLUETOOTH_ADVERTISE, BLUETOOTH_SCAN, BLUETOOTH_CONNECT)

    /** Probe'un her okumada kontrol ettiği izinlerin tamamı. */
    val PROBED: List<String> = BLUETOOTH_RUNTIME + listOf(ACCESS_FINE_LOCATION, POST_NOTIFICATIONS)

    /** Android 11 (R): dinleyici ayrıntı sayfası; eski konum tabanlı BLE izni bu sürüme kadar geçerli. */
    const val SDK_R = 30

    /** Android 12 (S): Bluetooth çalışma zamanı izinleri; konum izni artık gerekmez (neverForLocation). */
    const val SDK_S = 31

    /** Android 13 (TIRAMISU): POST_NOTIFICATIONS çalışma zamanı izni. */
    const val SDK_TIRAMISU = 33

    /** Android 14: tam ekran intent kullanıcı iznine bağlı (`ui/sos` ile aynı eşik, saf paket için tekrarlandı). */
    const val FULL_SCREEN_INTENT_RUNTIME_SDK = 34

    /**
     * OSP-86 (D1): "İyi misiniz?" uyarısının bildirim kanalı. `ui/sos/SosAlertNotifier.CHANNEL_ID` ile aynı
     * olmalı (saf paket `ui/sos`'u import etmez; eşitlik testte denetlenir).
     */
    const val SOS_ALERT_CHANNEL_ID = "sos_alerts"
}
