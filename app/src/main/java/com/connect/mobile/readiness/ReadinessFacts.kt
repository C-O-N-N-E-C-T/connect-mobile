package com.connect.mobile.readiness

/**
 * OSP-86 (#3): hazırlık kararının dayandığı ham gerçekler. Tek Android bağımlı okuma noktası
 * `readiness/system/AndroidReadinessProbe`'dur; buradaki değerler JVM testinde elle kurulur.
 *
 * Nullable alanlarda `null` "okunamadı / ölçülmedi" demektir ve evaluator bunu UNKNOWN'a çevirir
 * (yanlış bir donanım uyarısı ya da çökme yerine).
 *
 * @param sdkInt `Build.VERSION.SDK_INT`; evaluator `Build`'e dokunmaz.
 * @param grantedPermissions [ReadinessPermissions.PROBED] içinden verilmiş olanlar.
 * @param notificationsEnabled `areNotificationsEnabled()`; 33+'da POST_NOTIFICATIONS iznini de yansıtır.
 * @param sosAlertChannelBlocked OSP-86 (D1): SOS uyarı kanalı var ve önemi IMPORTANCE_NONE (kullanıcı
 *   yalnızca bu kanalı kapatmış). Kanal henüz oluşturulmadıysa false.
 * @param notificationListenerEnabled bu paketin bildirim dinleyici erişimi var mı.
 * @param canUseFullScreenIntent 34+'da `canUseFullScreenIntent()`; 34 öncesinde kullanılmaz.
 * @param ignoringBatteryOptimizations `isIgnoringBatteryOptimizations(packageName)`.
 * @param hibernation asenkron okunur; `snapshot()`'ta her zaman [HibernationFact.NOT_READ].
 */
data class ReadinessFacts(
    val sdkInt: Int,
    val grantedPermissions: Set<String>,
    val bluetooth: BluetoothFact,
    val notificationsEnabled: Boolean?,
    val sosAlertChannelBlocked: Boolean?,
    val notificationListenerEnabled: Boolean?,
    val canUseFullScreenIntent: Boolean?,
    val ignoringBatteryOptimizations: Boolean?,
    val hibernation: HibernationFact,
    val device: DeviceInfo,
)

/**
 * Bluetooth donanımı ve radyo durumu. Yayıncı ve çoklu/genişletilmiş yayın yalnızca radyo
 * [RadioState.ON] iken ölçülür (kapalıyken false/null dönerler); aksi halde `null`.
 *
 * @param hasLeFeature `FEATURE_BLUETOOTH_LE`; `null` = okunamadı.
 */
data class BluetoothFact(
    val hasLeFeature: Boolean?,
    val radio: RadioState,
    val advertiserPresent: Boolean? = null,
    val multipleAdvertisementSupported: Boolean? = null,
    val extendedAdvertisingSupported: Boolean? = null,
)

/** `BluetoothAdapter.STATE_*` karşılığı (eşleme probe'dadır). */
enum class RadioState { NO_ADAPTER, OFF, TURNING_ON, ON, TURNING_OFF, UNKNOWN }

/**
 * `PackageManagerCompat.getUnusedAppRestrictionsStatus` sonucu (androidx `UnusedAppRestrictionsConstants`).
 * [NOT_READ]: asenkron sonuç henüz gelmedi.
 */
enum class HibernationFact {
    NOT_READ,
    ERROR,
    FEATURE_NOT_AVAILABLE,
    DISABLED,
    API_30_BACKPORT,
    API_30,
    API_31,
    ;

    companion object {
        /**
         * `UnusedAppRestrictionsConstants` tam sayısını eşler (0 ERROR … 5 API_31; core 1.19.1 bayt kodunda
         * doğrulandı). Bilinmeyen değer [ERROR] olur.
         */
        fun fromConstant(value: Int): HibernationFact = when (value) {
            0 -> ERROR
            1 -> FEATURE_NOT_AVAILABLE
            2 -> DISABLED
            3 -> API_30_BACKPORT
            4 -> API_30
            5 -> API_31
            else -> ERROR
        }
    }
}

/** Cihaz bilgisi (K8 verisi ve üretici ipucu için). */
data class DeviceInfo(
    val manufacturer: String,
    val brand: String,
    val model: String,
    val release: String,
    val sdkInt: Int,
)
