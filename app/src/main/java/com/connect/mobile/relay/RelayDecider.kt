package com.connect.mobile.relay

/**
 * Aktarımın çalışma koşulları. [error]: ölümcül yayın/tarama hatasından sonra, yeniden deneme ya da kullanıcı/Bluetooth
 * kapat-açına kadar dolu ([SuspendReason.ADVERTISER_ERROR] / [SuspendReason.SCANNER_ERROR]).
 */
data class RelayFacts(
    val batteryPct: Int? = null,
    val bluetoothOn: Boolean = false,
    val permissionsGranted: Boolean = false,
    val ownSos: Boolean = false,
    val error: SuspendReason? = null,
)

/**
 * OSP-103 (S6-4): "aktarım şu an çalışabilir mi?" kuralı, saf. Birden çok engel varsa gösterilecek TEK neden bu sırayla
 * seçilir: kendi SOS'u, izin, Bluetooth, pil, hata (ilk üçü RelaySettingsViewModel'in giriş engeli sırasıyla uyumlu).
 */
object RelayDecider {
    /**
     * Engel nedeni; engel yoksa null. [running]: aktarım zaten çalışıyor (ya da başlıyor) mu. Pil eşiği buna bağlıdır
     * (K5 histerezisi): çalışırken %15'in altı durdurur, çalışmıyorken başlamak için her zaman en az %20 gerekir.
     */
    fun block(facts: RelayFacts, running: Boolean): SuspendReason? = when {
        facts.ownSos -> SuspendReason.OWN_SOS
        !facts.permissionsGranted -> SuspendReason.PERMISSION_MISSING
        !facts.bluetoothOn -> SuspendReason.BLUETOOTH_OFF
        else -> batteryBlock(facts.batteryPct, running) ?: facts.error
    }

    private fun batteryBlock(pct: Int?, running: Boolean): SuspendReason? {
        val ok = if (running) !RelayBatteryPolicy.mustSuspend(pct) else RelayBatteryPolicy.canResume(pct)
        return when {
            ok -> null
            pct == null || pct !in 0..100 -> SuspendReason.BATTERY_UNKNOWN
            else -> SuspendReason.BATTERY_LOW
        }
    }
}
