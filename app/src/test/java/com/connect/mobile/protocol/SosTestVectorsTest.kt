package com.connect.mobile.protocol

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * OSP-84 (#1, K6): repo kökündeki protocol/test-vectors.json'u Kotlin çözücüsüyle doğrular. Backend (#14)
 * aynı dosyayı TypeScript çözücüsüyle okuyacak; iki taraf da aynı sonuçları vermek zorunda.
 *
 * Yol, Gradle'ın verdiği "connect.sosTestVectors" sistem özelliğinden gelir (app/build.gradle.kts);
 * IDE'den doğrudan çalıştırmaya karşı app/ dizinine göre yedek yol vardır. ignoreUnknownKeys = false:
 * dosyaya bilinmeyen alan eklenirse test düşer, şema sessizce kaymaz.
 */
class SosTestVectorsTest {
    private val json = Json { ignoreUnknownKeys = false }

    private val file: File = File(System.getProperty("connect.sosTestVectors") ?: "../protocol/test-vectors.json")

    private val doc: VectorFile by lazy {
        assertTrue("Test vektör dosyası bulunamadı: ${file.absolutePath}", file.isFile)
        json.decodeFromString(VectorFile.serializer(), file.readText())
    }

    @Test fun headerAndConstantsMatchKotlin() {
        assertEquals("connect-sos-test-vectors", doc.schema)
        assertEquals(1, doc.schemaVersion)
        assertEquals("2.3", doc.specVersion)
        assertEquals("big-endian", doc.byteOrder)
        val c = doc.constants
        assertEquals(SosProtocol.COMPANY_ID, c.companyId)
        assertEquals(SosProtocol.magic().toHex(), c.magicHex)
        assertEquals(SosProtocol.PAYLOAD_SIZE, c.payloadLength)
        assertEquals(SosProtocol.MAX_HOPS, c.maxHops)
        assertEquals(SosProtocol.DEFAULT_TTL, c.defaultTtl)
        assertEquals(SosProtocol.BARO_OFFSET_HPA, c.baroOffsetHpa, 0.0)
        assertEquals(SosProtocol.BARO_NOT_AVAILABLE, c.baroNotAvailable)
    }

    @Test fun comparisonRuleIsDeclared() {
        // TS (#14) ve Kotlin aynı kurala uysun: ham alan normatif, hPa yuvarlanarak karşılaştırılır.
        assertEquals("exact", doc.comparison.packetFields)
        assertEquals("baroPressureRaw", doc.comparison.normativeBaroField)
        assertTrue(doc.comparison.baroPressureHpa.informative)
        assertEquals(2, doc.comparison.baroPressureHpa.decimals)
        assertTrue(doc.comparison.baroPressureHpa.rule.isNotBlank())
        assertTrue(doc.baroEncodingRule.isNotBlank())
    }

    @Test fun baroEncodingVectorsMatchKotlin() {
        assertTrue(doc.baroEncoding.size >= 7)
        assertEquals(doc.baroEncoding.size, doc.baroEncoding.map { it.id }.toSet().size)
        for (b in doc.baroEncoding) {
            val input: Double? = when (b.special) {
                null -> b.hPa
                "NaN" -> Double.NaN
                else -> throw AssertionError("${b.id}: bilinmeyen special ${b.special}")
            }
            if (b.special != null) assertEquals("${b.id}: special varken hPa null olmalı", null, b.hPa)
            assertEquals(b.id, b.expectedRaw, SosProtocol.baroRawFromHpa(input))
        }
    }

    @Test fun rejectOrderMatchesEnumOrder() {
        assertEquals(RejectReason.entries.map { it.name }, doc.rejectOrder)
    }

    @Test fun vectorIdsAreUnique() {
        val ids = doc.vectors.map { it.id }
        assertEquals(ids.toSet().size, ids.size)
        assertTrue(doc.vectors.all { it.manufacturerDataHex == it.manufacturerDataHex.uppercase() })
    }

    @Test fun everyRejectReasonIsCovered() {
        val covered = doc.vectors.mapNotNull { it.expected.reason }.toSet()
        assertEquals(RejectReason.entries.map { it.name }.toSet(), covered)
    }

    @Test fun allVectorsDecodeAsExpected() {
        assertTrue(doc.vectors.isNotEmpty())
        for (v in doc.vectors) {
            val result = SosCodec.decode(v.companyId, hex(v.manufacturerDataHex))
            when (v.expected.result) {
                "rejected" -> assertEquals(v.id, DecodeResult.Rejected(RejectReason.valueOf(v.expected.reason!!)), result)
                "ok" -> {
                    val actual = assertOk(v.id, result).toDto()
                    val expected = v.expected.packet ?: throw AssertionError("${v.id}: packet eksik")
                    // "comparison" kuralı: hPa dışındaki tüm alanlar birebir; hPa bilgi amaçlıdır ve
                    // dosyadaki ondalık sayısına yuvarlanarak karşılaştırılır (normatif alan baroPressureRaw).
                    assertEquals(v.id, expected.copy(baroPressureHpa = null), actual.copy(baroPressureHpa = null))
                    assertEquals(v.id, expected.baroPressureHpa?.roundTo(hpaDecimals), actual.baroPressureHpa?.roundTo(hpaDecimals))
                }
                else -> throw AssertionError("${v.id}: bilinmeyen sonuç ${v.expected.result}")
            }
        }
    }

    @Test fun roundTripVectorsReEncodeToTheSameBytes() {
        val roundTrips = doc.vectors.filter { it.roundTrip }
        assertTrue(roundTrips.isNotEmpty())
        for (v in roundTrips) {
            val packet = assertOk(v.id, SosCodec.decode(v.companyId, hex(v.manufacturerDataHex)))
            assertEquals(v.id, v.manufacturerDataHex, SosCodec.encodeManufacturerData(packet).toHex())
        }
        // roundTrip yalnızca geçerli paketlerde anlamlıdır.
        assertTrue(roundTrips.all { it.expected.result == "ok" })
    }

    /** Ondalık karşılaştırma için dosyadaki basamak sayısı. */
    private val hpaDecimals: Int get() = doc.comparison.baroPressureHpa.decimals

    private fun Double.roundTo(decimals: Int): Double {
        val scale = Math.pow(10.0, decimals.toDouble())
        return Math.round(this * scale) / scale
    }

    private fun assertOk(id: String, r: DecodeResult): SosPacket = when (r) {
        is DecodeResult.Ok -> r.packet
        is DecodeResult.Rejected -> throw AssertionError("$id: Ok bekleniyordu, ${r.reason} geldi")
    }

    /** Çözülmüş paketi JSON'daki biçime çevirir (rızasız alan null, hPa 2 basamağa yuvarlanmış). */
    private fun SosPacket.toDto() = PacketDto(
        version = SosProtocol.VERSION,
        segIdx = segIdx,
        segTotal = segTotal,
        sessionId = sessionId,
        seqNum = seqNum,
        ttl = ttl,
        hopCount = hopCount,
        headcount = headcount,
        batteryPct = batteryPct,
        sosDurationMin = sosDurationMin,
        baroPressureRaw = baroPressureRaw,
        // Ham değer (ör. 1155.3400000000001); yuvarlama karşılaştırmada "comparison" kuralına göre yapılır.
        baroPressureHpa = baroPressureHpa,
        activityState = activityState.code,
        baroCalibrated = baroCalibrated,
        consentMask = consentMask,
        bloodType = health.bloodType?.code,
        ageGroup = health.ageGroup?.code,
        gender = health.gender?.code,
        allergyFlags = health.allergies?.let(Allergy::toFlags),
        chronicFlags = health.chronicConditions?.let(ChronicCondition::toFlags),
    )

    @Serializable
    private data class VectorFile(
        val schema: String,
        val schemaVersion: Int,
        val specVersion: String,
        val byteOrder: String,
        val constants: Constants,
        val comparison: Comparison,
        val baroEncodingRule: String,
        val rejectOrder: List<String>,
        val vectors: List<Vector>,
        val baroEncoding: List<BaroEncoding>,
    )

    @Serializable
    private data class Comparison(
        val packetFields: String,
        val normativeBaroField: String,
        val baroPressureHpa: HpaComparison,
    )

    @Serializable
    private data class HpaComparison(
        val informative: Boolean,
        val decimals: Int,
        val rule: String,
    )

    /** hPa → ham değer kodlama vektörü; JSON'da sayı olmayan girdiler (NaN) "special" ile verilir. */
    @Serializable
    private data class BaroEncoding(
        val id: String,
        val description: String,
        val hPa: Double?,
        val special: String?,
        val expectedRaw: Int,
    )

    @Serializable
    private data class Constants(
        val companyId: Int,
        val magicHex: String,
        val payloadLength: Int,
        val maxHops: Int,
        val defaultTtl: Int,
        val baroOffsetHpa: Double,
        val baroNotAvailable: Int,
    )

    @Serializable
    private data class Vector(
        val id: String,
        val description: String,
        val companyId: Int,
        val manufacturerDataHex: String,
        val roundTrip: Boolean,
        val expected: Expected,
    )

    @Serializable
    private data class Expected(
        val result: String,
        val reason: String? = null,
        val packet: PacketDto? = null,
    )

    @Serializable
    private data class PacketDto(
        val version: Int,
        val segIdx: Int,
        val segTotal: Int,
        val sessionId: Long,
        val seqNum: Int,
        val ttl: Int,
        val hopCount: Int,
        val headcount: Int,
        val batteryPct: Int,
        val sosDurationMin: Int,
        val baroPressureRaw: Int,
        val baroPressureHpa: Double?,
        val activityState: Int,
        val baroCalibrated: Boolean,
        val consentMask: Int,
        val bloodType: Int?,
        val ageGroup: Int?,
        val gender: Int?,
        val allergyFlags: Int?,
        val chronicFlags: Int?,
    )
}
