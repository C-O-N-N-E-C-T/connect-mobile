package com.connect.mobile.relay

/**
 * OSP-104 (S6-5, AC-S6-5.3): aktarıcı modunun pil kuralları. Saf ve durumsuz; hem S6-5 ekranı (giriş
 * engeli) hem S6-4'ün gerçek denetleyicisi (askı / devam) aynı eşikleri buradan okur.
 *
 * - Giriş: pil %20 veya üzeri (FR-RL-01, AC-08; K15: eşik dahil, `>=`).
 * - Askı: pil %15'in altında (FR-RL-02, NFR-ENG-02) ya da bilinmiyor (K17: güvenli yön).
 * - Devam: askıdan sonra pil yeniden %20 veya üzeri (K5: 15–19 arası histerezis bandı).
 *
 * Pil değeri cihazın KENDİ pilidir ([com.connect.mobile.relay.RelayState.Suspended.batteryPct] ile aynı);
 * 0..100 dışındaki değerler okunamamış (null) sayılır.
 */
object RelayBatteryPolicy {
    /** Aktarıcıya giriş için en düşük pil yüzdesi (dahil). */
    const val ENTRY_PCT = 20

    /** Bu değerin ALTINDA aktarım askıya alınır. */
    const val SUSPEND_BELOW_PCT = 15

    /** Askıdan dönüş için en düşük pil yüzdesi (dahil). */
    const val RESUME_PCT = 20

    /** Pil yüzdesi bilinip giriş eşiğinde ya da üstündeyse true. */
    fun canEnter(pct: Int?): Boolean {
        val p = known(pct) ?: return false
        return p >= ENTRY_PCT
    }

    /** Pil bilinmiyorsa ya da askı eşiğinin altındaysa true. */
    fun mustSuspend(pct: Int?): Boolean {
        val p = known(pct) ?: return true
        return p < SUSPEND_BELOW_PCT
    }

    /** Askıdaki aktarım bu pil yüzdesiyle devam edebilir mi. */
    fun canResume(pct: Int?): Boolean {
        val p = known(pct) ?: return false
        return p >= RESUME_PCT
    }

    /** 0..100 aralığındaki değeri döndürür; aralık dışı ya da null ise null. */
    private fun known(pct: Int?): Int? = pct?.takeIf { it in 0..100 }
}
