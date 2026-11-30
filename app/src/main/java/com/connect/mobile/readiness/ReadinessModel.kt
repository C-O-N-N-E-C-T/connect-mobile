package com.connect.mobile.readiness

/** OSP-86 (#3): kontrol listesi maddeleri; sıra ekrandaki sıradır. */
enum class ReadinessItemId {
    BLUETOOTH_PERMISSIONS,
    BLUETOOTH_RADIO,
    LOCATION,
    NOTIFICATIONS,
    NOTIFICATION_LISTENER,
    FULL_SCREEN_INTENT,
    BATTERY_OPTIMIZATION,
    BLE_ADVERTISER,
    APP_HIBERNATION,
    MICROPHONE,
}

enum class ReadinessStatus { READY, MISSING, WARNING, NOT_APPLICABLE, UNKNOWN, DEFERRED }

/**
 * Satır açıklamasının varyantı. UI `id + detail` → string kaynağı eşlemesini yapar; saf katman `R`'ye
 * dokunmaz.
 */
enum class ItemDetail {
    DEFAULT,

    /** Bu Android sürümünde izin kurulumda verilir (BT izinleri 26–30). */
    INSTALL_TIME,

    /** Cihazda Bluetooth adaptörü yok. */
    NO_ADAPTER,

    /** Konum 26–30: gerçek madde. */
    LOCATION_LEGACY,

    /** Konum 31+: gerekmez. */
    LOCATION_NOT_APPLICABLE,
    ADVERTISER_READY,

    /** Karar 2: adaptör/LE özelliği yok ya da radyo açıkken yayıncı `null` (engeller). */
    ADVERTISER_UNSUPPORTED,

    /** Karar 2: yayıncı var ama çoklu yayın false (yumuşak uyarı, engellemez). */
    ADVERTISER_UNCERTAIN,

    /** Ölçmek için radyonun açık olması gerekir. */
    RADIO_OFF,

    /** Radyo açık (ya da durumu okunamadı) ama yayın desteği bu telefonda okunamadı. */
    ADVERTISER_UNREADABLE,

    /** OSP-86 (D1): uygulama bildirimleri açık ama SOS uyarı kanalı kapatılmış (engeller). */
    SOS_CHANNEL_OFF,
}

/** Nöbet kapısının amacı (§3.3). */
enum class GatePurpose {
    /** Kullanıcı "Nöbeti başlat"a bastı (UI). */
    USER_START,

    /** OSP-87 servisi `startForeground`'dan önce (UI'sız). */
    SERVICE_START,
}

/**
 * Bir eylemin saf hedefi. UI katmanı ([com.connect.mobile.ui.readiness]) bunu sıralı Intent listesine
 * çevirir ve açılamayanı atlayıp sonrakini dener.
 */
enum class SettingsTarget {
    APP_DETAILS,
    BLUETOOTH_ENABLE_REQUEST,
    BLUETOOTH_SETTINGS,
    APP_NOTIFICATION_SETTINGS,

    /** OSP-86 (D1): SOS uyarı kanalının kendi ayar sayfası. */
    SOS_ALERT_CHANNEL_SETTINGS,
    NOTIFICATION_LISTENER_DETAIL,
    NOTIFICATION_LISTENER_SETTINGS,
    MANAGE_FULL_SCREEN_INTENT,
    REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
    MANAGE_UNUSED_APP_RESTRICTIONS,
}

sealed interface ReadinessAction {
    /** Çalışma zamanı izinlerini tek diyalogla iste. */
    data class RequestPermissions(val permissions: List<String>) : ReadinessAction

    /** Sistem ayar sayfasını aç (hedef zinciri UI'da). */
    data class OpenSettings(val target: SettingsTarget) : ReadinessAction

    data object None : ReadinessAction
}

/**
 * Tek bir satır.
 *
 * @param blocks bu madde şu anki durumunda hangi amaçları engelliyor; boş küme = engellemiyor.
 * @param required satır engelleyebilen maddelerden mi ("Nöbet için gerekli" etiketi; READY olsa da).
 */
data class ReadinessItem(
    val id: ReadinessItemId,
    val status: ReadinessStatus,
    val detail: ItemDetail,
    val blocks: Set<GatePurpose>,
    val action: ReadinessAction,
    val required: Boolean,
)

/** Değerlendirme sonucu; [items] tablo sırasındadır. */
data class ReadinessReport(
    val items: List<ReadinessItem>,
    val device: DeviceInfo,
    val bluetooth: BluetoothFact,
) {
    fun item(id: ReadinessItemId): ReadinessItem = items.first { it.id == id }

    /** Verilen amacı engelleyen maddeler. */
    fun blockers(purpose: GatePurpose): Set<ReadinessItemId> =
        items.filter { purpose in it.blocks }.mapTo(linkedSetOf()) { it.id }
}
