package com.connect.mobile.relay

/**
 * OSP-101 (S6-2, FR-RL-04, AC-09): "bu paket örneğini daha önce gördüm mü?" önbelleği.
 *
 * Anahtar [RelayKey]'dir: oturum + seq + segment. Hop, ttl ve gövde anahtarda yoktur; aynı örneğin başka bir
 * aktarıcıdan farklı hop ile gelen kopyası da yineleme sayılır ve yeni bir iletme döngüsü başlatamaz.
 *
 * Bellek sınırlıdır (NFR-SEC-07): en çok [capacity] anahtar tutulur, aşılınca İLK GÖRÜLME zamanı en eski olan
 * atılır. Harita bu yüzden erişim sırasıyla değil ekleme sırasıyla tutulur: bir örneğin kopyalarını sürekli
 * yollayan biri o kaydı taze tutup başkalarınınkini attıramaz.
 *
 * Zaman dışarıdan verilir ve elapsedRealtime tabanlı (geri gitmeyen) olmalıdır; duvar saati KULLANILMAZ,
 * çünkü saat ayarı değişince kayıtlar erken ya da geç dolardı.
 *
 * İş parçacığı güvenli değildir; motor tek bir coroutine'den çağırır.
 *
 * @param capacity tutulacak en çok anahtar sayısı (RelayConfig.dedupCapacity).
 * @param expiryMs bir örneğin "görülmüş" sayıldığı süre (RelayConfig.dedupExpiryMs).
 */
class RelayDedupCache(private val capacity: Int, private val expiryMs: Long) {
    init {
        require(capacity > 0) { "capacity 0'dan büyük olmalı: $capacity" }
        require(expiryMs > 0L) { "expiryMs 0'dan büyük olmalı: $expiryMs" }
    }

    /** Anahtar → ilk görülme anı. Ekleme sırası = ilk görülme sırası; baştaki kayıt her zaman en eskidir. */
    private val firstSeenAt = LinkedHashMap<RelayKey, Long>()

    /**
     * Anahtar bilinmiyorsa ya da süresi dolmuşsa kaydeder ve true döner; aksi halde false döner.
     *
     * false dönen çağrı kaydın ne zamanını ne de sırasını değiştirir: yenileseydi, kopyaları gelmeye devam eden
     * bir örneğin süresi hiç dolmazdı. Süre tam [expiryMs] olduğunda kayıt dolmuş sayılır.
     */
    fun firstSeen(key: RelayKey, nowMs: Long): Boolean {
        val seenAt = firstSeenAt[key]
        if (seenAt != null && nowMs - seenAt < expiryMs) return false

        // Önce remove: LinkedHashMap var olan anahtara put yapılınca eski sırayı korur; dolup yeniden kaydedilen
        // anahtar ise "en yeni" sıraya geçmeli, yoksa taze olduğu halde ilk atılan o olurdu.
        firstSeenAt.remove(key)
        firstSeenAt[key] = nowMs
        if (firstSeenAt.size > capacity) firstSeenAt.remove(firstSeenAt.keys.first())
        return true
    }

    /** Tutulan kayıt sayısı (süresi dolmuş ama henüz atılmamış olanlar dahil); [capacity]'yi aşmaz. */
    fun size(): Int = firstSeenAt.size

    fun clear() {
        firstSeenAt.clear()
    }
}
