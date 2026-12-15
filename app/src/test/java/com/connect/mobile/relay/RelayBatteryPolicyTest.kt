package com.connect.mobile.relay

import org.junit.Assert.assertEquals
import org.junit.Test

/** OSP-104 (S6-5, AC-S6-5.3; K5, K15, K17): pil eşikleri. */
class RelayBatteryPolicyTest {

    /** T-5.1'in tüm girdileri: null, aralık dışı, sınırların iki yanı ve uçlar. */
    private val inputs: List<Int?> = listOf(null, -1, 0, 14, 15, 19, 20, 21, 100, 101)

    /** T-5.1: canEnter yalnızca 20, 21, 100 için true (K15: %20 dahil). */
    @Test fun t5_1_canEnterOnlyAtOrAbove20WithinRange() {
        val expected = setOf(20, 21, 100)
        inputs.forEach { pct ->
            assertEquals("canEnter($pct)", pct in expected, RelayBatteryPolicy.canEnter(pct))
        }
    }

    /** T-5.1: mustSuspend null, -1, 0, 14, 101 için true; 15 ve üstü (aralık içinde) false (K17). */
    @Test fun t5_1_mustSuspendBelow15OrUnknown() {
        val expected = setOf<Int?>(null, -1, 0, 14, 101)
        inputs.forEach { pct ->
            assertEquals("mustSuspend($pct)", pct in expected, RelayBatteryPolicy.mustSuspend(pct))
        }
    }

    /** T-5.1: canResume her girdide canEnter ile aynı (K5: devam eşiği = giriş eşiği). */
    @Test fun t5_1_canResumeEqualsCanEnter() {
        inputs.forEach { pct ->
            assertEquals("canResume($pct)", RelayBatteryPolicy.canEnter(pct), RelayBatteryPolicy.canResume(pct))
        }
    }

    /** K5 histerezis bandı: 15..19 ne askı ne giriş. */
    @Test fun hysteresisBandNeitherSuspendsNorEnters() {
        (15..19).forEach { pct ->
            assertEquals("mustSuspend($pct)", false, RelayBatteryPolicy.mustSuspend(pct))
            assertEquals("canEnter($pct)", false, RelayBatteryPolicy.canEnter(pct))
        }
    }

    /** Sabitler Jira'daki değerlerde (ve S6-1 sahte denetleyicinin %15 askı eşiğiyle aynı). */
    @Test fun constantsMatchTicket() {
        assertEquals(20, RelayBatteryPolicy.ENTRY_PCT)
        assertEquals(15, RelayBatteryPolicy.SUSPEND_BELOW_PCT)
        assertEquals(20, RelayBatteryPolicy.RESUME_PCT)
    }
}
