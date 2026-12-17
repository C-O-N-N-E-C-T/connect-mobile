package com.connect.mobile.ble.scan

/**
 * OSP-89 / OSP-107: Android'in 30 dakikalık düşük güç tarama kısıtını önlemek için periyodik yenileme
 * aralığını ve tarama başlatma hatası/throttle durumunda üstel geri çekilme (backoff) süresini
 * hesaplayan saf Kotlin politikası.
 */
class ScanRestartPolicy(
    val restartIntervalMs: Long = DEFAULT_RESTART_INTERVAL_MS,
    val retryBackoffMs: Long = DEFAULT_RETRY_BACKOFF_MS,
    val maxRetryBackoffMs: Long = DEFAULT_MAX_RETRY_BACKOFF_MS,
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

    companion object {
        const val DEFAULT_RESTART_INTERVAL_MS: Long = 20 * 60_000L
        const val DEFAULT_RETRY_BACKOFF_MS: Long = 5_000L
        const val DEFAULT_MAX_RETRY_BACKOFF_MS: Long = 60_000L
    }
}
