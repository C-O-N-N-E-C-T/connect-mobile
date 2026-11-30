package com.connect.mobile.sos.standby

import com.connect.mobile.readiness.ReadinessItemId

/**
 * OSP-87 (#4, D13): periyodik öz denetimin girdisi.
 *
 * @param expectedRunning durum Off değil (servis çalışıyor olmalı).
 * @param serviceRunning servis bu süreçte çalışıyor ([StandbyHost.isRunning]).
 * @param userStartBlockers ReadinessEvaluator'ın `USER_START` engelleyicileri (BT radyosu kapalı dahil).
 * @param batteryExempt pil optimizasyonu muafiyeti şimdi; null = okunamadı.
 * @param batteryExemptBaseline nöbet başlarken muafiyet; null = bilinmiyor.
 */
data class SelfCheckInput(
    val expectedRunning: Boolean,
    val serviceRunning: Boolean,
    val userStartBlockers: Set<ReadinessItemId>,
    val batteryExempt: Boolean?,
    val batteryExemptBaseline: Boolean?,
)

sealed interface SelfCheckVerdict {
    data object Healthy : SelfCheckVerdict
    data class Alert(val reasons: Set<SelfCheckReason>) : SelfCheckVerdict
}

/** `standby_health` uyarısının nedenleri; sıra bildirim metnindeki sıradır. */
enum class SelfCheckReason {
    SERVICE_STOPPED,
    BT_PERMISSION,
    BT_RADIO_OFF,
    NOTIFICATIONS,
    ADVERTISER_UNSUPPORTED,
    BATTERY_EXEMPTION_REVOKED,
}

/** OSP-87 (#4, D13): öz denetim kuralları (saf). */
object SelfCheckRules {
    /** `USER_START` engelleyicisi → uyarı nedeni (BT radyosu kapalı dahil). */
    fun reasonsFor(blockers: Set<ReadinessItemId>): Set<SelfCheckReason> =
        blockers.mapNotNullTo(linkedSetOf()) { id ->
            when (id) {
                ReadinessItemId.BLUETOOTH_PERMISSIONS -> SelfCheckReason.BT_PERMISSION
                ReadinessItemId.BLUETOOTH_RADIO -> SelfCheckReason.BT_RADIO_OFF
                ReadinessItemId.NOTIFICATIONS -> SelfCheckReason.NOTIFICATIONS
                ReadinessItemId.BLE_ADVERTISER -> SelfCheckReason.ADVERTISER_UNSUPPORTED
                else -> null
            }
        }

    /** D8: servis başlatma hatasının uyarı nedenleri (nöbet durdu + varsa eksik izin). */
    fun reasonsFor(result: HostStart): Set<SelfCheckReason> = when (result) {
        HostStart.Started -> emptySet()
        is HostStart.Blocked -> setOf(SelfCheckReason.SERVICE_STOPPED) + reasonsFor(result.missing)
        is HostStart.NotAllowed -> setOf(SelfCheckReason.SERVICE_STOPPED)
    }
}
