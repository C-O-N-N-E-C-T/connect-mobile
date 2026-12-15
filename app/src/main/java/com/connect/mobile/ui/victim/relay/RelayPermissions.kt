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

    /** Eksik olan yalnızca bildirim izni mi (durum metni "bildirim izni gerekli" olur). */
    fun onlyNotificationsMissing(missing: Collection<String>): Boolean =
        missing.isNotEmpty() && missing.all { it == ReadinessPermissions.POST_NOTIFICATIONS }

    /**
     * Reddedilen bir izin kalıcı ret mi ("Ayarları aç")? `shouldShowRequestPermissionRationale` tek başına
     * ayırt edemez: ilk diyalog geri tuşuyla kapatılınca da, kalıcı retten sonra da false döner.
     *
     * - Sonra true: sistem yine soracak, kalıcı değil.
     * - Önce true, sonra false: kullanıcı ikinci kez reddetti, sistem artık sormaz.
     * - Önce ve sonra false: bu ekranda daha önce istenmediyse ilk istek sayılır (ilk diyalog geri tuşuyla
     *   kapatıldı olabilir), kalıcı değil. Daha önce de istendiyse kalıcı sayılır. Bilinen sınır: diyalog art
     *   arda iki kez geri tuşuyla kapatılırsa "Ayarları aç" çıkar; oradan da izin verilebilir.
     */
    fun isPermanentlyDenied(rationaleBefore: Boolean, rationaleAfter: Boolean, askedBefore: Boolean): Boolean =
        !rationaleAfter && (rationaleBefore || askedBefore)
}
