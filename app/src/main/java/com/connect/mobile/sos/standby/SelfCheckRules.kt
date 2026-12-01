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

/** D13: tek `standby_health` bildirimi için karar (yineleme önleme). */
sealed interface HealthAlertAction {
    /** Bildirimi göster ya da nedenleri değiştiyse güncelle. */
    data class Post(val reasons: Set<SelfCheckReason>) : HealthAlertAction

    /** Dokunma (aynı nedenler zaten gösteriliyor ya da durum Off). */
    data object Keep : HealthAlertAction

    /** Sağlıklı: bildirimi kaldır. */
    data object Clear : HealthAlertAction
}

/** OSP-87 (#4, D13): öz denetim kuralları (saf). */
object SelfCheckRules {
    /**
     * Koşullar: servis durmuş, herhangi bir `USER_START` engelleyicisi (radyo kapalı dahil), pil muafiyeti
     * nöbet başındaki taban çizgisine göre geri alınmış. Off'ta (servis beklenmiyor) her zaman sağlıklı.
     * Muafiyeti hiç vermemiş kullanıcı (taban false/null) bu yüzden uyarılmaz.
     */
    fun evaluate(input: SelfCheckInput): SelfCheckVerdict {
        if (!input.expectedRunning) return SelfCheckVerdict.Healthy
        val reasons = linkedSetOf<SelfCheckReason>()
        if (!input.serviceRunning) reasons += SelfCheckReason.SERVICE_STOPPED
        reasons += reasonsFor(input.userStartBlockers)
        if (input.batteryExemptBaseline == true && input.batteryExempt == false) {
            reasons += SelfCheckReason.BATTERY_EXEMPTION_REVOKED
        }
        return if (reasons.isEmpty()) SelfCheckVerdict.Healthy else SelfCheckVerdict.Alert(reasons)
    }

    /** D13 (ii): servis durmuşsa tek bir yeniden başlatma denemesi yapılır. */
    fun needsRestart(verdict: SelfCheckVerdict): Boolean =
        verdict is SelfCheckVerdict.Alert && SelfCheckReason.SERVICE_STOPPED in verdict.reasons

    /** Yeniden başlatma işe yaradıysa "nöbet durdu" nedeni düşer; kalan neden yoksa sağlıklı. */
    fun afterRestart(verdict: SelfCheckVerdict, restart: HostStart): SelfCheckVerdict {
        if (verdict !is SelfCheckVerdict.Alert || restart !is HostStart.Started) return verdict
        val rest = verdict.reasons - SelfCheckReason.SERVICE_STOPPED
        return if (rest.isEmpty()) SelfCheckVerdict.Healthy else SelfCheckVerdict.Alert(rest)
    }

    /**
     * D13 yineleme önleme: bildirim yalnızca neden kümesi değişince yeniden gönderilir.
     *
     * @param previous şu an gösterilen bildirimin nedenleri; bildirim yoksa null.
     * @param expectedRunning false ise (Off) bildirime dokunulmaz: D8 uyarısı kullanıcı uygulamayı açana dek kalır.
     */
    fun alertAction(previous: Set<SelfCheckReason>?, verdict: SelfCheckVerdict, expectedRunning: Boolean): HealthAlertAction =
        when {
            !expectedRunning -> HealthAlertAction.Keep
            verdict is SelfCheckVerdict.Alert ->
                if (previous == verdict.reasons) HealthAlertAction.Keep else HealthAlertAction.Post(verdict.reasons)
            previous != null -> HealthAlertAction.Clear
            else -> HealthAlertAction.Keep
        }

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

    /** D8 uyarısının nedenleri: servisin başlaması bunları giderir. */
    val HOST_REASONS: Set<SelfCheckReason> = setOf(SelfCheckReason.SERVICE_STOPPED, SelfCheckReason.BT_PERMISSION)

    /** D8: gösterilen nedenlere servis başlatma hatasının nedenleri eklenir (diğerleri kaybolmaz). */
    fun withHostFailure(shown: Set<SelfCheckReason>?, result: HostStart): HealthAlertAction {
        val reasons = (shown.orEmpty() + reasonsFor(result)).sortedBy { it.ordinal }.toSet()
        return if (reasons.isEmpty() || reasons == shown) HealthAlertAction.Keep else HealthAlertAction.Post(reasons)
    }

    /**
     * Review M3: servis başladı. Yalnızca servisin giderdiği nedenler ([HOST_REASONS]) kalkar; BT radyosu,
     * bildirimler, pil muafiyeti gibi nedenler gösterilmeye devam eder.
     */
    fun onHostStarted(shown: Set<SelfCheckReason>?): HealthAlertAction = keepOnly(shown) { it !in HOST_REASONS }

    /** Review N6: kullanıcı nöbeti kapattı; nöbetle ilgili nedenler kalkar, yalnızca D8 nedenleri kalır. */
    fun onStandbyEnded(shown: Set<SelfCheckReason>?): HealthAlertAction = keepOnly(shown) { it in HOST_REASONS }

    private fun keepOnly(shown: Set<SelfCheckReason>?, keep: (SelfCheckReason) -> Boolean): HealthAlertAction {
        if (shown == null) return HealthAlertAction.Keep
        val rest = shown.filterTo(linkedSetOf(), keep)
        return when {
            rest.isEmpty() -> HealthAlertAction.Clear
            rest == shown -> HealthAlertAction.Keep
            else -> HealthAlertAction.Post(rest)
        }
    }

    /** D8: servis başlatma hatasının uyarı nedenleri (nöbet durdu + varsa eksik izin). */
    fun reasonsFor(result: HostStart): Set<SelfCheckReason> = when (result) {
        HostStart.Started -> emptySet()
        is HostStart.Blocked -> setOf(SelfCheckReason.SERVICE_STOPPED) + reasonsFor(result.missing)
        is HostStart.NotAllowed -> setOf(SelfCheckReason.SERVICE_STOPPED)
    }
}
