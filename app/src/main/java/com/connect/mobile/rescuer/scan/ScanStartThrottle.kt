package com.connect.mobile.rescuer.scan

/**
 * OSP-89: Android'in 30 saniyede en fazla 5 tarama başlatma kısıtına (`throttle`) uymak
 * için kayan pencereli başlatma sınırlayıcı. Saf Kotlin'dir ve monoton saat (`elapsedRealtime`)
 * değerleri üzerinden çalışır.
 */
class ScanStartThrottle(
    private val maxStarts: Int = RescuerScanDefaults.MAX_STARTS_PER_WINDOW,
    private val windowMs: Long = RescuerScanDefaults.THROTTLE_WINDOW_MS,
) {
    init {
        require(maxStarts > 0) { "maxStarts 0'dan büyük olmalı: $maxStarts" }
        require(windowMs > 0L) { "windowMs 0'dan büyük olmalı: $windowMs" }
    }

    private val lock = Any()
    private val timestamps = ArrayDeque<Long>()

    fun tryAcquire(nowElapsedMs: Long): Boolean = synchronized(lock) {
        prune(nowElapsedMs)
        if (timestamps.size >= maxStarts) return false
        timestamps.addLast(nowElapsedMs)
        true
    }

    fun nextAllowedDelayMs(nowElapsedMs: Long): Long = synchronized(lock) {
        prune(nowElapsedMs)
        if (timestamps.size < maxStarts) return 0L
        (timestamps.first() + windowMs - nowElapsedMs).coerceAtLeast(1L)
    }

    fun remainingStarts(nowElapsedMs: Long): Int = synchronized(lock) {
        prune(nowElapsedMs)
        (maxStarts - timestamps.size).coerceAtLeast(0)
    }

    fun reset() {
        synchronized(lock) {
            timestamps.clear()
        }
    }

    private fun prune(nowElapsedMs: Long) {
        // Saat geriye sarılmışsa (test vb.) eski kayıtları temizle; süresi dolmuşları çıkar.
        if (timestamps.isNotEmpty() && timestamps.last() > nowElapsedMs) {
            timestamps.clear()
            return
        }
        while (timestamps.isNotEmpty() && nowElapsedMs - timestamps.first() >= windowMs) {
            timestamps.removeFirst()
        }
    }
}
