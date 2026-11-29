package com.connect.mobile.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * OSP-84 (#1): [SosPacket] kurucusu çözücünün red kurallarına denk aralıkları zorlar; böylece
 * kodlayıcı asla reddedilecek bir paket üretemez.
 */
class SosPacketTest {
    private fun invalid(block: () -> Unit) {
        assertThrows(IllegalArgumentException::class.java) { block() }
    }

    @Test fun defaultsMatchSprint5() {
        val p = minimalPacket()
        assertEquals(SosProtocol.DEFAULT_TTL, p.ttl)
        assertEquals(5, p.ttl)
        assertEquals(0, p.hopCount)
        assertEquals(1, p.headcount)
        assertEquals(SosProtocol.BARO_NOT_AVAILABLE, p.baroPressureRaw)
        assertEquals(ActivityState.INCONCLUSIVE, p.activityState)
        assertEquals(0, p.consentMask)
        assertEquals(0, p.segIdx)
        assertEquals(1, p.segTotal)
    }

    @Test fun sessionIdMustBeNonZeroUInt32() {
        invalid { minimalPacket().copy(sessionId = 0) }
        invalid { minimalPacket().copy(sessionId = -1) }
        invalid { minimalPacket().copy(sessionId = 0x1_0000_0000L) }
        minimalPacket().copy(sessionId = 1)
        minimalPacket().copy(sessionId = 0xFFFF_FFFFL)
    }

    @Test fun seqNumIsUInt16() {
        invalid { minimalPacket().copy(seqNum = -1) }
        invalid { minimalPacket().copy(seqNum = 65536) }
        minimalPacket().copy(seqNum = 65535)
    }

    @Test fun routingRules() {
        invalid { minimalPacket().copy(ttl = 0, hopCount = 0) }
        invalid { minimalPacket().copy(hopCount = SosProtocol.MAX_HOPS + 1) }
        invalid { minimalPacket().copy(ttl = 16) }
        invalid { minimalPacket().copy(ttl = -1) }
        minimalPacket().copy(ttl = 0, hopCount = SosProtocol.MAX_HOPS)
        minimalPacket().copy(ttl = 15, hopCount = 0)
    }

    @Test fun headcountAndBatteryRanges() {
        invalid { minimalPacket().copy(headcount = 0) }
        invalid { minimalPacket().copy(headcount = 256) }
        invalid { minimalPacket().copy(batteryPct = 101) }
        invalid { minimalPacket().copy(batteryPct = -1) }
        minimalPacket().copy(headcount = 255, batteryPct = 0)
    }

    @Test fun uint16FieldRanges() {
        invalid { minimalPacket().copy(sosDurationMin = 65536) }
        invalid { minimalPacket().copy(baroPressureRaw = -1) }
        invalid { minimalPacket().copy(baroPressureRaw = 0x10000) }
        minimalPacket().copy(sosDurationMin = 65535, baroPressureRaw = 0)
    }

    @Test fun segmentRules() {
        invalid { minimalPacket().copy(segTotal = 0) }
        invalid { minimalPacket().copy(segTotal = 4) }
        invalid { minimalPacket().copy(segIdx = 1, segTotal = 1) }
        invalid { minimalPacket().copy(segIdx = -1) }
        minimalPacket().copy(segIdx = 2, segTotal = 3)
    }

    @Test fun consentMaskIsDerivedFromHealthFields() {
        assertEquals(0, HealthInfo.NONE.consentMask)
        assertEquals(0x01, HealthInfo(bloodType = BloodType.O_NEG).consentMask)
        assertEquals(0x02, HealthInfo(ageGroup = AgeGroup.AGE_0_2).consentMask)
        assertEquals(0x04, HealthInfo(gender = Gender.FEMALE).consentMask)
        assertEquals(0x08, HealthInfo(allergies = emptySet()).consentMask)
        assertEquals(0x10, HealthInfo(chronicConditions = emptySet()).consentMask)
        val all = HealthInfo(BloodType.A_POS, AgeGroup.AGE_3_12, Gender.MALE, emptySet(), emptySet())
        assertEquals(ConsentBit.DEFINED_MASK, all.consentMask)
        assertEquals(all.consentMask, minimalPacket().copy(health = all).consentMask)
    }

    @Test fun bitflagHelpersRoundTrip() {
        for (flags in 0..7) {
            assertEquals(flags, Allergy.toFlags(Allergy.fromFlags(flags)))
            assertEquals(flags, ChronicCondition.toFlags(ChronicCondition.fromFlags(flags)))
        }
        assertEquals(
            setOf(ChronicCondition.DIABETES_INSULIN, ChronicCondition.KIDNEY_DIALYSIS),
            ChronicCondition.fromFlags(0x05),
        )
    }
}
