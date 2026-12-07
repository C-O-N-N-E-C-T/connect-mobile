package com.connect.mobile.sos.broadcast

/**
 * OSP-88 (K2, FR-V-12): yayın aralığı evreleri. [interval] `AdvertisingSetParameters.INTERVAL_*` birimidir
 * (0,625 ms): LOW = 160, MEDIUM = 400, HIGH = 1600. Android adlandırması terstir: INTERVAL_HIGH yavaş olandır.
 */
enum class AdvPhase(val interval: Int, val intervalMs: Int) {
    LOW_LATENCY(160, 100),
    BALANCED(400, 250),
    LOW_POWER(1600, 1000),
}

/** Karar: evre ve düşük pil mandalı (yalnızca bellekte; kalıcı tutulmaz, tasarım §4.2.3). */
data class PhaseDecision(val phase: AdvPhase, val latchedLow: Boolean)

/**
 * K2 aralık politikası (saf). Kurallar sırayla (tasarım §4.2.2):
 * 1. Pil ≤ %30 → LOW_POWER (ilk 10 dakikada bile), mandal kurulur.
 * 2. Mandal kuruluyken pil bilinmiyorsa ya da ≤ %35 ise LOW_POWER sürer; yalnızca > %35 okuması mandalı açar.
 * 3. Aksi halde SOS başlangıcından beri < 10 dk → LOW_LATENCY, sonra BALANCED (tam 600 000 ms'de BALANCED).
 * Bilinmeyen pil (null) LOW_POWER'a asla sokmaz; yalnızca var olan mandalı korur.
 */
object IntervalPolicy {
    const val FIRST_PHASE_MS = 600_000L
    const val LOW_BATTERY_PCT = 30
    const val RECOVER_BATTERY_PCT = 35

    fun decide(sinceStartMs: Long, batteryPct: Int?, latchedLow: Boolean): PhaseDecision {
        if (batteryPct != null && batteryPct <= LOW_BATTERY_PCT) return PhaseDecision(AdvPhase.LOW_POWER, true)
        if (latchedLow && (batteryPct == null || batteryPct <= RECOVER_BATTERY_PCT)) {
            return PhaseDecision(AdvPhase.LOW_POWER, true)
        }
        val phase = if (sinceStartMs < FIRST_PHASE_MS) AdvPhase.LOW_LATENCY else AdvPhase.BALANCED
        return PhaseDecision(phase, false)
    }
}
