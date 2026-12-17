package com.connect.mobile.relay

import com.connect.mobile.protocol.RejectReason
import com.connect.mobile.sos.broadcast.BleFailure

/**
 * OSP-102 (S6-3): [RelayEngine]'in tek çıktısı. S6-4 relay_log.jsonl'i (§6.4: rx, dup, cycle, tx, replaced) ve
 * RelayState.Active sayaçlarını bu olaylardan üretir; bu yüzden her olay §6.4'ün istediği alanları taşır.
 *
 * Hiçbir olay yük baytlarını (8–17: kişi sayısı, pil, sağlık, bayraklar) TAŞIMAZ (NFR-SEC-07): yalnızca başlık
 * alanları, rssi, nedenler ve sayaçlar. [RelayKey] de yalnızca başlıktır.
 *
 * İşlenen her çerçeve için rx düzeyindeki üç olaydan ([Forwarded], [Duplicate], [Dropped]) tam olarak biri
 * üretilir ([RelayEngine.processedFrames] ile aynı sayı).
 */
sealed interface RelayEngineEvent {

    /**
     * rx act=fwd: ilk kez görülen örnek kuyruğa alındı (Accepted ya da Replaced; ikincisinde hemen ardından
     * [Replaced] gelir). [hop] ve [ttl] GELEN paketin değerleridir; gidenler [CycleStarted]'tadır.
     */
    data class Forwarded(val key: RelayKey, val hop: Int, val ttl: Int, val rssi: Int) : RelayEngineEvent

    /**
     * dedup.firstSeen false: bu örnek daha önce görüldü, yeni yayın yok (AC-S6-3.2). [hop] bu kopyanınkidir;
     * S6-4 dup satırında anahtar başına sayıyı ve sıralı farklı hop değerlerini bundan toplar.
     */
    data class Duplicate(val key: RelayKey, val hop: Int, val ttl: Int, val rssi: Int) : RelayEngineEvent

    /**
     * rx act=drop.
     * - [why] PARSE: başlık ayrıştırılamadı; [key], [hop], [ttl] null, [reject] dolu (log: parse:<RejectReason>).
     * - [why] TTL_EXHAUSTED / HOP_LIMIT: RelayRules.decide; STALE / QUEUE_FULL: RelayScheduler.offer.
     * - [why] null: neden Kerem'in DropReason'ında yok, [local] doludur (bkz. [LocalDropReason]).
     */
    data class Dropped(
        val why: DropReason?,
        val key: RelayKey?,
        val hop: Int?,
        val ttl: Int?,
        val rssi: Int,
        val reject: RejectReason? = null,
        val local: LocalDropReason? = null,
    ) : RelayEngineEvent

    /**
     * replaced: aynı (oturum, segment) için bekleyen (henüz başlamamış) döngünün seq'i daha yenisiyle değişti
     * (K7). Yeni seq'in [Forwarded] olayından hemen sonra gelir.
     */
    data class Replaced(val sessionId: Long, val segIdx: Int, val oldSeq: Int, val newSeq: Int) : RelayEngineEvent

    /**
     * cycle: döngünün 1. yayını zamanlayıcıdan alındı (zamanlayıcının "döngü başlangıcı" tanımı). [hop] ve [ttl]
     * GİDEN (yeniden yazılmış) değerlerdir. Yerine geçme olduysa yeni seq'le gelir.
     */
    data class CycleStarted(val key: RelayKey, val hop: Int, val ttl: Int) : RelayEngineEvent

    /**
     * tx: bir yayın penceresi bitti; başarısız deneme dahil her deneme için bir kez. [attempt] 1..retransmissions,
     * [onAir] bu kuşak için onStarted(SUCCESS) görüldüyse true.
     */
    data class Transmitted(val key: RelayKey, val attempt: Int, val generation: Int, val onAir: Boolean) : RelayEngineEvent

    /**
     * Yayın denemesi başarısız: start eşzamanlı [BleFailure] döndü, onStarted hata durumuyla geldi
     * ([BleFailure.Status]) ya da pencere içinde hiç gelmedi ([BleFailure.Watchdog]). Deneme yine sayılır.
     * [fatal]: art arda en az [RelayEngine.FATAL_FAILURE_THRESHOLD] başarısızlık (S6-4 askıya alır).
     *
     * Not (S6-4): Bluetooth kapalıyken ya da izin yokken gelen RadioNotOn / PermissionDenied / NoAdapter da
     * sayılır; fatal olayı ADVERTISER_ERROR'a eşlemeden önce BT/izin durumuna bakılmalıdır.
     */
    data class AdvertiserFailed(val failure: BleFailure, val fatal: Boolean, val key: RelayKey, val attempt: Int) : RelayEngineEvent

    /**
     * Tarama başarısız: onScanFailed(code) ya da start() false ([RelayEngine.SCAN_START_FAILED_CODE]).
     * [fatal]: art arda en az [RelayEngine.FATAL_FAILURE_THRESHOLD] başarısızlık (S6-4: SCANNER_ERROR).
     */
    data class ScannerFailed(val code: Int, val fatal: Boolean) : RelayEngineEvent
}

/**
 * OSP-102: Kerem'in [DropReason]'ında olmayan, motorun kendi düşürme nedenleri ([RelayEngineEvent.Dropped.local];
 * o zaman `why` null'dur).
 */
enum class LocalDropReason {
    /**
     * Deney süzgeci relayAccepts(hop) reddetti (S6-9 exp_filter). DropReason'da henüz EXP_FILTER yok; S6-9 o değeri
     * eklediğinde bunun yerini alabilir. Üretimde (varsayılan "hepsini kabul et") hiç oluşmaz.
     */
    HOP_FILTER,

    /** Çerçeve işlenirken beklenmeyen istisna (review R6): sayılır ve olay üretilir, motor çökmez. */
    INTERNAL_ERROR,
}
