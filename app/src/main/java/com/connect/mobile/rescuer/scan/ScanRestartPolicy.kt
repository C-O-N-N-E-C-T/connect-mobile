package com.connect.mobile.rescuer.scan

/**
 * OSP-89: Android'in 30 dakikalık düşük güç tarama kısıtını önlemek için periyodik yenileme
 * aralığını ve tarama başlatma hatası/throttle durumunda üstel geri çekilme (backoff) süresini
 * hesaplayan saf Kotlin politikası.
 */
class ScanRestartPolicy(
    val restartIntervalMs: Long = RescuerScanDefaults.RESTART_INTERVAL_MS,
    val retryBackoffMs: Long = 5_000L,
    val maxRetryBackoffMs: Long = 60_000L,
) {
    init {
        require(restartIntervalMs > 0L) { "restartIntervalMs 0'dan büyük olmalı: $restartIntervalMs" }
        require(retryBackoffMs > 0L) { "retryBackoffMs 0'dan büyük olmalı: $retryBackoffMs" }
        require(maxRetryBackoffMs >= retryBackoffMs) {
            "maxRetryBackoffMs ($maxRetryBackoffMs) retryBackoffMs'den ($retryBackoffMs) küçük olamaz"
        }
    }

    fun nextPeriodicDelayMs(throttleDelayMs: Long): Long =
        maxOf(restartIntervalMs, throttleDelayMs.coerceAtLeast(0L))

    fun nextFailureRetryDelayMs(consecutiveFailures: Int, throttleDelayMs: Long): Long {
        val shift = (consecutiveFailures - 1).coerceIn(0, 4)
        val backoff = (retryBackoffMs * (1L shl shift)).coerceAtMost(maxRetryBackoffMs)
        return maxOf(backoff, throttleDelayMs.coerceAtLeast(0L))
    }
}
