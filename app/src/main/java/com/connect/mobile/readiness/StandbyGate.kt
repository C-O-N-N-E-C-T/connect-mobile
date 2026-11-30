package com.connect.mobile.readiness

/** OSP-86 (#3): kapı sonucu. */
sealed interface GateResult {
    data object Allowed : GateResult

    /** [missing]: bu amacı engelleyen maddeler (boş değil). */
    data class Blocked(val missing: Set<ReadinessItemId>) : GateResult
}

/**
 * OSP-86 (#3) / OSP-87 sözleşmesi: "Nöbet başlayabilir mi, hangi engelleyici maddeler eksik?"
 *
 * Kapı kendi kuralını tutmaz: [ReadinessEvaluator.evaluate]'i boş kalıcı-ret kümesiyle çağırır ve
 * `blocks` alanında bu amacı taşıyan maddeleri döndürür. Hibernation'ı kullanmaz, bu yüzden senkrondur.
 *
 * OSP-87 kullanımı (Service bağlamında, `startForeground`'dan önce):
 * `when (container.standbyReadiness.check(GatePurpose.SERVICE_START)) { Allowed -> startForeground(...);
 * is Blocked -> stopSelf() }`. Android 14+'da BT izni olmadan `connectedDevice` servisi
 * `SecurityException` atar; bu kontrol START_STICKY yeniden başlatmasında çökmeyi önler.
 */
object StandbyGate {
    fun check(facts: ReadinessFacts, purpose: GatePurpose): GateResult {
        val missing = ReadinessEvaluator.evaluate(facts, emptySet()).blockers(purpose)
        return if (missing.isEmpty()) GateResult.Allowed else GateResult.Blocked(missing)
    }
}
