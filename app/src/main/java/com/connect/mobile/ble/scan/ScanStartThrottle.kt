package com.connect.mobile.ble.scan

/**
 * OSP-89 / OSP-107: Android'in 30 saniyede en fazla 5 tarama başlatma kısıtına (`throttle`) uymak
 * için kayan pencereli uygulama genelinde ortak başlatma sınırlayıcı. Saf Kotlin'dir ve monoton saat
 * (`elapsedRealtime`) değerleri üzerinden çalışır.
 *
 * Tüm yöntemler [lock] üzerinden `synchronized` ile iş parçacığı güvenlidir (kilit altında I/O veya
 * IPC yapılmaz). Kurtarıcı ve aktarıcı aynı anda tarama yapmaz (aktarıcı yalnızca afetzede modunda
 * çalışır, K3); yine de ortak tek örnek hızlı mod geçişlerinde uygulama başına sınırı korur.
 */
class ScanStartThrottle(
    private val maxStarts: Int = DEFAULT_MAX_STARTS_PER_WINDOW,
    private val windowMs: Long = DEFAULT_WINDOW_MS,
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

    companion object {
        const val DEFAULT_MAX_STARTS_PER_WINDOW: Int = 5
        const val DEFAULT_WINDOW_MS: Long = 30_000L
    }
}
