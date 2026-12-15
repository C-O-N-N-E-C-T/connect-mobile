package com.connect.mobile.relay

import com.connect.mobile.protocol.SosProtocol
import com.connect.mobile.sos.broadcast.AdvPhase

/**
 * Aktarıcının tarama modu (saf). Android ScanSettings.SCAN_MODE_* eşlemesi S6-3'te relay/system/ altında
 * yapılır; çekirdek paket android.* görmez (RelayPurityTest).
 */
enum class RelayScanMode {
    LOW_POWER,
    BALANCED,
    LOW_LATENCY,
}

/**
 * OSP-100 (S6-1, §6.3, K6): aktarıcı ayarları. Varsayılanlar öneridir (SOW sayı vermiyor); S6-6 cihaz
 * denemeleri ve S7 ölçümleriyle ayarlanacaktır. Kurucu her alanın izinli aralığını denetler ve dışındaki
 * değerde IllegalArgumentException fırlatır; böylece geçersiz bir ayar (ör. hopLimit 2) hiç oluşturulamaz.
 *
 * Pil eşikleri (%20 giriş / %15 askı) bilerek burada YOK: SOW'da sabittir, ayarlanamaz (§6.3 son satır).
 *
 * @property hopLimit en çok kaç aktarım (FR-RL-05: "en az 3 hop", ayarlanabilir).
 * @property retransmissions bir iletme döngüsündeki yayın sayısı (FR-RL-06).
 * @property txWindowMs bir yayın penceresinin uzunluğu.
 * @property jitterMinMs her yayından (ilki dahil) önceki rastgele gecikmenin alt sınırı.
 * @property jitterMaxMs rastgele gecikmenin üst sınırı.
 * @property perSessionMinIntervalMs aynı oturum için iki iletme döngüsü arasındaki en kısa süre (hız sınırı).
 * @property maxPending bekleyen döngü kuyruğunun üst sınırı (NFR-SEC-07 trafik kontrolü).
 * @property dedupCapacity yineleme önbelleği kapasitesi (kurtarıcı LRU'su ile aynı).
 * @property dedupExpiryMs bir örneğin "görülmüş" sayıldığı süre.
 * @property advPhase yayın aralığı evresi (mevcut OSP-88 enum'u; kısa pencere için en hızlısı).
 * @property scanMode tarama modu.
 * @property batteryPollMs kendi pilini örnekleme aralığı (FR-RL-02).
 */
data class RelayConfig(
    val hopLimit: Int = SosProtocol.MAX_HOPS,
    val retransmissions: Int = 3,
    val txWindowMs: Long = 2_000L,
    val jitterMinMs: Long = 100L,
    val jitterMaxMs: Long = 1_000L,
    val perSessionMinIntervalMs: Long = 5_000L,
    val maxPending: Int = 32,
    val dedupCapacity: Int = 1_024,
    val dedupExpiryMs: Long = 1_800_000L,
    val advPhase: AdvPhase = AdvPhase.LOW_LATENCY,
    val scanMode: RelayScanMode = RelayScanMode.BALANCED,
    val batteryPollMs: Long = 60_000L,
) {
    init {
        require(hopLimit in HOP_LIMIT_MIN..SosProtocol.MAX_HOPS) {
            "hopLimit $HOP_LIMIT_MIN..${SosProtocol.MAX_HOPS} olmalı: $hopLimit"
        }
        require(retransmissions in RETRANSMISSIONS_RANGE) { "retransmissions $RETRANSMISSIONS_RANGE olmalı: $retransmissions" }
        require(txWindowMs in TX_WINDOW_MS_RANGE) { "txWindowMs $TX_WINDOW_MS_RANGE olmalı: $txWindowMs" }
        // 0 ≤ jitterMin ≤ jitterMax ≤ 5000.
        require(jitterMinMs >= 0L) { "jitterMinMs negatif olamaz: $jitterMinMs" }
        require(jitterMinMs <= jitterMaxMs) { "jitterMinMs ($jitterMinMs) jitterMaxMs'ten ($jitterMaxMs) büyük olamaz" }
        require(jitterMaxMs <= JITTER_MAX_MS) { "jitterMaxMs en çok $JITTER_MAX_MS olabilir: $jitterMaxMs" }
        require(perSessionMinIntervalMs in PER_SESSION_MIN_INTERVAL_MS_RANGE) {
            "perSessionMinIntervalMs $PER_SESSION_MIN_INTERVAL_MS_RANGE olmalı: $perSessionMinIntervalMs"
        }
        require(maxPending in MAX_PENDING_RANGE) { "maxPending $MAX_PENDING_RANGE olmalı: $maxPending" }
        require(dedupCapacity in DEDUP_CAPACITY_RANGE) { "dedupCapacity $DEDUP_CAPACITY_RANGE olmalı: $dedupCapacity" }
        require(dedupExpiryMs in DEDUP_EXPIRY_MS_RANGE) { "dedupExpiryMs $DEDUP_EXPIRY_MS_RANGE olmalı: $dedupExpiryMs" }
        require(batteryPollMs in BATTERY_POLL_MS_RANGE) { "batteryPollMs $BATTERY_POLL_MS_RANGE olmalı: $batteryPollMs" }
    }

    companion object {
        /** FR-RL-05 "en az 3 hop" (K14: 3 radyo bağlantısı). Üst sınır SosProtocol.MAX_HOPS. */
        const val HOP_LIMIT_MIN = 3

        /** Jitter üst sınırı (ms). */
        const val JITTER_MAX_MS = 5_000L

        // §6.3 izinli aralıkları; S6-5 ayar ekranı veya S6-9 deney ayarı da bunları kullanabilir.
        val RETRANSMISSIONS_RANGE = 1..5
        val TX_WINDOW_MS_RANGE = 500L..5_000L
        val PER_SESSION_MIN_INTERVAL_MS_RANGE = 1_000L..60_000L
        val MAX_PENDING_RANGE = 1..256
        val DEDUP_CAPACITY_RANGE = 64..4_096
        val DEDUP_EXPIRY_MS_RANGE = 60_000L..7_200_000L
        val BATTERY_POLL_MS_RANGE = 10_000L..300_000L

        /**
         * Tüm varsayılanlar (§6.3). DİKKAT: companion alanları yazıldığı sırayla başlatılır; bu satır yukarıdaki
         * aralıklardan SONRA kalmalı, yoksa init bloğu henüz null olan aralıkları okur.
         */
        val DEFAULT = RelayConfig()
    }
}
