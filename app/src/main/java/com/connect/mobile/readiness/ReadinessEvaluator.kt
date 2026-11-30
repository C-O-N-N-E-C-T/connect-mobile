package com.connect.mobile.readiness

import com.connect.mobile.readiness.ReadinessPermissions.ACCESS_FINE_LOCATION
import com.connect.mobile.readiness.ReadinessPermissions.BLUETOOTH_CONNECT
import com.connect.mobile.readiness.ReadinessPermissions.BLUETOOTH_RUNTIME
import com.connect.mobile.readiness.ReadinessPermissions.FULL_SCREEN_INTENT_RUNTIME_SDK
import com.connect.mobile.readiness.ReadinessPermissions.POST_NOTIFICATIONS
import com.connect.mobile.readiness.ReadinessPermissions.SDK_R
import com.connect.mobile.readiness.ReadinessPermissions.SDK_S
import com.connect.mobile.readiness.ReadinessPermissions.SDK_TIRAMISU

/**
 * OSP-86 (#3): madde tablosunun (tasarım §2) tek uygulaması. Engelleme kuralı yalnızca burada yazılır;
 * [StandbyGate] ve UI'daki "Gerekli" etiketi buradaki `blocks` / `required` alanlarını okur.
 *
 * `USER_START` engelleyicileri (Karar 1–2): BT izinleri eksik, BT radyosu kapalı, bildirimler kapalı,
 * yayın donanımı UNSUPPORTED. `SERVICE_START` engelleyicisi: yalnızca BT izinleri. Konum hiçbir zaman
 * engellemez (Karar 3). UNKNOWN / NOT_APPLICABLE / DEFERRED maddelerin `blocks` kümesi her zaman boştur.
 *
 * D1 (2026-11-30): SOS uyarı kanalı kapatılmışsa bildirimler MISSING sayılır ve `USER_START`'ı engeller.
 * Okunamayan değer (`null`) her zaman UNKNOWN olur ve hiçbir şeyi engellemez (izin okumaları hariç:
 * probe onları verilmemiş sayar).
 */
object ReadinessEvaluator {

    private val BOTH = setOf(GatePurpose.USER_START, GatePurpose.SERVICE_START)
    private val USER_ONLY = setOf(GatePurpose.USER_START)

    /** Engelleyebilen maddeler ("Nöbet için gerekli" etiketi). */
    val REQUIRED: Set<ReadinessItemId> = setOf(
        ReadinessItemId.BLUETOOTH_PERMISSIONS,
        ReadinessItemId.BLUETOOTH_RADIO,
        ReadinessItemId.NOTIFICATIONS,
        ReadinessItemId.BLE_ADVERTISER,
    )

    /**
     * @param permanentlyDenied kalıcı olarak reddedilen izinler (istek sonucu reddedildi ve rationale
     *   false); o satırların eylemi uygulama ayrıntıları olur. Kapı bunu boş küme ile çağırır.
     */
    fun evaluate(facts: ReadinessFacts, permanentlyDenied: Set<String>): ReadinessReport {
        val items = ReadinessItemId.entries.map { id ->
            when (id) {
                ReadinessItemId.BLUETOOTH_PERMISSIONS -> bluetoothPermissions(facts, permanentlyDenied)
                ReadinessItemId.BLUETOOTH_RADIO -> bluetoothRadio(facts)
                ReadinessItemId.LOCATION -> location(facts, permanentlyDenied)
                ReadinessItemId.NOTIFICATIONS -> notifications(facts, permanentlyDenied)
                ReadinessItemId.NOTIFICATION_LISTENER -> notificationListener(facts)
                ReadinessItemId.FULL_SCREEN_INTENT -> fullScreenIntent(facts)
                ReadinessItemId.BATTERY_OPTIMIZATION -> battery(facts)
                ReadinessItemId.BLE_ADVERTISER -> advertiser(facts)
                ReadinessItemId.APP_HIBERNATION -> hibernation(facts)
                ReadinessItemId.MICROPHONE -> part(id, ReadinessStatus.DEFERRED)
            }
        }
        return ReadinessReport(items = items, device = facts.device, bluetooth = facts.bluetooth)
    }

    private fun part(
        id: ReadinessItemId,
        status: ReadinessStatus,
        detail: ItemDetail = ItemDetail.DEFAULT,
        blocks: Set<GatePurpose> = emptySet(),
        action: ReadinessAction = ReadinessAction.None,
    ) = ReadinessItem(id, status, detail, blocks, action, required = id in REQUIRED)

    private fun settings(target: SettingsTarget) = ReadinessAction.OpenSettings(target)

    private fun bluetoothPermissions(facts: ReadinessFacts, permanentlyDenied: Set<String>): ReadinessItem {
        val id = ReadinessItemId.BLUETOOTH_PERMISSIONS
        // 26–30: BLUETOOTH/BLUETOOTH_ADMIN kurulumda verilir.
        if (facts.sdkInt < SDK_S) return part(id, ReadinessStatus.READY, ItemDetail.INSTALL_TIME)
        if (facts.grantedPermissions.containsAll(BLUETOOTH_RUNTIME)) return part(id, ReadinessStatus.READY)
        val action = if (BLUETOOTH_RUNTIME.any { it in permanentlyDenied }) {
            settings(SettingsTarget.APP_DETAILS)
        } else {
            // Üçü birlikte istenir (aynı "Yakındaki cihazlar" grubu, tek diyalog).
            ReadinessAction.RequestPermissions(BLUETOOTH_RUNTIME)
        }
        return part(id, ReadinessStatus.MISSING, blocks = BOTH, action = action)
    }

    private fun bluetoothRadio(facts: ReadinessFacts): ReadinessItem {
        val id = ReadinessItemId.BLUETOOTH_RADIO
        return when (facts.bluetooth.radio) {
            RadioState.NO_ADAPTER -> part(id, ReadinessStatus.NOT_APPLICABLE, ItemDetail.NO_ADAPTER)
            RadioState.ON -> part(id, ReadinessStatus.READY)
            RadioState.UNKNOWN -> part(id, ReadinessStatus.UNKNOWN, action = settings(SettingsTarget.BLUETOOTH_SETTINGS))
            RadioState.OFF, RadioState.TURNING_ON, RadioState.TURNING_OFF -> {
                // ACTION_REQUEST_ENABLE 31+'da CONNECT ister; yoksa yalnızca Bluetooth ayarları sunulur.
                val canRequest = facts.sdkInt < SDK_S || BLUETOOTH_CONNECT in facts.grantedPermissions
                val target = if (canRequest) SettingsTarget.BLUETOOTH_ENABLE_REQUEST else SettingsTarget.BLUETOOTH_SETTINGS
                part(id, ReadinessStatus.MISSING, blocks = USER_ONLY, action = settings(target))
            }
        }
    }

    private fun location(facts: ReadinessFacts, permanentlyDenied: Set<String>): ReadinessItem {
        val id = ReadinessItemId.LOCATION
        // Karar 3: 31+'da manifest maxSdkVersion=30 + SCAN neverForLocation; izin bu uygulama için yok.
        if (facts.sdkInt >= SDK_S) return part(id, ReadinessStatus.NOT_APPLICABLE, ItemDetail.LOCATION_NOT_APPLICABLE)
        if (ACCESS_FINE_LOCATION in facts.grantedPermissions) {
            return part(id, ReadinessStatus.READY, ItemDetail.LOCATION_LEGACY)
        }
        val action = if (ACCESS_FINE_LOCATION in permanentlyDenied) {
            settings(SettingsTarget.APP_DETAILS)
        } else {
            ReadinessAction.RequestPermissions(listOf(ACCESS_FINE_LOCATION))
        }
        // Hiçbir zaman engellemez: blocks boş.
        return part(id, ReadinessStatus.MISSING, ItemDetail.LOCATION_LEGACY, action = action)
    }

    private fun notifications(facts: ReadinessFacts, permanentlyDenied: Set<String>): ReadinessItem {
        val id = ReadinessItemId.NOTIFICATIONS
        when (facts.notificationsEnabled) {
            null -> return part(id, ReadinessStatus.UNKNOWN, action = settings(SettingsTarget.APP_NOTIFICATION_SETTINGS))
            true -> return if (facts.sosAlertChannelBlocked == true) {
                // D1: "İyi misiniz?" uyarısı kapalı kanala düşer ve görünmez; geri sayım sessizce SOS'a döner.
                part(
                    id,
                    ReadinessStatus.MISSING,
                    ItemDetail.SOS_CHANNEL_OFF,
                    blocks = USER_ONLY,
                    action = settings(SettingsTarget.SOS_ALERT_CHANNEL_SETTINGS),
                )
            } else {
                part(id, ReadinessStatus.READY)
            }
            false -> Unit
        }
        val canAsk = facts.sdkInt >= SDK_TIRAMISU &&
            POST_NOTIFICATIONS !in facts.grantedPermissions &&
            POST_NOTIFICATIONS !in permanentlyDenied
        // Kalıcı ret, izin var ama bildirim kapalı ya da 33 öncesi: uygulamanın bildirim ayarları
        // (oradaki anahtar 33+'da izni de verir).
        val action = if (canAsk) {
            ReadinessAction.RequestPermissions(listOf(POST_NOTIFICATIONS))
        } else {
            settings(SettingsTarget.APP_NOTIFICATION_SETTINGS)
        }
        return part(id, ReadinessStatus.MISSING, blocks = USER_ONLY, action = action)
    }

    private fun notificationListener(facts: ReadinessFacts): ReadinessItem {
        val id = ReadinessItemId.NOTIFICATION_LISTENER
        return when (facts.notificationListenerEnabled) {
            true -> part(id, ReadinessStatus.READY)
            null -> part(id, ReadinessStatus.UNKNOWN)
            // Engellemez: sarsıntı ve manuel SOS dinleyici olmadan da çalışır.
            false -> {
                val target = if (facts.sdkInt >= SDK_R) {
                    SettingsTarget.NOTIFICATION_LISTENER_DETAIL
                } else {
                    SettingsTarget.NOTIFICATION_LISTENER_SETTINGS
                }
                part(id, ReadinessStatus.MISSING, action = settings(target))
            }
        }
    }

    private fun fullScreenIntent(facts: ReadinessFacts): ReadinessItem {
        val id = ReadinessItemId.FULL_SCREEN_INTENT
        // 34 öncesinde kurulumda verilir.
        if (facts.sdkInt < FULL_SCREEN_INTENT_RUNTIME_SDK) return part(id, ReadinessStatus.READY)
        return when (facts.canUseFullScreenIntent) {
            true -> part(id, ReadinessStatus.READY)
            null -> part(id, ReadinessStatus.UNKNOWN)
            false -> part(id, ReadinessStatus.MISSING, action = settings(SettingsTarget.MANAGE_FULL_SCREEN_INTENT))
        }
    }

    private fun battery(facts: ReadinessFacts): ReadinessItem {
        val id = ReadinessItemId.BATTERY_OPTIMIZATION
        return when (facts.ignoringBatteryOptimizations) {
            true -> part(id, ReadinessStatus.READY)
            null -> part(id, ReadinessStatus.UNKNOWN)
            false -> part(
                id,
                ReadinessStatus.MISSING,
                action = settings(SettingsTarget.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS),
            )
        }
    }

    /**
     * Karar 2: adaptör veya LE özelliği yok → UNSUPPORTED (engeller). Radyo açık değil → UNKNOWN (yanlış
     * donanım uyarısı yok). Radyo açık + yayıncı yok → UNSUPPORTED (engeller). Radyo açık + yayıncı var +
     * çoklu yayın false → UNCERTAIN (engellemez). İkisi olumlu → READY.
     */
    private fun advertiser(facts: ReadinessFacts): ReadinessItem {
        val id = ReadinessItemId.BLE_ADVERTISER
        val bt = facts.bluetooth
        val unsupported = part(id, ReadinessStatus.WARNING, ItemDetail.ADVERTISER_UNSUPPORTED, blocks = USER_ONLY)
        val unreadable = part(id, ReadinessStatus.UNKNOWN, ItemDetail.ADVERTISER_UNREADABLE)
        if (bt.hasLeFeature == false || bt.radio == RadioState.NO_ADAPTER) return unsupported
        when (bt.radio) {
            RadioState.OFF, RadioState.TURNING_ON, RadioState.TURNING_OFF ->
                return part(id, ReadinessStatus.UNKNOWN, ItemDetail.RADIO_OFF)
            RadioState.UNKNOWN -> return unreadable
            RadioState.ON, RadioState.NO_ADAPTER -> Unit
        }
        if (bt.hasLeFeature == null) return unreadable
        return when {
            bt.advertiserPresent == null -> unreadable
            !bt.advertiserPresent -> unsupported
            bt.multipleAdvertisementSupported == true ->
                part(id, ReadinessStatus.READY, ItemDetail.ADVERTISER_READY)
            // false ya da okunamadı: yumuşak uyarı; gerçek sonuç #9 yayın hatasından gelir.
            else -> part(id, ReadinessStatus.WARNING, ItemDetail.ADVERTISER_UNCERTAIN)
        }
    }

    private fun hibernation(facts: ReadinessFacts): ReadinessItem {
        val id = ReadinessItemId.APP_HIBERNATION
        return when (facts.hibernation) {
            HibernationFact.DISABLED -> part(id, ReadinessStatus.READY)
            HibernationFact.API_30_BACKPORT, HibernationFact.API_30, HibernationFact.API_31 ->
                part(id, ReadinessStatus.MISSING, action = settings(SettingsTarget.MANAGE_UNUSED_APP_RESTRICTIONS))
            HibernationFact.FEATURE_NOT_AVAILABLE -> part(id, ReadinessStatus.NOT_APPLICABLE)
            HibernationFact.ERROR, HibernationFact.NOT_READ -> part(id, ReadinessStatus.UNKNOWN)
        }
    }
}
