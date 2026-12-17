package com.connect.mobile.ble.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * OSP-107 (AC-S6-8.4, T-8.2): Kurtarıcı ve aktarıcı istemcilerinin tek ortak [ScanStartThrottle]
 * örneğini paylaşması, 30 sn'de 5 başlatma sınırını birlikte tüketmesi ve iş parçacığı güvenliği testleri.
 */
class SharedThrottleTest {

    private class FakeScanClient(
        val name: String,
        private val throttle: ScanStartThrottle,
        private val clock: () -> Long,
    ) {
        fun tryStart(): Boolean = throttle.tryAcquire(clock())
    }

    @Test
    fun rescuerAndRelayShareFiveStartsPer30SecondsAndRespectWindowBoundaries() {
        var nowMs = 0L
        val sharedThrottle = ScanStartThrottle(maxStarts = 5, windowMs = 30_000L)
        val rescuer = FakeScanClient("rescuer", sharedThrottle) { nowMs }
        val relay = FakeScanClient("relay", sharedThrottle) { nowMs }

        // t = 0..2 s: 3 kurtarıcı başlatması
        nowMs = 0L
        assertTrue(rescuer.tryStart())
        nowMs = 1_000L
        assertTrue(rescuer.tryStart())
        nowMs = 2_000L
        assertTrue(rescuer.tryStart())

        // t = 3..4 s: 2 aktarıcı başlatması -> toplam 5 izinli başlatma
        nowMs = 3_000L
        assertTrue(relay.tryStart())
        nowMs = 4_000L
        assertTrue(relay.tryStart())
        assertEquals(0, sharedThrottle.remainingStarts(4_000L))

        // t = 5 s: her iki istemciden gelen 6. başlatma reddedilir
        nowMs = 5_000L
        assertFalse(rescuer.tryStart())
        assertFalse(relay.tryStart())
        assertEquals(25_000L, sharedThrottle.nextAllowedDelayMs(5_000L))

        // Sınır kontrolü (ilk başlatma t = 0): 29 999 ms'de hâlâ reddedilir, 30 000 ms'de izin verilir
        nowMs = 29_999L
        assertFalse(relay.tryStart())
        assertEquals(1L, sharedThrottle.nextAllowedDelayMs(29_999L))

        nowMs = 30_000L
        assertTrue(relay.tryStart())

        // Şimdi en eski kayıt t = 1 000 ms: 30 999 ms'de reddedilir, 31 001 ms (ilk'ten 30 001 ms sonra + ikinci'den 30 001 ms) izin verilir
        nowMs = 30_999L
        assertFalse(rescuer.tryStart())
        nowMs = 31_001L
        assertTrue(rescuer.tryStart())
    }

    @Test
    fun concurrentStartsAcrossThreadsNeverExceedMaxStarts() {
        val sharedThrottle = ScanStartThrottle(maxStarts = 5, windowMs = 30_000L)
        val threadCount = 8
        val ready = CountDownLatch(threadCount)
        val go = CountDownLatch(1)
        val done = CountDownLatch(threadCount)
        val allowed = AtomicInteger(0)
        val denied = AtomicInteger(0)

        val threads = (0 until threadCount).map { idx ->
            Thread {
                ready.countDown()
                go.await(5, TimeUnit.SECONDS)
                if (sharedThrottle.tryAcquire(1_000L)) {
                    allowed.incrementAndGet()
                } else {
                    denied.incrementAndGet()
                }
                done.countDown()
            }.apply {
                name = "throttle-worker-$idx"
                start()
            }
        }

        assertTrue(ready.await(5, TimeUnit.SECONDS))
        go.countDown()
        assertTrue(done.await(5, TimeUnit.SECONDS))
        threads.forEach { it.join(1_000L) }

        assertEquals(5, allowed.get())
        assertEquals(3, denied.get())
        assertEquals(0, sharedThrottle.remainingStarts(1_000L))
    }
}
