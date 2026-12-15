package com.connect.mobile.relay

import com.connect.mobile.protocol.DecodeResult
import com.connect.mobile.protocol.RejectReason
import com.connect.mobile.protocol.SosCodec
import com.connect.mobile.protocol.SosPacket
import com.connect.mobile.protocol.SosProtocol
import com.connect.mobile.protocol.hex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * OSP-100 (S6-1, AC-S6-1.1, AC-S6-1.2): başlık ayrıştırıcısı SosCodec ile aynı başlık kararlarını vermeli ve
 * gövde baytlarına (manufacturerData 10..19) hiç bakmamalı. Beklenen sonuçlar elle yazılmak yerine mümkün
 * olduğunca SosCodec.decode'un kendisinden alınır; iki uygulama kayarsa test düşer.
 */
class RelayHeaderParserTest {
    private val companyId = SosProtocol.COMPANY_ID

    /** Sprint 5 varsayılanı (SosTestVectorsTest "valid-minimal-sprint5-default" ile aynı baytlar). */
    private val base = hex("434E111234567800015001490000FFFF00000000")

    private fun parse(b: ByteArray?, cid: Int = companyId) = RelayHeaderParser.parse(cid, b)

    private fun ByteArray.with(i: Int, v: Int) = copyOf().also { it[i] = v.toByte() }

    /** T-1.1: SosCodec ile üretilen geçerli paketlerin 7 alanı birebir okunur. */
    @Test fun t1_1_validEncodedPacketsParseToTheSameFields() {
        val cases = listOf(
            SosPacket(sessionId = 0x12345678L, seqNum = 1, ttl = 5, hopCount = 0, batteryPct = 73),
            SosPacket(sessionId = 0x12345678L, seqNum = 1, ttl = 4, hopCount = 1, batteryPct = 73),
            SosPacket(sessionId = 0x12345678L, seqNum = 1, ttl = 0, hopCount = 5, batteryPct = 73),
            SosPacket(sessionId = 1L, seqNum = 0, batteryPct = 0),
            SosPacket(sessionId = 0xFFFF_FFFFL, seqNum = 65_535, batteryPct = 100),
            SosPacket(sessionId = 0xFFFF_FFFFL, seqNum = 1, batteryPct = 50),
            SosPacket(sessionId = 77L, seqNum = 0, batteryPct = 50, segIdx = 2, segTotal = 3),
            distinctivePacket(ttl = 3, hop = 2),
        )
        for (p in cases) {
            val h = parse(p.bytes()).okHeader()
            assertEquals(
                p.toString(),
                RelayHeader(SosProtocol.VERSION, p.segIdx, p.segTotal, p.sessionId, p.seqNum, p.ttl, p.hopCount),
                h,
            )
        }
        // İşaretsiz okuma: 0xFFFFFFFF negatif değil 4294967295 olmalı.
        assertEquals(4_294_967_295L, parse(SosPacket(sessionId = 0xFFFF_FFFFL, seqNum = 65_535, batteryPct = 1).bytes()).okHeader().sessionId)
        assertEquals(65_535, parse(SosPacket(sessionId = 1L, seqNum = 65_535, batteryPct = 1).bytes()).okHeader().seq)
    }

    @Test fun t1_2_foreignCompanyIdIsRejected() {
        assertEquals(RelayParseResult.Rejected(RejectReason.COMPANY_ID), parse(base, 0x004C))
        assertEquals(RejectReason.COMPANY_ID, SosCodec.decode(0x004C, base).rejectReasonOrNull())
    }

    /** T-1.3: magic/uzunluk; null ve boş dizi SosCodec ne döndürüyorsa (MAGIC) onu döndürür. */
    @Test fun t1_3_magicAndLengthMatchSosCodec() {
        val cx = base.with(1, 'X'.code)
        val len19 = base.copyOf(19)
        val len21 = base.copyOf(21)
        val one = byteArrayOf(0x43)
        assertEquals(RelayParseResult.Rejected(RejectReason.MAGIC), parse(cx))
        assertEquals(RelayParseResult.Rejected(RejectReason.LEN), parse(len19))
        assertEquals(RelayParseResult.Rejected(RejectReason.LEN), parse(len21))
        for (b in listOf(null, ByteArray(0), one, cx, len19, len21)) {
            assertEquals(b?.size.toString(), SosCodec.decode(companyId, b).rejectReasonOrNull(), parse(b).rejectReasonOrNull())
        }
        assertEquals(RelayParseResult.Rejected(RejectReason.MAGIC), parse(null))
        assertEquals(RelayParseResult.Rejected(RejectReason.MAGIC), parse(ByteArray(0)))
    }

    @Test fun t1_4_versionAndSegment() {
        assertEquals(RejectReason.VERSION, parse(base.with(2, 0x21)).rejectReasonOrNull())
        assertEquals(RejectReason.VERSION, parse(base.with(2, 0x01)).rejectReasonOrNull())
        assertEquals(RejectReason.SEGMENT, parse(base.with(2, 0x15)).rejectReasonOrNull()) // segIdx 1 ≥ segTotal 1
        assertEquals(RejectReason.SEGMENT, parse(base.with(2, 0x10)).rejectReasonOrNull()) // segTotal 0
        for (h in listOf(0x21, 0x01, 0x15, 0x10)) {
            val b = base.with(2, h)
            assertEquals(SosCodec.decode(companyId, b).rejectReasonOrNull(), parse(b).rejectReasonOrNull())
        }
    }

    @Test fun t1_5_sessionAndRouting() {
        val session0 = base.copyOf().also { for (i in 3..6) it[i] = 0 }
        assertEquals(RejectReason.SESSION_ZERO, parse(session0).rejectReasonOrNull())
        assertEquals(RejectReason.ROUTING_ZERO, parse(base.with(9, 0x00)).rejectReasonOrNull())
        assertEquals(RejectReason.HOPS_EXCEEDED, parse(base.with(9, 0x46)).rejectReasonOrNull())
        assertEquals(RejectReason.HOPS_EXCEEDED, parse(base.with(9, 0x0F)).rejectReasonOrNull())
        assertEquals(RejectReason.HOPS_EXCEEDED, parse(base.with(9, 0x5F)).rejectReasonOrNull())
        for (b in listOf(session0, base.with(9, 0x00), base.with(9, 0x46), base.with(9, 0x5F))) {
            assertEquals(SosCodec.decode(companyId, b).rejectReasonOrNull(), parse(b).rejectReasonOrNull())
        }
    }

    /** T-1.6: iki kusurlu pakette öncelik sırası SosCodec ile aynı (ilk ihlal edilen kural). */
    @Test fun t1_6_twoDefectsKeepSosCodecPriority() {
        val badMagicSession0 = base.copyOf().also {
            it[1] = 'X'.code.toByte()
            for (i in 3..6) it[i] = 0
        }
        val badVersionHop6 = base.with(2, 0x21).with(9, 0x46)
        assertEquals(RejectReason.MAGIC, parse(badMagicSession0).rejectReasonOrNull())
        assertEquals(RejectReason.VERSION, parse(badVersionHop6).rejectReasonOrNull())
        assertEquals(SosCodec.decode(companyId, badMagicSession0).rejectReasonOrNull(), parse(badMagicSession0).rejectReasonOrNull())
        assertEquals(SosCodec.decode(companyId, badVersionHop6).rejectReasonOrNull(), parse(badVersionHop6).rejectReasonOrNull())
    }

    /**
     * T-1.7 (özellik, seed 42): 10 000 rastgele "CN" önekli 20 baytlık dizi. SosCodec başlık düzeyinde
     * reddederse ayrıştırıcı aynı nedenle reddeder; SosCodec Ok ise ayrıştırıcı aynı alanlarla Ok döner.
     */
    @Test fun t1_7_randomPacketsAgreeWithSosCodec() {
        val tally = checkAgainstSosCodec(Random(42), count = 10_000) { r -> randomPacket(r) }
        assertEquals(10_000, tally.values.sum())
    }

    /**
     * T-1.7 ek: tamamen rastgele baytlarda sürüm çoğunlukla geçersiz olduğundan VERSION ağır basar. Bu ek koşu
     * başlık baytını çoğunlukla geçerli tutarak Ok / ROUTING_ZERO / HOPS_EXCEEDED / gövde reddi dallarının da
     * gerçekten karşılaştırıldığını garanti eder.
     */
    @Test fun t1_7b_biasedRandomPacketsCoverAllHeaderBranches() {
        val tally = checkAgainstSosCodec(Random(43), count = 10_000) { r ->
            randomPacket(r).also {
                if (r.nextInt(10) != 0) it[2] = 0x11
                if (r.nextInt(4) == 0) it[9] = r.nextInt(0, 7).toByte() // ttl 0, hop 0..6
                if (r.nextInt(2) == 0) it[10] = 1 // headcount geçerli
                if (r.nextInt(2) == 0) it[11] = 50 // pil geçerli
            }
        }
        for (k in listOf("OK", "ROUTING_ZERO", "HOPS_EXCEEDED", "VERSION", "SEGMENT", "BODY")) {
            assertTrue("$k dalı hiç denenmedi: $tally", (tally[k] ?: 0) > 0)
        }
    }

    private fun randomPacket(r: Random): ByteArray =
        SosProtocol.magic() + r.nextBytes(SosProtocol.PAYLOAD_SIZE)

    /** Karşılaştırma çekirdeği; hangi dalın kaç kez denendiğini döner. */
    private fun checkAgainstSosCodec(r: Random, count: Int, gen: (Random) -> ByteArray): Map<String, Int> {
        val tally = mutableMapOf<String, Int>()
        repeat(count) { i ->
            val b = gen(r)
            val copy = b.copyOf()
            val codec = SosCodec.decode(companyId, b)
            val relay = parse(b)
            val msg = "örnek $i: ${b.joinToString("") { "%02X".format(it) }}"
            val key = when (codec) {
                is DecodeResult.Ok -> {
                    val p = codec.packet
                    assertEquals(
                        msg,
                        RelayHeader(SosProtocol.VERSION, p.segIdx, p.segTotal, p.sessionId, p.seqNum, p.ttl, p.hopCount),
                        relay.okHeader(),
                    )
                    "OK"
                }
                is DecodeResult.Rejected -> if (codec.reason in HEADER_REJECT_REASONS) {
                    assertEquals(msg, RelayParseResult.Rejected(codec.reason), relay)
                    codec.reason.name
                } else {
                    checkBodyReject(msg, codec.reason, b, relay)
                    "BODY"
                }
            }
            assertTrue("$msg: girdi dizisi değişti", copy.contentEquals(b))
            tally[key] = (tally[key] ?: 0) + 1
        }
        return tally
    }

    /**
     * SosCodec gövde kuralıyla reddettiğinde ayrıştırıcının beklenen sonucu. SosCodec sırası:
     * … SESSION_ZERO, HEADCOUNT_ZERO, BATTERY_RANGE, ROUTING_ZERO, HOPS_EXCEEDED, ACTIVITY_INVALID, BLOOD_RANGE, AGE_RANGE.
     * - ACTIVITY_INVALID / BLOOD_RANGE / AGE_RANGE: routing kontrolleri SosCodec'te zaten geçilmiştir, yani başlık
     *   tamamen geçerlidir → ayrıştırıcı Ok dönmek ZORUNDA ve alanlar baytlardan elle hesaplananla aynı olmalı.
     * - HEADCOUNT_ZERO / BATTERY_RANGE: routing henüz denetlenmemiştir → ayrıştırıcı Ok, ROUTING_ZERO veya
     *   HOPS_EXCEEDED dönebilir; ama verdiği red routing baytında gerçekten bulunmalı, Ok ise alanlar doğru olmalı.
     */
    private fun checkBodyReject(msg: String, codecReason: RejectReason, b: ByteArray, relay: RelayParseResult) {
        val expected = manualHeader(b)
        val ttl = expected.ttl
        val hop = expected.hop
        // Routing baytından elle çıkarılan doğru başlık kararı (ayrıştırıcıya ve SosCodec'e dayanmadan).
        val routingVerdict: RejectReason? = when {
            ttl == 0 && hop == 0 -> RejectReason.ROUTING_ZERO
            hop > SosProtocol.MAX_HOPS -> RejectReason.HOPS_EXCEEDED
            else -> null
        }
        when (codecReason) {
            RejectReason.ACTIVITY_INVALID, RejectReason.BLOOD_RANGE, RejectReason.AGE_RANGE -> {
                assertEquals("$msg: SosCodec routing'i geçti, routing geçerli olmalı", null, routingVerdict)
                assertEquals(msg, RelayParseResult.Ok(expected), relay)
            }
            RejectReason.HEADCOUNT_ZERO, RejectReason.BATTERY_RANGE -> {
                if (routingVerdict == null) {
                    assertEquals(msg, RelayParseResult.Ok(expected), relay)
                } else {
                    assertEquals(msg, RelayParseResult.Rejected(routingVerdict), relay)
                }
            }
            else -> throw AssertionError("$msg: beklenmeyen gövde nedeni $codecReason")
        }
    }

    /**
     * Başlık alanlarını §6.1 bayt tablosuna göre ELLE hesaplar (ayrıştırıcıyı ve SosCodec'i kullanmaz):
     * indeks 2 başlık, 3..6 sessionId (big-endian, işaretsiz), 7..8 seq, 9 routing (ttl üst, hop alt nibble).
     */
    private fun manualHeader(b: ByteArray): RelayHeader {
        fun u(i: Int) = b[i].toInt() and 0xFF
        return RelayHeader(
            version = u(2) shr 4,
            segIdx = (u(2) shr 2) and 0x3,
            segTotal = u(2) and 0x3,
            sessionId = (u(3).toLong() shl 24) + (u(4).toLong() shl 16) + (u(5).toLong() shl 8) + u(6).toLong(),
            seq = u(7) * 256 + u(8),
            ttl = u(9) shr 4,
            hop = u(9) and 0xF,
        )
    }

    /** T-1.8 (AC-S6-1.2): gövde kurallarını çiğneyen ama başlığı geçerli paketler Ok; SosCodec ise reddeder. */
    @Test fun t1_8_bodyDefectsAreIgnored() {
        val cases = mapOf(
            RejectReason.HEADCOUNT_ZERO to base.with(10, 0x00),
            RejectReason.BATTERY_RANGE to base.with(11, 0xFF),
            RejectReason.ACTIVITY_INVALID to base.with(16, 0xC0),
            RejectReason.BLOOD_RANGE to base.with(18, 0x90),
            RejectReason.AGE_RANGE to base.with(18, 0x06),
        )
        val expected = parse(base).okHeader()
        for ((codecReason, b) in cases) {
            assertEquals(codecReason, SosCodec.decode(companyId, b).rejectReasonOrNull())
            assertEquals(codecReason.name, expected, parse(b).okHeader())
        }
    }

    /** T-1.9 (özellik, seed 7): sabit geçerli başlık + 1 000 rastgele gövde (indeks 10..19) → hep aynı Ok. */
    @Test fun t1_9_bodyBytesNeverChangeTheResult() {
        val r = Random(7)
        val expected = parse(base)
        assertTrue(expected is RelayParseResult.Ok)
        repeat(1_000) {
            val b = base.copyOf()
            for (i in 10..19) b[i] = r.nextInt(256).toByte()
            assertEquals(expected, parse(b))
        }
    }

    /** AC-S6-1.2 ek: başlığı reddedilen pakette de gövde sonucu değiştirmez (red nedeni sabit kalır). */
    @Test fun bodyBytesNeverChangeARejection() {
        val r = Random(8)
        val rejected = listOf(base.with(2, 0x21), base.with(9, 0x00), base.with(9, 0x46), base.with(2, 0x10))
        for (h in rejected) {
            val expected = parse(h)
            assertTrue(expected is RelayParseResult.Rejected)
            repeat(200) {
                val b = h.copyOf()
                for (i in 10..19) b[i] = r.nextInt(256).toByte()
                assertEquals(expected, parse(b))
            }
        }
    }

    /** §6.1 bayt tablosundaki indeksler sabitlenir (routing = indeks 9 = yük baytı 7); kayarsa test düşer. */
    @Test fun headerIndicesMatchTheContract() {
        assertEquals(2, RelayHeaderParser.HEADER_INDEX)
        assertEquals(3, RelayHeaderParser.SESSION_INDEX)
        assertEquals(7, RelayHeaderParser.SEQ_INDEX)
        assertEquals(9, RelayHeaderParser.ROUTING_INDEX)
        assertEquals(9, RelayHeaderParser.LAST_HEADER_INDEX)
    }

    @Test fun keyIgnoresHop() {
        val a = parse(distinctivePacket(ttl = 5, hop = 0).bytes()).okHeader()
        val b = parse(distinctivePacket(ttl = 3, hop = 2).bytes()).okHeader()
        assertEquals(RelayKey(0xA1B2C3D4L, 0x1234, 0), a.key)
        assertEquals(a.key, b.key)
    }

    @Test fun neverThrowsOnArbitraryInput() {
        val r = Random(9)
        repeat(2_000) {
            val b = r.nextBytes(r.nextInt(0, 40))
            parse(b, if (r.nextBoolean()) companyId else r.nextInt(0, 0x10000))
        }
    }
}
