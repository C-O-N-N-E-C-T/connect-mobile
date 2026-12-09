package com.connect.mobile.rescuer.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * OSP-89: [ScanStartThrottle] (30 sn'de max 5 başlatma) ve [ScanRestartPolicy] testleri.
 */
class ScanStartThrottleAndRestartTest {

    @Test
    fun allowsFiveStartsWithin30SecondsAndBlocksSixthUntilOldestExpires() {
        val throttle = ScanStartThrottle(maxStarts = 5, windowMs = 30_000L)

        assertTrue(throttle.tryAcquire(1_000L))
        assertTrue(throttle.tryAcquire(2_000L))
        assertTrue(throttle.tryAcquire(3_000L))
        assertTrue(throttle.tryAcquire(4_000L))
        assertTrue(throttle.tryAcquire(5_000L))
        assertEquals(0, throttle.remainingStarts(5_000L))

        assertFalse(throttle.tryAcquire(6_000L))
        assertEquals(25_000L, throttle.nextAllowedDelayMs(6_000L))

        // En eski başlatma (1_000L) 30_999L'de hâlâ pencere içinde.
        assertFalse(throttle.tryAcquire(30_999L))
        assertEquals(1L, throttle.nextAllowedDelayMs(30_999L))

        // Tam 31_000L'de ilk kayıt düşer ve 6. başlatmaya izin verilir.
        assertTrue(throttle.tryAcquire(31_000L))
        assertEquals(0, throttle.remainingStarts(31_000L))
    }

    @Test
    fun restartPolicyRespectsPeriodicIntervalAndBackoffBounds() {
        val policy = ScanRestartPolicy(
            restartIntervalMs = 20 * 60_000L,
            retryBackoffMs = 5_000L,
            maxRetryBackoffMs = 60_000L,
        )

        assertEquals(20 * 60_000L, policy.nextPeriodicDelayMs(0L))
        assertEquals(25 * 60_000L, policy.nextPeriodicDelayMs(25 * 60_000L))

        assertEquals(5_000L, policy.nextFailureRetryDelayMs(1, 0L))
        assertEquals(10_000L, policy.nextFailureRetryDelayMs(2, 0L))
        assertEquals(20_000L, policy.nextFailureRetryDelayMs(3, 0L))
        assertEquals(40_000L, policy.nextFailureRetryDelayMs(4, 0L))
        assertEquals(60_000L, policy.nextFailureRetryDelayMs(5, 0L))
        assertEquals(60_000L, policy.nextFailureRetryDelayMs(10, 0L))
        assertEquals(25_000L, policy.nextFailureRetryDelayMs(1, 25_000L))
    }
}
