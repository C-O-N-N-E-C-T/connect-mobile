package com.connect.mobile.ui.sos

/**
 * OSP-92 (#7, AC): kilit ekranındaki SOS uyarısını nasıl göstereceğimizin kararı.
 */
enum class SosAlertDelivery {
    /** Tam ekran intent: uyarı ekranı doğrudan açılır. */
    FULL_SCREEN_INTENT,

    /** Yüksek öncelikli bildirim: tam ekran izni yoksa kullanıcı bildirime dokunarak açar. */
    HIGH_PRIORITY_NOTIFICATION,
}

/** Android 14 (API 34) ile tam ekran intent izni kullanıcıya bağlandı; öncesinde kurulumda verilir. */
const val FULL_SCREEN_INTENT_RUNTIME_SDK = 34

/**
 * Saf karar: API 34+ ve tam ekran izni yoksa yüksek öncelikli bildirim; aksi halde tam ekran intent.
 * JVM'de test edilebilmesi için SDK sürümü ve izin durumu parametre olarak alınır.
 */
fun chooseSosAlertDelivery(sdkInt: Int, canUseFullScreenIntent: Boolean): SosAlertDelivery =
    if (sdkInt >= FULL_SCREEN_INTENT_RUNTIME_SDK && !canUseFullScreenIntent) {
        SosAlertDelivery.HIGH_PRIORITY_NOTIFICATION
    } else {
        SosAlertDelivery.FULL_SCREEN_INTENT
    }
