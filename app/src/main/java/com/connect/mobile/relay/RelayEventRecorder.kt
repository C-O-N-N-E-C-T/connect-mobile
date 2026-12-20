package com.connect.mobile.relay

import kotlinx.coroutines.delay
import java.util.TreeSet

/** [RelayState.Active] sayaçları. */
data class RelayCounters(val forwardedCycles: Int = 0, val duplicates: Int = 0, val dropped: Int = 0)

/**
 * OSP-103 (S6-4): motor olaylarını [RelayLog] satırlarına ve [RelayCounters] sayaçlarına çevirir.
 *
 * - Tek tek yazılanlar: rx (fwd ve başlıklı drop), cycle, tx, replaced.
 * - Toplananlar, [flush] ile yazılır (çalışırken [FLUSH_INTERVAL_MS]'de bir ve her durdurmada): dup (örnek başına),
 *   ayrıştırma redleri ve iç hatalar (neden başına), exp_filter (örnek ve hop başına). Süzgeç dedup'tan önce çalışır;
 *   çerçeve başına bir satır 1 MiB'lık günlüğü doldururdu.
 * - Yayın/tarama hataları günlük satırı değildir; ölümcül olanı denetleyici `suspend` olarak yazar.
 *
 * Bellek sınırlıdır (NFR-SEC-07): toplanan anahtar sayısı [maxKeys]'e ulaşınca pencere erken boşaltılır.
 * İş parçacığı güvenlidir; olaylar motordan, [flush] denetleyiciden gelir.
 *
 * @param onCountersChanged sayaç değişince, kilit dışında çağrılır.
 */
class RelayEventRecorder(
    private val log: RelayLog,
    private val maxKeys: Int = MAX_KEYS,
    private val onCountersChanged: () -> Unit = {},
) {
    private class Dup(var n: Int = 0, val hops: TreeSet<Int> = TreeSet())

    private data class Filtered(val key: RelayKey, val hop: Int)

    private val lock = Any()
    private val dups = LinkedHashMap<RelayKey, Dup>()
    private val filtered = LinkedHashMap<Filtered, Int>()

    /** Neden kümesi sabittir (RejectReason + internal_error), ayrıca sınır gerekmez. */
    private val totals = LinkedHashMap<String, Int>()
    private var current = RelayCounters()

    val counters: RelayCounters get() = synchronized(lock) { current }

    fun resetCounters() {
        synchronized(lock) { current = RelayCounters() }
    }

    fun onEvent(event: RelayEngineEvent) {
        val changed = synchronized(lock) {
            val before = current
            record(event)
            if (dups.size >= maxKeys || filtered.size >= maxKeys) flushLocked()
            before != current
        }
        if (changed) onCountersChanged()
    }

    /** Toplananları yazar ve yeni pencere açar; boşsa satır yazmaz. */
    fun flush() {
        synchronized(lock) { flushLocked() }
    }

    /** Aktarım sürerken çalıştırılır; iptal edilince son pencereyi çağıran [flush] ile yazar. */
    suspend fun flushLoop() {
        while (true) {
            delay(FLUSH_INTERVAL_MS)
            flush()
        }
    }

    private fun record(event: RelayEngineEvent) {
        when (event) {
            is RelayEngineEvent.Forwarded ->
                log.rxForwarded(event.key.sessionId, event.key.seq, event.key.segIdx, event.hop, event.ttl, event.rssi)
            is RelayEngineEvent.Duplicate -> {
                val dup = dups.getOrPut(event.key) { Dup() }
                dup.n++
                dup.hops += event.hop
                current = current.copy(duplicates = current.duplicates + 1)
            }
            is RelayEngineEvent.Dropped -> {
                dropped(event)
                current = current.copy(dropped = current.dropped + 1)
            }
            is RelayEngineEvent.Replaced -> log.replaced(event.sessionId, event.segIdx, event.oldSeq, event.newSeq)
            is RelayEngineEvent.CycleStarted -> {
                log.cycle(event.key.sessionId, event.key.seq, event.key.segIdx, event.hop, event.ttl)
                current = current.copy(forwardedCycles = current.forwardedCycles + 1)
            }
            is RelayEngineEvent.Transmitted ->
                log.tx(event.key.sessionId, event.key.seq, event.key.segIdx, event.attempt, event.onAir)
            is RelayEngineEvent.AdvertiserFailed, is RelayEngineEvent.ScannerFailed -> Unit
        }
    }

    private fun dropped(event: RelayEngineEvent.Dropped) {
        val key = event.key
        val hop = event.hop
        val ttl = event.ttl
        val label = label(event)
        when {
            key == null || hop == null || ttl == null -> totals[label] = (totals[label] ?: 0) + 1
            event.why == DropReason.EXP_FILTER -> {
                val f = Filtered(key, hop)
                filtered[f] = (filtered[f] ?: 0) + 1
            }
            else -> log.rxDropped(key.sessionId, key.seq, key.segIdx, hop, ttl, event.rssi, label)
        }
    }

    /** §6.4 adları enum adlarından farklıdır (ttl, hop_limit, …); bu yüzden açık eşleme. */
    private fun label(event: RelayEngineEvent.Dropped): String = when (event.why) {
        DropReason.TTL_EXHAUSTED -> "ttl"
        DropReason.HOP_LIMIT -> "hop_limit"
        DropReason.RATE -> "rate"
        DropReason.STALE -> "stale"
        DropReason.QUEUE_FULL -> "queue_full"
        DropReason.PARSE -> "parse:${event.reject?.name ?: "UNKNOWN"}"
        DropReason.EXP_FILTER -> "exp_filter"
        null -> "internal_error" // LocalDropReason.INTERNAL_ERROR
    }

    private fun flushLocked() {
        for ((key, dup) in dups) log.dup(key.sessionId, key.seq, key.segIdx, dup.n, dup.hops.toList())
        for ((f, n) in filtered) log.rxFiltered(f.key.sessionId, f.key.seq, f.key.segIdx, f.hop, n)
        for ((why, n) in totals) log.rxDroppedTotal(why, n)
        dups.clear()
        filtered.clear()
        totals.clear()
    }

    companion object {
        /** §6.4: dup ve ayrıştırma redleri 60 saniyede bir. */
        const val FLUSH_INTERVAL_MS = 60_000L

        /** Yazıcının kuyruğundan (JsonlRelayLog.QUEUE_CAPACITY) küçük olmalı: bir boşaltma satır düşürmesin. */
        const val MAX_KEYS = 512
    }
}
