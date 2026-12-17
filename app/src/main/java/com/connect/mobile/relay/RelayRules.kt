package com.connect.mobile.relay

import com.connect.mobile.protocol.SosProtocol

/** İletme kararı: ya yeni TTL/hop ile ilet ya da nedeniyle düşür. */
sealed interface RelayDecision {
    /** İletilecek paketin YENİ değerleri: ttl = gelen ttl − 1, hop = gelen hop + 1. */
    data class Forward(val ttl: Int, val hop: Int) : RelayDecision

    data class Drop(val why: DropReason) : RelayDecision
}

/**
 * Düşürme nedenleri; relay_log.jsonl "rx" olayındaki why alanına eşlenir (§6.4).
 * Bu story yalnızca TTL_EXHAUSTED ve HOP_LIMIT üretir; RATE/STALE/QUEUE_FULL S6-2, PARSE ayrıştırıcı reddi
 * içindir (Jira v2 S6-1 listesiyle birebir). EXP_FILTER'ı OSP-108 (S6-9) ekledi: Jira S6-9 "exp_filter is in the
 * §6.4 rx why list and in DropReason; emitted in debug builds only". Değer enum'da durur ama yalnızca debug deney
 * süzgeci (ExperimentHooks.relayAccepts) üretir; release'in geçirgen kancası hiçbir hop'u reddetmez.
 */
enum class DropReason {
    /** TTL 0: iletme hakkı bitti. */
    TTL_EXHAUSTED,

    /** hop + 1 yapılandırılan hopLimit'i aşar. */
    HOP_LIMIT,

    /** Oturum başına hız sınırı (S6-2). */
    RATE,

    /** Aynı oturumun daha yeni seq'i zaten var (S6-2, K7). */
    STALE,

    /** Bekleyen kuyruk dolu (S6-2, maxPending). */
    QUEUE_FULL,

    /** Başlık ayrıştırılamadı (RejectReason ile birlikte loglanır). */
    PARSE,

    /** OSP-108 (S6-9): debug deney hop süzgeci reddetti (log: exp_filter). Yalnızca debug derlemesinde oluşur. */
    EXP_FILTER,
}

/**
 * OSP-100 (S6-1, FR-RL-05, §6.2): saf iletme kuralı ve routing baytı yeniden yazımı.
 *
 * forward ⇔ başlık geçerli ∧ ttl ≥ 1 ∧ hop + 1 ≤ config.hopLimit. Karar YALNIZCA başlıktaki ttl/hop ve
 * yapılandırmaya bakar; tıbbi, pil, kişi sayısı ve hareket alanları karara giremez (FR-RL-06 / AC-18 eşit öncelik).
 */
object RelayRules {

    /**
     * İletme kararı. TTL kontrolü önce yapılır: hem TTL 0 hem hop sınırı aşılmışsa neden TTL_EXHAUSTED olur
     * (T-1.12; log analizinde nedenlerin tutarlı sayılması için sıra sabittir).
     * [header] RelayHeaderParser'dan Ok olarak gelmiş olmalıdır (başlık geçerliliği orada denetlenir).
     */
    fun decide(header: RelayHeader, config: RelayConfig): RelayDecision {
        if (header.ttl < 1) return RelayDecision.Drop(DropReason.TTL_EXHAUSTED)
        if (header.hop + 1 > config.hopLimit) return RelayDecision.Drop(DropReason.HOP_LIMIT)
        return RelayDecision.Forward(ttl = header.ttl - 1, hop = header.hop + 1)
    }

    /**
     * Yeni bir dizi döner; yalnızca routing baytı (indeks 9 = yük baytı 7) `(newTtl shl 4) or newHop` olur,
     * diğer 19 bayt birebir kopyalanır. Girdi dizisi DEĞİŞTİRİLMEZ (aynı tarama sonucu başka yerde de
     * okunabilir; ayrıca yerinde değişiklik dedup/log tarafında sinsi hatalara yol açardı).
     *
     * @throws IllegalArgumentException dizi protokol uzunluğunda değilse, newTtl 0..15 dışında ya da
     * newHop 1..MAX_HOPS dışındaysa (iletilen paket en az bir aktarım yapmıştır, hop 0 olamaz).
     */
    fun rewrite(manufacturerData: ByteArray, newTtl: Int, newHop: Int): ByteArray {
        require(manufacturerData.size == SosProtocol.MANUFACTURER_DATA_SIZE) {
            "manufacturerData ${SosProtocol.MANUFACTURER_DATA_SIZE} bayt olmalı, ${manufacturerData.size} geldi"
        }
        require(newTtl in 0..SosProtocol.NIBBLE_MAX) { "newTtl 0..${SosProtocol.NIBBLE_MAX} olmalı, $newTtl geldi" }
        require(newHop in 1..SosProtocol.MAX_HOPS) { "newHop 1..${SosProtocol.MAX_HOPS} olmalı, $newHop geldi" }
        val out = manufacturerData.copyOf()
        out[RelayHeaderParser.ROUTING_INDEX] = ((newTtl shl 4) or newHop).toByte()
        return out
    }
}
