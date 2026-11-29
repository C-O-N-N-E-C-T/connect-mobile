package com.connect.mobile.data.victims

import com.connect.mobile.data.db.entity.DiscoveredVictimEntity
import com.connect.mobile.data.db.entity.SyncStatus
import com.connect.mobile.protocol.ActivityState
import com.connect.mobile.protocol.AgeGroup
import com.connect.mobile.protocol.Allergy
import com.connect.mobile.protocol.BloodType
import com.connect.mobile.protocol.ChronicCondition
import com.connect.mobile.protocol.Gender
import com.connect.mobile.protocol.HealthInfo
import com.connect.mobile.protocol.SosPacket
import com.connect.mobile.protocol.SosProtocol
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

/** OSP-85: SosPacket ↔ Room satırı eşlemesi (saf fonksiyonlar). */
class VictimMappingTest {
    private val observedAt = 1_700_000_000_000L
    private val now = observedAt + 5

    private fun packet(health: HealthInfo = HealthInfo.NONE, baroRaw: Int = SosProtocol.BARO_NOT_AVAILABLE) = SosPacket(
        sessionId = 0xFFFF_FFFFL,
        seqNum = 12,
        hopCount = 2,
        ttl = 3,
        headcount = 4,
        batteryPct = 57,
        sosDurationMin = 90,
        baroPressureRaw = baroRaw,
        activityState = ActivityState.DETECTED,
        health = health,
    )

    @Test fun packetWithoutConsentMapsHealthColumnsToNull() {
        val e = packet().toVictimEntity(rssi = -71, observedAtMs = observedAt, nowMs = now)
        assertEquals(0xFFFF_FFFFL, e.sessionId)
        assertEquals(12, e.lastSeqNum)
        assertEquals(observedAt, e.firstSeenAt)
        assertEquals(observedAt, e.seqFirstSeenAt)
        assertEquals(observedAt, e.lastSeenAt)
        assertEquals(now, e.updatedAt)
        assertEquals(4, e.headcount)
        assertEquals(57, e.batteryPct)
        assertEquals(90, e.sosDurationMin)
        assertNull("N/A basınç null olmalı", e.baroPressure)
        assertEquals(ActivityState.DETECTED, e.activityState)
        assertEquals(0, e.consentMask)
        assertNull(e.bloodType)
        assertNull(e.ageGroup)
        assertNull(e.gender)
        assertNull(e.allergyFlags)
        assertNull(e.chronicFlags)
        assertEquals(-71, e.lastRssi)
        assertEquals(2, e.lastHopCount)
        assertEquals(SyncStatus.PENDING, e.syncStatus)
    }

    @Test fun consentedHealthFieldsMapToCodesAndFlags() {
        val health = HealthInfo(
            bloodType = BloodType.O_NEG,
            ageGroup = AgeGroup.AGE_65_PLUS,
            gender = Gender.FEMALE,
            allergies = setOf(Allergy.ANTIBIOTICS, Allergy.LATEX),
            chronicConditions = setOf(ChronicCondition.KIDNEY_DIALYSIS),
        )
        val e = packet(health, baroRaw = SosProtocol.baroRawFromHpa(1013.25)).toVictimEntity(-50, observedAt, now)
        assertEquals(0x1F, e.consentMask)
        assertEquals(8, e.bloodType)
        assertEquals(5, e.ageGroup)
        assertEquals(1, e.gender)
        assertEquals(0x05, e.allergyFlags)
        assertEquals(0x04, e.chronicFlags)
        assertEquals(1013.25, e.baroPressure!!, 1e-9)
    }

    @Test fun consentWithEmptySetIsZeroNotNull() {
        // Boş küme = "rıza var, işaretli durum yok": 0 saklanır, null değil.
        val e = packet(HealthInfo(allergies = emptySet(), bloodType = BloodType.UNSPECIFIED)).toVictimEntity(-1, observedAt, now)
        assertEquals(0, e.allergyFlags)
        assertEquals(0, e.bloodType)
        assertNull(e.chronicFlags)
    }

    @Test fun entityRoundTripsToDomain() {
        val health = HealthInfo(bloodType = BloodType.A_POS, allergies = setOf(Allergy.NSAID))
        val d = packet(health).toVictimEntity(-60, observedAt, now).toDomain()
        assertEquals(health, d.health)
        assertEquals(ActivityState.DETECTED, d.activityState)
        assertNull(d.baroPressureHpa)
        assertEquals(observedAt, d.lastSeenAtMs)
        assertEquals(-60, d.lastRssi)
    }

    @Test fun unknownStoredCodeReadsAsNoValue() {
        val e = packet().toVictimEntity(-60, observedAt, now).copy(bloodType = 15, gender = 9)
        val d = e.toDomain()
        assertNull(d.health.bloodType)
        assertNull(d.health.gender)
    }

    @Test fun observationCopiesPayloadAndRequires18Bytes() {
        val raw = ByteArray(18) { it.toByte() }
        val o = packet().toObservationEntity(rssi = -80, rawPayload = raw, observedAtMs = observedAt)
        raw[0] = 99 // çağıranın dizisi değişse de saklanan kopya etkilenmez
        assertEquals(0.toByte(), o.rawPayload[0])
        assertArrayEquals(ByteArray(18) { it.toByte() }, o.rawPayload)
        assertEquals(12, o.seqNum)
        assertEquals(2, o.hopCount)
        assertEquals(-80, o.rssi)
        assertNull(o.location)
        assertEquals(SyncStatus.PENDING, o.syncStatus)
        for (size in listOf(0, 17, 19, 20)) {
            try {
                packet().toObservationEntity(-80, ByteArray(size), observedAt)
                fail("size $size must be rejected")
            } catch (e: IllegalArgumentException) {
                // beklenen
            }
        }
    }

    @Test fun schemaDefaultsMatchEnumNames() {
        // @ColumnInfo(defaultValue) derleme zamanı sabiti olmak zorunda; enum adıyla aynı kalmalı.
        assertEquals(ActivityState.INCONCLUSIVE.name, DiscoveredVictimEntity.ACTIVITY_STATE_DEFAULT)
        assertEquals(SyncStatus.PENDING.name, SyncStatus.DEFAULT)
        assertEquals(SosProtocol.PAYLOAD_SIZE, RAW_PAYLOAD_SIZE)
    }
}
