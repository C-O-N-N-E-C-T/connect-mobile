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
