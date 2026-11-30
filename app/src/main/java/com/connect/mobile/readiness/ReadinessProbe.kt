package com.connect.mobile.readiness

/**
 * OSP-86 (#3): hazırlık gerçeklerinin kaynağı. Gerçeği `readiness/system/AndroidReadinessProbe`'dur;
 * testlerde sahtesi kullanılır.
 */
interface ReadinessProbe {
    /**
     * Senkron, her çağrıda taze okuma (önbellek yok). Hiçbir zaman istisna atmaz; okunamayan değerler
     * MISSING (izin) ya da `null`/UNKNOWN (donanım) olarak gelir. Hibernation burada her zaman
     * [HibernationFact.NOT_READ]'dir.
     */
    fun snapshot(): ReadinessFacts

    /** Asenkron hibernation okuması (26–29'da Play backport servisine bağlanabilir). */
    suspend fun unusedAppRestrictions(): HibernationFact
}
