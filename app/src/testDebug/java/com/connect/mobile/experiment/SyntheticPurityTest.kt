package com.connect.mobile.experiment

import com.connect.mobile.protocol.SosCodec
import com.connect.mobile.protocol.SosProtocol
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * OSP-108 (S6-9, AC-S6-9.6, T-9.10): sentetik gövdeler yalnızca yapılandırmadaki sabit sentetik değerleri taşır;
 * gerçek kişisel veri (VictimProfileStore / victim.profile) hiç okunmaz.
 */
class SyntheticPurityTest {

    /** Byte 8..17'yi (kişi sayısı, pil, süre, basınç, durum, sağlık) beklenen sabitlerle bire bir kurar. */
    private fun expectedPayload(sid: Long, seq: Int, ttl: Int, hop: Int, headcount: Int, battery: Int, health: Triple<Int, Int, Int>): ByteArray {
        val b = ByteArray(SosProtocol.PAYLOAD_SIZE)
        b[0] = 0x11 // v1, seg 0/1
        b[1] = (sid ushr 24).toByte(); b[2] = (sid ushr 16).toByte(); b[3] = (sid ushr 8).toByte(); b[4] = sid.toByte()
        b[5] = (seq ushr 8).toByte(); b[6] = seq.toByte()
        b[7] = ((ttl shl 4) or hop).toByte()
        b[8] = headcount.toByte()
        b[9] = battery.toByte()
        // 10..11 süre 0, 12..13 basınç N/A (0xFFFF), 14 durum (INCONCLUSIVE, kalibre değil) kodlayıcıdan.
        val ref = SosCodec.encodePayload(SyntheticPackets.packet(sid, seq, SyntheticBody(headcount, false, battery), ttl, hop))
        for (i in 10..14) b[i] = ref[i]
        b[15] = health.first.toByte(); b[16] = health.second.toByte(); b[17] = health.third.toByte()
        return b
    }

    /** T-9.10: iki gövde varyantının kodlanmış baytları yalnızca yapılandırılan sentetik değerleri içerir. */
    @Test fun t9_10_bodyVariantsEncodeOnlyConfiguredSyntheticValues() {
        val sid = 0x0A0B0C0DL
        val plain = SyntheticPackets.manufacturerData(sid, 2, SyntheticBody(headcount = 1), ttl = 5, hop = 0)
        assertArrayEquals(
            SosProtocol.magic() + expectedPayload(sid, 2, 5, 0, headcount = 1, battery = SyntheticBody.DEFAULT_BATTERY, Triple(0, 0, 0)),
            plain,
        )

        val full = SyntheticPackets.manufacturerData(sid, 2, SyntheticBody(headcount = 9, healthAll = true, battery = 5), 5, 0)
        val payload = full.copyOfRange(SosProtocol.MAGIC_SIZE, full.size)
        assertEquals(9, payload[8].toInt())
        assertEquals(5, payload[9].toInt())
        // healthAll: rıza maskesi tüm 5 bit, değerler SYNTHETIC_HEALTH sabitleri (aynı girdi → aynı bayt, her zaman).
        assertEquals(0x1F, payload[15].toInt() and 0xFF)
        assertEquals(0x84, payload[16].toInt() and 0xFF) // O_NEG (8) << 4 | AGE_18_64 (4)
        assertEquals(0xFF, payload[17].toInt() and 0xFF) // OTHER (3) << 6 | tüm alerjiler 0x7 << 3 | tüm kronik 0x7
        val again = SyntheticPackets.manufacturerData(sid, 2, SyntheticBody(headcount = 9, healthAll = true, battery = 5), 5, 0)
        assertArrayEquals(full, again)
        assertEquals(SyntheticPackets.SYNTHETIC_HEALTH.consentMask, payload[15].toInt() and 0xFF)
    }

    /** T-9.10 saflık: debug deney paketi victim.profile'ı (VictimProfileStore) içe aktarmaz ve ona başvurmaz. */
    @Test fun t9_10_experimentPackageNeverReadsTheVictimProfile() {
        val dir = File("src/debug/java/com/connect/mobile/experiment")
        val files = dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue("debug deney paketi bulunamadı: ${dir.absolutePath}", files.size >= 5)
        val offenders = files.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, line ->
                // Yalnızca kod satırları (yorumlar "victim.profile okunmaz" diyebilir).
                val code = line.trim()
                val isComment = code.startsWith("//") || code.startsWith("*") || code.startsWith("/*")
                "${f.name}:${i + 1}".takeIf {
                    !isComment && ("victim.profile" in code || "VictimProfileStore" in code || "profileStore" in code)
                }
            }
        }
        assertTrue("victim.profile başvurusu: $offenders", offenders.isEmpty())
    }
}
