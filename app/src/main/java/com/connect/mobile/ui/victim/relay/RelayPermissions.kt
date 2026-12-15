package com.connect.mobile.ui.victim.relay

import com.connect.mobile.readiness.ReadinessPermissions

/**
 * OSP-104 (S6-5, AC-S6-5.7): aktarıcı modunun istediği çalışma zamanı izinleri. Manifest'e yeni izin
 * eklenmez; hepsi OSP-86/88/89'dan beri tanımlıdır ve [ReadinessPermissions]'taki adlar kullanılır.
 *
 * - API 31+: tarama + yayın + bağlantı ("Yakındaki cihazlar", tek diyalog).
 * - API ≤ 30: BLE taraması için ACCESS_FINE_LOCATION.
 * - API 33+: ön plan servis bildirimi için POST_NOTIFICATIONS.
 */
object RelayPermissions {
    fun required(sdkInt: Int): List<String> = buildList {
        if (sdkInt >= ReadinessPermissions.SDK_S) {
            addAll(ReadinessPermissions.BLUETOOTH_RUNTIME)
        } else {
            add(ReadinessPermissions.ACCESS_FINE_LOCATION)
        }
        if (sdkInt >= ReadinessPermissions.SDK_TIRAMISU) add(ReadinessPermissions.POST_NOTIFICATIONS)
    }

    /** [granted] içinde olmayan zorunlu izinler, istek sırasıyla. */
    fun missing(sdkInt: Int, granted: Set<String>): List<String> = required(sdkInt).filterNot { it in granted }
}
