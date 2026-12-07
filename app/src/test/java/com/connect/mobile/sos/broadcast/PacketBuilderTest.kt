package com.connect.mobile.sos.broadcast

import com.connect.mobile.protocol.ActivityState
import com.connect.mobile.protocol.AgeGroup
import com.connect.mobile.protocol.Allergy
import com.connect.mobile.protocol.BloodType
import com.connect.mobile.protocol.ChronicCondition
import com.connect.mobile.protocol.DecodeResult
import com.connect.mobile.protocol.Gender
import com.connect.mobile.protocol.HealthInfo
import com.connect.mobile.protocol.SosCodec
import com.connect.mobile.protocol.SosProtocol
import com.connect.mobile.sos.SosState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** OSP-88 (tasarım §4.5): paket kurucusu; AC-21/AC-27 sağlık baytları. */
class PacketBuilderTest {
    private val start = 1_764_400_000_000L
    private val active = SosState.SosActive(sessionId = 0xAFB1_2C57L, seq = 7, startedAtEpochMs = start)

    private fun build(
        inputs: PacketInputs = PacketInputs.NO_PROFILE,
        battery: Int = 80,
        now: Long = start,
        a: SosState.SosActive = active,
    ) = PacketBuilder.build(a, inputs, battery, now)

    @Test fun manufacturerDataIsCnPlus18() {
        val bytes = build().manufacturerData
        assertEquals(SosProtocol.MANUFACTURER_DATA_SIZE, bytes.size)
        assertEquals(20, bytes.size)
        assertEquals(0x43, bytes[0].toInt() and 0xFF)
        assertEquals(0x4E, bytes[1].toInt() and 0xFF)
        val decoded = SosCodec.decode(SosProtocol.COMPANY_ID, bytes)
        assertTrue(decoded is DecodeResult.Ok)
    }

    @Test fun fieldsComeFromSources() {
        val p = build().packet
        assertEquals(active.sessionId, p.sessionId)
        assertEquals(7, p.seqNum)
        assertEquals(5, p.ttl)
        assertEquals(0, p.hopCount)
        assertEquals(1, p.headcount)
        assertEquals(SosProtocol.BARO_NOT_AVAILABLE, p.baroPressureRaw)
        assertEquals(0xFFFF, p.baroPressureRaw)
        assertEquals(ActivityState.INCONCLUSIVE, p.activityState)
        assertEquals(false, p.baroCalibrated)
        assertEquals(0, p.segIdx)
        assertEquals(1, p.segTotal)
        assertEquals(HealthInfo.NONE, p.health)
    }

    @Test fun batteryIsCopiedUnrounded() {
        assertEquals(37, build(battery = 37).packet.batteryPct)
        assertEquals(0, build(battery = -3).packet.batteryPct)
        assertEquals(100, build(battery = 140).packet.batteryPct)
    }

    @Test fun durationIsWholeMinutesFromStart() {
        assertEquals(0, build(now = start + 59_999).packet.sosDurationMin)
        assertEquals(1, build(now = start + 60_000).packet.sosDurationMin)
        assertEquals(12, build(now = start + 12 * 60_000 + 59_000).packet.sosDurationMin)
    }

    @Test fun negativeWallDeltaGivesZeroDuration() {
        assertEquals(0, build(now = start - 3_600_000).packet.sosDurationMin)
    }

    @Test fun durationClampsAt65535() {
        assertEquals(65535, build(now = start + 70_000L * 60_000L).packet.sosDurationMin)
    }

    @Test fun headcountClamped() {
        assertEquals(1, build(inputs = PacketInputs(0, HealthInfo.NONE)).packet.headcount)
        assertEquals(255, build(inputs = PacketInputs(999, HealthInfo.NONE)).packet.headcount)
        assertEquals(4, build(inputs = PacketInputs(4, HealthInfo.NONE)).packet.headcount)
    }

    @Test fun noProfileGivesZeroHealthBytes() {
        val bytes = build().manufacturerData
        // "CN" (2) + yük baytları 15..17 = üretici verisinin 17..19. baytları.
        assertEquals(0, bytes[17].toInt())
        assertEquals(0, bytes[18].toInt())
        assertEquals(0, bytes[19].toInt())
    }

    @Test fun withdrawnConsentZeroesNextPacket() {
        val full = HealthInfo(
            bloodType = BloodType.O_NEG,
            ageGroup = AgeGroup.AGE_65_PLUS,
            gender = Gender.FEMALE,
            allergies = setOf(Allergy.LATEX),
            chronicConditions = setOf(ChronicCondition.ANTICOAGULANT),
        )
        val before = build(inputs = PacketInputs(3, full)).manufacturerData
        assertNotEquals(0, before[17].toInt())
        assertNotEquals(0, before[18].toInt())
        assertNotEquals(0, before[19].toInt())
        // Tüm rızalar geri alındı → tüm alanlar null; bir sonraki seq'in paketi.
        val after = build(inputs = PacketInputs(3, HealthInfo()), a = active.copy(seq = 8)).manufacturerData
        assertEquals(0, after[17].toInt())
        assertEquals(0, after[18].toInt())
        assertEquals(0, after[19].toInt())
    }

    @Test fun builtPacketEqualsByContent() {
        assertEquals(build(), build())
        assertEquals(build().hashCode(), build().hashCode())
        assertNotEquals(build(), build(battery = 79))
    }
}
