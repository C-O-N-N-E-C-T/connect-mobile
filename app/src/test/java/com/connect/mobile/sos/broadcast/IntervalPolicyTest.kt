package com.connect.mobile.sos.broadcast

import android.bluetooth.le.AdvertisingSetParameters
import org.junit.Assert.assertEquals
import org.junit.Test

/** OSP-88 (K2, FR-V-12): uyarlanır aralık politikası. */
class IntervalPolicyTest {
    private val tenMin = IntervalPolicy.FIRST_PHASE_MS

    @Test fun firstTenMinutesLowLatency() {
        assertEquals(PhaseDecision(AdvPhase.LOW_LATENCY, false), IntervalPolicy.decide(0, 80, false))
        assertEquals(PhaseDecision(AdvPhase.LOW_LATENCY, false), IntervalPolicy.decide(tenMin - 1, 80, false))
        assertEquals(PhaseDecision(AdvPhase.LOW_LATENCY, false), IntervalPolicy.decide(0, null, false))
    }

    @Test fun exactlyTenMinutesIsBalanced() {
        assertEquals(PhaseDecision(AdvPhase.BALANCED, false), IntervalPolicy.decide(tenMin, 80, false))
        assertEquals(PhaseDecision(AdvPhase.BALANCED, false), IntervalPolicy.decide(10 * tenMin, null, false))
    }

    @Test fun batteryThirtyGivesLowPowerEvenInFirstTenMinutes() {
        assertEquals(PhaseDecision(AdvPhase.LOW_POWER, true), IntervalPolicy.decide(0, 30, false))
        assertEquals(PhaseDecision(AdvPhase.LOW_POWER, true), IntervalPolicy.decide(tenMin, 5, false))
        assertEquals(PhaseDecision(AdvPhase.LOW_POWER, true), IntervalPolicy.decide(0, 0, true))
    }

    @Test fun batteryThirtyOneIsTimePhase() {
        assertEquals(PhaseDecision(AdvPhase.LOW_LATENCY, false), IntervalPolicy.decide(0, 31, false))
        assertEquals(PhaseDecision(AdvPhase.BALANCED, false), IntervalPolicy.decide(tenMin, 31, false))
    }

    @Test fun latchHoldsAtThirtyFiveAndReleasesAtThirtySix() {
        assertEquals(PhaseDecision(AdvPhase.LOW_POWER, true), IntervalPolicy.decide(tenMin, 33, true))
        assertEquals(PhaseDecision(AdvPhase.LOW_POWER, true), IntervalPolicy.decide(tenMin, 35, true))
        assertEquals(PhaseDecision(AdvPhase.BALANCED, false), IntervalPolicy.decide(tenMin, 36, true))
        assertEquals(PhaseDecision(AdvPhase.LOW_LATENCY, false), IntervalPolicy.decide(0, 36, true))
    }

    @Test fun unknownBatteryNeverEntersLowPowerButKeepsLatch() {
        assertEquals(PhaseDecision(AdvPhase.BALANCED, false), IntervalPolicy.decide(tenMin, null, false))
        assertEquals(PhaseDecision(AdvPhase.LOW_POWER, true), IntervalPolicy.decide(tenMin, null, true))
    }

    @Test fun phaseConstantsMatchAndroidJar() {
        assertEquals(AdvertisingSetParameters.INTERVAL_LOW, AdvPhase.LOW_LATENCY.interval)
        assertEquals(AdvertisingSetParameters.INTERVAL_MEDIUM, AdvPhase.BALANCED.interval)
        assertEquals(AdvertisingSetParameters.INTERVAL_HIGH, AdvPhase.LOW_POWER.interval)
        assertEquals(160, AdvPhase.LOW_LATENCY.interval)
        assertEquals(400, AdvPhase.BALANCED.interval)
        assertEquals(1600, AdvPhase.LOW_POWER.interval)
        // 0,625 ms birim: 160 → 100 ms, 400 → 250 ms, 1600 → 1000 ms.
        AdvPhase.entries.forEach { assertEquals(it.interval * 625 / 1000, it.intervalMs) }
        assertEquals(1, AdvertisingSetParameters.TX_POWER_HIGH)
        // Q1: her evrede TX_POWER_HIGH.
        assertEquals(AdvertisingSetParameters.TX_POWER_HIGH, BleSosBroadcaster.TX_POWER_HIGH_DBM)
    }
}
