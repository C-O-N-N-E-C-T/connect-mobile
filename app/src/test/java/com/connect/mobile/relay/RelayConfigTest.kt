package com.connect.mobile.relay

import com.connect.mobile.sos.broadcast.AdvPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** OSP-100 (S6-1, AC-S6-1.5, K6): §6.3 varsayılanları ve kurucu aralık denetimi. */
class RelayConfigTest {

    /** T-1.17: her alan tek tek §6.3 varsayılanına eşit; DEFAULT da aynı nesne değerinde. */
    @Test fun t1_17_defaultsMatchSection63() {
        val c = RelayConfig()
        assertEquals(5, c.hopLimit)
        assertEquals(3, c.retransmissions)
        assertEquals(2_000L, c.txWindowMs)
        assertEquals(100L, c.jitterMinMs)
        assertEquals(1_000L, c.jitterMaxMs)
        assertEquals(5_000L, c.perSessionMinIntervalMs)
        assertEquals(32, c.maxPending)
        assertEquals(1_024, c.dedupCapacity)
        assertEquals(1_800_000L, c.dedupExpiryMs)
        assertEquals(AdvPhase.LOW_LATENCY, c.advPhase)
        assertEquals(RelayScanMode.BALANCED, c.scanMode)
        assertEquals(60_000L, c.batteryPollMs)
        assertEquals(c, RelayConfig.DEFAULT)
    }

    /** T-1.18: her sınır dışı değer IllegalArgumentException fırlatır. */
    @Test fun t1_18_outOfRangeValuesThrow() {
        val invalid: List<Pair<String, () -> RelayConfig>> = listOf(
            "hopLimit 2" to { RelayConfig(hopLimit = 2) },
            "hopLimit 6" to { RelayConfig(hopLimit = 6) },
            "retransmissions 0" to { RelayConfig(retransmissions = 0) },
            "retransmissions 6" to { RelayConfig(retransmissions = 6) },
            "jitterMin 600 > jitterMax 500" to { RelayConfig(jitterMinMs = 600, jitterMaxMs = 500) },
            "jitterMax 5001" to { RelayConfig(jitterMaxMs = 5_001) },
            "jitterMin negatif" to { RelayConfig(jitterMinMs = -1) },
            "perSessionMinIntervalMs 999" to { RelayConfig(perSessionMinIntervalMs = 999) },
            "perSessionMinIntervalMs 60001" to { RelayConfig(perSessionMinIntervalMs = 60_001) },
            "maxPending 0" to { RelayConfig(maxPending = 0) },
            "maxPending 257" to { RelayConfig(maxPending = 257) },
            "dedupCapacity 63" to { RelayConfig(dedupCapacity = 63) },
            "dedupCapacity 4097" to { RelayConfig(dedupCapacity = 4_097) },
            "dedupExpiryMs 59999" to { RelayConfig(dedupExpiryMs = 59_999) },
            "dedupExpiryMs 7200001" to { RelayConfig(dedupExpiryMs = 7_200_001) },
            "txWindowMs 499" to { RelayConfig(txWindowMs = 499) },
            "txWindowMs 5001" to { RelayConfig(txWindowMs = 5_001) },
            "batteryPollMs 9999" to { RelayConfig(batteryPollMs = 9_999) },
            "batteryPollMs 300001" to { RelayConfig(batteryPollMs = 300_001) },
        )
        for ((name, build) in invalid) {
            val e = runCatching { build() }.exceptionOrNull()
            assertEquals("$name fırlatmalıydı", IllegalArgumentException::class.java, e?.javaClass)
        }
    }

    /** T-1.18: sınırdaki geçerli değerler sorunsuz kurulur; hopLimit 3, 4, 5 kabul (AC-S6-1.5). */
    @Test fun t1_18_boundaryValuesConstruct() {
        for (hl in 3..5) assertEquals(hl, RelayConfig(hopLimit = hl).hopLimit)
        RelayConfig(retransmissions = 1)
        RelayConfig(retransmissions = 5)
        RelayConfig(jitterMinMs = 0, jitterMaxMs = 0)
        RelayConfig(jitterMinMs = 0, jitterMaxMs = 5_000)
        RelayConfig(jitterMinMs = 5_000, jitterMaxMs = 5_000)
        RelayConfig(perSessionMinIntervalMs = 1_000)
        RelayConfig(perSessionMinIntervalMs = 60_000)
        RelayConfig(maxPending = 1)
        RelayConfig(maxPending = 256)
        RelayConfig(dedupCapacity = 64)
        RelayConfig(dedupCapacity = 4_096)
        RelayConfig(dedupExpiryMs = 60_000)
        RelayConfig(dedupExpiryMs = 7_200_000)
        RelayConfig(txWindowMs = 500)
        RelayConfig(txWindowMs = 5_000)
        RelayConfig(batteryPollMs = 10_000)
        RelayConfig(batteryPollMs = 300_000)
        for (p in AdvPhase.entries) RelayConfig(advPhase = p)
        for (m in RelayScanMode.entries) RelayConfig(scanMode = m)
    }

    @Test fun copyAlsoValidates() {
        assertThrows(IllegalArgumentException::class.java) { RelayConfig.DEFAULT.copy(hopLimit = 2) }
    }
}
