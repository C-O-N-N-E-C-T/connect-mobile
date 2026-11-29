package com.connect.mobile.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Random

/** OSP-84 (#1): 18 baytlık kodlayıcı/çözücü birim testleri (spesifikasyon v2.3). */
class SosCodecTest {
    private val v1Hex = "434E111234567800015001490000FFFF00000000"
    private val v2Hex = "434E11DEADBEEFFFFF32C8649C40C87D601F65EF"

    private val fullHealthPacket = SosPacket(
        sessionId = 0xDEADBEEFL,
        seqNum = 65535,
        ttl = 3,
        hopCount = 2,
        headcount = 200,
        batteryPct = 100,
        sosDurationMin = 40000,
        baroPressureRaw = 51325,
        activityState = ActivityState.DETECTED,
        baroCalibrated = true,
        health = HealthInfo(
            bloodType = BloodType.AB_NEG,
            ageGroup = AgeGroup.AGE_65_PLUS,
            gender = Gender.OTHER,
            allergies = setOf(Allergy.ANTIBIOTICS, Allergy.LATEX),
            chronicConditions = ChronicCondition.entries.toSet(),
        ),
    )

    private fun decodeHex(h: String, companyId: Int = SosProtocol.COMPANY_ID) = SosCodec.decode(companyId, hex(h))

    private fun rejectReason(h: String): RejectReason? = (decodeHex(h) as? DecodeResult.Rejected)?.reason

    @Test fun v1MinimalPacketEncodesToKnownBytes() {
        assertEquals(v1Hex, SosCodec.encodeManufacturerData(minimalPacket()).toHex())
    }

    @Test fun v2HighBytesFullHealthEncodesAndDecodes() {
        assertEquals(v2Hex, SosCodec.encodeManufacturerData(fullHealthPacket).toHex())
        assertEquals(fullHealthPacket, decodeHex(v2Hex).okPacket())
    }

    @Test fun sizesMatchTheSpec() {
        assertEquals(18, SosCodec.encodePayload(minimalPacket()).size)
        assertEquals(20, SosCodec.encodeManufacturerData(minimalPacket()).size)
        // v1 tek paket başlığı 0x11 olmalı.
        assertEquals(0x11, SosCodec.encodePayload(minimalPacket())[0].toInt())
    }

    @Test fun randomPacketsRoundTrip() {
        // Sabit tohum: hata çıkarsa aynı paketle yeniden üretilebilir.
        val rnd = Random(84L)
        repeat(1000) {
            val p = randomPacket(rnd)
            val bytes = SosCodec.encodeManufacturerData(p)
            assertEquals(p, SosCodec.decode(SosProtocol.COMPANY_ID, bytes).okPacket())
            assertEquals(p, SosCodec.decodePayload(SosCodec.encodePayload(p)).okPacket())
        }
    }

    @Test fun bytesAbove0x80AreReadUnsigned() {
        val p = decodeHex(v2Hex).okPacket()
        assertEquals(3_735_928_559L, p.sessionId) // 0xDEADBEEF negatif Int'e düşmemeli.
        assertEquals(200, p.headcount)
        assertEquals(40000, p.sosDurationMin)
        assertEquals(51325, p.baroPressureRaw)
        // 0xFFFFFFFF en büyük sessionId; işaretsiz okunur ve geri yazılır.
        val max = minimalPacket().copy(sessionId = 0xFFFF_FFFFL, headcount = 255)
        assertEquals(max, SosCodec.decodePayload(SosCodec.encodePayload(max)).okPacket())
    }

    @Test fun seqNumUsesTwoBytes() {
        for (seq in listOf(0, 1, 255, 256, 0x8000, 65535)) {
            val p = minimalPacket().copy(seqNum = seq)
            val payload = SosCodec.encodePayload(p)
            assertEquals(seq ushr 8, payload[5].toInt() and 0xFF)
            assertEquals(seq and 0xFF, payload[6].toInt() and 0xFF)
            assertEquals(seq, SosCodec.decodePayload(payload).okPacket().seqNum)
        }
    }

    @Test fun baroBoundariesConvertWithRounding() {
        assertEquals(0, SosProtocol.baroRawFromHpa(500.0))
        assertEquals(51325, SosProtocol.baroRawFromHpa(1013.25))
        // (1155.34 - 500) * 100 = 65533.999…: kesme 65533 verirdi, round 65534 vermeli.
        assertEquals(0xFFFE, SosProtocol.baroRawFromHpa(1155.34))
        assertEquals(500.0, SosProtocol.baroHpaFromRaw(0)!!, 0.0)
        assertEquals(1013.25, SosProtocol.baroHpaFromRaw(51325)!!, 1e-9)
        assertEquals(1155.34, SosProtocol.baroHpaFromRaw(0xFFFE)!!, 1e-9)
        assertNull(SosProtocol.baroHpaFromRaw(0xFFFF))
    }

    @Test fun baroOutOfRangeOrMissingIsNotAvailable() {
        val na = SosProtocol.BARO_NOT_AVAILABLE
        assertEquals(na, SosProtocol.baroRawFromHpa(null))
        assertEquals(na, SosProtocol.baroRawFromHpa(Double.NaN))
        assertEquals(na, SosProtocol.baroRawFromHpa(Double.POSITIVE_INFINITY))
        assertEquals(na, SosProtocol.baroRawFromHpa(499.99)) // altta taşma (underflow) üretmez
        assertEquals(na, SosProtocol.baroRawFromHpa(1155.35))
        assertEquals(na, SosProtocol.baroRawFromHpa(-10.0))
        assertNull(minimalPacket().baroPressureHpa)
    }

    @Test fun eachRejectReasonIsProduced() {
        assertEquals(RejectReason.COMPANY_ID, (decodeHex(v1Hex, companyId = 0x004C) as DecodeResult.Rejected).reason)
        assertEquals(RejectReason.MAGIC, rejectReason("434F111234567800015001490000FFFF00000000"))
        assertEquals(RejectReason.LEN, rejectReason("434E111234567800015001490000FFFF000000"))
        assertEquals(RejectReason.LEN, rejectReason("434E111234567800015001490000FFFF0000000000"))
        assertEquals(RejectReason.VERSION, rejectReason("434E211234567800015001490000FFFF00000000"))
        assertEquals(RejectReason.VERSION, rejectReason("434E011234567800015001490000FFFF00000000"))
        assertEquals(RejectReason.SEGMENT, rejectReason("434E101234567800015001490000FFFF00000000"))
        assertEquals(RejectReason.SEGMENT, rejectReason("434E151234567800015001490000FFFF00000000"))
        assertEquals(RejectReason.SESSION_ZERO, rejectReason("434E110000000000015001490000FFFF00000000"))
        assertEquals(RejectReason.HEADCOUNT_ZERO, rejectReason("434E111234567800015000490000FFFF00000000"))
        assertEquals(RejectReason.BATTERY_RANGE, rejectReason("434E111234567800015001650000FFFF00000000"))
        assertEquals(RejectReason.BATTERY_RANGE, rejectReason("434E111234567800015001FF0000FFFF00000000"))
        assertEquals(RejectReason.ROUTING_ZERO, rejectReason("434E111234567800010001490000FFFF00000000"))
        assertEquals(RejectReason.HOPS_EXCEEDED, rejectReason("434E111234567800011601490000FFFF00000000"))
        assertEquals(RejectReason.HOPS_EXCEEDED, rejectReason("434E11123456780001FF01490000FFFF00000000"))
        assertEquals(RejectReason.ACTIVITY_INVALID, rejectReason("434E111234567800015001490000FFFFC0000000"))
        assertEquals(RejectReason.BLOOD_RANGE, rejectReason("434E111234567800015001490000FFFF00019000"))
        assertEquals(RejectReason.AGE_RANGE, rejectReason("434E111234567800015001490000FFFF00020600"))
    }

    @Test fun magicIsCheckedForNullShortAndEmptyData() {
        assertEquals(DecodeResult.Rejected(RejectReason.MAGIC), SosCodec.decode(SosProtocol.COMPANY_ID, null))
        assertEquals(DecodeResult.Rejected(RejectReason.MAGIC), SosCodec.decode(SosProtocol.COMPANY_ID, ByteArray(0)))
        assertEquals(DecodeResult.Rejected(RejectReason.MAGIC), SosCodec.decode(SosProtocol.COMPANY_ID, hex("43")))
        // Yalnızca magic, yük yok: magic doğru, uzunluk yanlış.
        assertEquals(DecodeResult.Rejected(RejectReason.LEN), SosCodec.decode(SosProtocol.COMPANY_ID, hex("434E")))
    }

    @Test fun rangeChecksIgnoreConsentBits() {
        // Rıza kapalıyken bile geçersiz kan grubu / yaş grubu kodu paketi bozuk yapar.
        assertEquals(RejectReason.BLOOD_RANGE, rejectReason("434E111234567800015001490000FFFF0000F000"))
        assertEquals(RejectReason.AGE_RANGE, rejectReason("434E111234567800015001490000FFFF00000F00"))
    }

    @Test fun rulesAreCheckedInSpecOrder() {
        // Her satır iki kuralı birden ihlal eder; enum sırasında önce gelen kod dönmeli.
        assertEquals(RejectReason.COMPANY_ID, (decodeHex("434F", companyId = 1) as DecodeResult.Rejected).reason)
        assertEquals(RejectReason.MAGIC, rejectReason("434F11"))
        assertEquals(RejectReason.LEN, rejectReason("434E21"))
        assertEquals(RejectReason.VERSION, rejectReason("434E200000000000010001FF0000FFFFC000FF00"))
        assertEquals(RejectReason.SEGMENT, rejectReason("434E100000000000010001FF0000FFFFC000FF00"))
        assertEquals(RejectReason.SESSION_ZERO, rejectReason("434E110000000000010000FF0000FFFFC000FF00"))
        assertEquals(RejectReason.HEADCOUNT_ZERO, rejectReason("434E111234567800010000FF0000FFFFC000FF00"))
        assertEquals(RejectReason.BATTERY_RANGE, rejectReason("434E111234567800010001FF0000FFFFC000FF00"))
        assertEquals(RejectReason.ROUTING_ZERO, rejectReason("434E111234567800010001490000FFFFC000FF00"))
        assertEquals(RejectReason.HOPS_EXCEEDED, rejectReason("434E111234567800010601490000FFFFC000FF00"))
        assertEquals(RejectReason.ACTIVITY_INVALID, rejectReason("434E111234567800015001490000FFFFC000FF00"))
        assertEquals(RejectReason.BLOOD_RANGE, rejectReason("434E111234567800015001490000FFFF0000FF00"))
    }

    @Test fun reservedBitsAreIgnored() {
        // flags[4..0] ve consentMask[7..5] 1 olsa da paket kabul edilir; maske 0x1F ile kırpılır.
        val p = decodeHex("434E111234567800015001490000FFFF1FE00000").okPacket()
        assertEquals(ActivityState.INCONCLUSIVE, p.activityState)
        assertEquals(false, p.baroCalibrated)
        assertEquals(0, p.consentMask)
        // Yeniden kodlamada reserved bitler 0 yazılır.
        assertEquals(v1Hex, SosCodec.encodeManufacturerData(p).toHex())
    }

    @Test fun unconsentedHealthFieldsDecodeAsNull() {
        // Veri bitleri dolu ama rıza yalnızca yaş grubu için (V3).
        val p = decodeHex("434E1180000001123450030F005A0000BFE234FF").okPacket()
        assertEquals(0x02, p.consentMask)
        assertEquals(AgeGroup.AGE_18_64, p.health.ageGroup)
        assertNull(p.health.bloodType)
        assertNull(p.health.gender)
        assertNull(p.health.allergies)
        assertNull(p.health.chronicConditions)
    }

    @Test fun unconsentedHealthFieldsEncodeAsZeroBytes() {
        val payload = SosCodec.encodePayload(minimalPacket())
        assertArrayEquals(byteArrayOf(0, 0, 0), payload.copyOfRange(15, 18))
        // Yalnızca kronik rızası: diğer alanların bitleri kesinlikle 0.
        val p = minimalPacket().copy(health = HealthInfo(chronicConditions = setOf(ChronicCondition.ANTICOAGULANT)))
        assertEquals("100002", SosCodec.encodePayload(p).copyOfRange(15, 18).toHex())
    }

    @Test fun consentWithEmptyValuesIsDistinctFromNoConsent() {
        // Rıza verildi ama "belirtilmedi" / boş küme: rıza bitleri 1, veri bitleri 0; null'a dönüşmez.
        val p = minimalPacket().copy(
            health = HealthInfo(BloodType.UNSPECIFIED, AgeGroup.UNSPECIFIED, Gender.UNSPECIFIED, emptySet(), emptySet()),
        )
        val payload = SosCodec.encodePayload(p)
        assertEquals("1F0000", payload.copyOfRange(15, 18).toHex())
        assertEquals(p, SosCodec.decodePayload(payload).okPacket())
    }

    @Test fun decoderDoesNotModifyInput() {
        for (h in listOf(v1Hex, v2Hex, "434E1180000001123450030F005A0000BFE234FF", "434E2112")) {
            val input = hex(h)
            val copy = input.copyOf()
            SosCodec.decode(SosProtocol.COMPANY_ID, input)
            assertArrayEquals(copy, input)
        }
        val payload = hex(v1Hex).copyOfRange(2, 20)
        val copy = payload.copyOf()
        SosCodec.decodePayload(payload)
        assertArrayEquals(copy, payload)
    }

    @Test fun magicReturnsAFreshCopy() {
        val m = SosProtocol.magic()
        m[0] = 0
        assertArrayEquals(byteArrayOf(0x43, 0x4E), SosProtocol.magic())
        val mask = SosProtocol.magicMask()
        mask[1] = 0
        assertArrayEquals(byteArrayOf(-1, -1), SosProtocol.magicMask())
    }

    @Test fun decodePayloadChecksLengthWithoutMagic() {
        assertEquals(DecodeResult.Rejected(RejectReason.LEN), SosCodec.decodePayload(ByteArray(17)))
        assertEquals(DecodeResult.Rejected(RejectReason.LEN), SosCodec.decodePayload(hex(v1Hex)))
        assertEquals(minimalPacket(), SosCodec.decodePayload(hex(v1Hex).copyOfRange(2, 20)).okPacket())
    }

    @Test fun multiSegmentHeaderIsAccepted() {
        val p = minimalPacket().copy(segIdx = 2, segTotal = 3)
        val payload = SosCodec.encodePayload(p)
        assertEquals(0x1B, payload[0].toInt() and 0xFF)
        assertEquals(p, SosCodec.decodePayload(payload).okPacket())
    }

    @Test fun activityStatesRoundTrip() {
        for (a in ActivityState.entries) {
            for (cal in listOf(false, true)) {
                val p = minimalPacket().copy(activityState = a, baroCalibrated = cal)
                assertEquals(p, SosCodec.decodePayload(SosCodec.encodePayload(p)).okPacket())
            }
        }
    }

    private fun <T> Random.pick(values: List<T>): T = values[nextInt(values.size)]

    private fun Random.nullable(): Boolean = nextInt(4) == 0

    /** Tüm geçerli aralıkları kapsayan rastgele paket (rıza alanları rastgele null). */
    private fun randomPacket(r: Random): SosPacket {
        val segTotal = 1 + r.nextInt(3)
        val hop = r.nextInt(SosProtocol.MAX_HOPS + 1)
        val ttl = if (hop == 0) 1 + r.nextInt(15) else r.nextInt(16)
        return SosPacket(
            sessionId = 1L + (r.nextLong() and 0x7FFF_FFFF_FFFF_FFFFL) % SosProtocol.UINT32_MAX,
            seqNum = r.nextInt(65536),
            ttl = ttl,
            hopCount = hop,
            headcount = 1 + r.nextInt(255),
            batteryPct = r.nextInt(101),
            sosDurationMin = r.nextInt(65536),
            baroPressureRaw = r.nextInt(65536),
            activityState = r.pick(ActivityState.entries),
            baroCalibrated = r.nextBoolean(),
            health = HealthInfo(
                bloodType = if (r.nullable()) null else r.pick(BloodType.entries),
                ageGroup = if (r.nullable()) null else r.pick(AgeGroup.entries),
                gender = if (r.nullable()) null else r.pick(Gender.entries),
                allergies = if (r.nullable()) null else Allergy.fromFlags(r.nextInt(8)),
                chronicConditions = if (r.nullable()) null else ChronicCondition.fromFlags(r.nextInt(8)),
            ),
            segIdx = r.nextInt(segTotal),
            segTotal = segTotal,
        )
    }
}
