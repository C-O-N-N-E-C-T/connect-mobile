package com.connect.mobile.rescuer.victims

import com.connect.mobile.data.victims.DiscoveredVictim

/**
 * OSP-93 (FR-R-04, FR-R-10, K5): kurtarıcı afetzede listesinin saf kuralları. Android bağımlılığı yok; birim
 * testleri JVM'de çalışır.
 */
object VictimListRules {
    /** Bu süre boyunca paket alınmazsa "Sinyal kaybı" gösterilir. */
    const val SIGNAL_LOST_MS: Long = 5 * 60_000L

    /** Saha notu en fazla bu kadar karakter (kırpılmadan önce boşluklar atılır). */
    const val NOTE_MAX_CHARS: Int = 500

    /** Canlı SOS süresi (dakika): kayıtlı süre + ilk görülmeden beri geçen süre. Negatif saat kaymasına karşı 0'a sabitlenir. */
    fun liveSosDurationMin(v: DiscoveredVictim, nowMs: Long): Long =
        v.sosDurationMin + (nowMs - v.seqFirstSeenAtMs).coerceAtLeast(0L) / 60_000L

    fun isSignalLost(v: DiscoveredVictim, nowMs: Long): Boolean =
        nowMs - v.lastSeenAtMs >= SIGNAL_LOST_MS

    /** Hop 0 = sinyal doğrudan afetzededen geldi; 0'dan büyük = bir veya daha fazla aktarmadan geçti. */
    fun isRelayed(v: DiscoveredVictim): Boolean = v.lastHopCount > 0

    /**
     * Sıralama yalnızca son görülme zamanına göre (yeni önce), eşitlikte oturum kimliğine göre. Tıbbi alanlara
     * göre sıralama yapılmaz (K5: öncelik sağlık bilgisine göre belirlenmez).
     */
    fun sortForList(items: List<DiscoveredVictim>): List<DiscoveredVictim> =
        items.sortedWith(compareByDescending<DiscoveredVictim> { it.lastSeenAtMs }.thenBy { it.sessionId })

    /** Oturum kimliğinin ekranda gösterilen kısa, anonim biçimi: son 6 onaltılık hane, sıfırla doldurulmuş. */
    fun shortSessionId(sessionId: Long): String =
        java.lang.Long.toHexString(sessionId).uppercase().padStart(6, '0').takeLast(6)

    /** Geçerli not metnini döndürür: boşlukları atar, boş veya sınırı aşan notu reddeder (null). */
    fun validNote(text: String): String? {
        val trimmed = text.trim()
        return if (trimmed.isEmpty() || trimmed.length > NOTE_MAX_CHARS) null else trimmed
    }
}
