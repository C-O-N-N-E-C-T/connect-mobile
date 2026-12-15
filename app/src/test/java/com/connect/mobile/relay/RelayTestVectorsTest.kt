package com.connect.mobile.relay

import com.connect.mobile.protocol.RejectReason
import com.connect.mobile.protocol.SosCodec
import com.connect.mobile.protocol.hex
import com.connect.mobile.protocol.toHex
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * OSP-100 (S6-1, AC-S6-1.7, T-1.20): repo kökündeki protocol/relay-test-vectors.json'u aktarıcı ayrıştırıcısı ve
 * kurallarıyla doğrular. S6-3 (tarama/yayın) aynı dosyayı tüketir.
 *
 * Bu dosya bilerek protocol/test-vectors.json'dan AYRI: o dosyayı SosTestVectorsTest ignoreUnknownKeys = false
 * ile okur ve backend'de kopyası vardır; ona anahtar eklemek iki tarafı da kırardı. Burada da
 * ignoreUnknownKeys = false: dosyaya bilinmeyen alan eklenirse test düşer, şema sessizce kaymaz.
 *
 * Yol: Gradle "connect.relayTestVectors" özelliğiyle bu dosyanın mutlak yolunu verir (app/build.gradle.kts).
 * Özellik yoksa (IDE'den doğrudan çalıştırma) test-vectors.json'un kardeşi ya da app/ dizinine göre yedek yol.
 */
class RelayTestVectorsTest {
    private val json = Json { ignoreUnknownKeys = false }

    // Öncelik: Gradle'ın verdiği "connect.relayTestVectors" (dosya test girdisi olarak da bildirilir, değişince
    // testler önbellekten gelmez). Yoksa SOS vektör dosyasının kardeşi, o da yoksa app/ dizinine göre yedek yol.
    private val file: File = System.getProperty("connect.relayTestVectors")?.let(::File)
        ?: System.getProperty("connect.sosTestVectors")?.let { File(it).resolveSibling(FILE_NAME) }
        ?: File("../protocol/$FILE_NAME")

    private val doc: VectorFile by lazy {
        assertTrue("Relay test vektör dosyası bulunamadı: ${file.absolutePath}", file.isFile)
        json.decodeFromString(VectorFile.serializer(), file.readText())
    }

    @Test fun headerAndUniqueNames() {
        assertEquals(1, doc.version)
        val names = doc.vectors.map { it.name }
        assertEquals("tekrarlanan vektör adı", names.toSet().size, names.size)
        // Hex büyük harf (test-vectors.json ile aynı biçim).
        assertTrue(doc.vectors.all { v -> v.`in` == v.`in`?.uppercase() && v.out == v.out?.uppercase() })
    }

    /** Story'de "vector" işaretli her T-1.x vakası dosyada en az bir kez bulunmalı. */
    @Test fun storyVectorCasesArePresent() {
        val prefixes = listOf("t1.2-", "t1.3-", "t1.4-", "t1.5-", "t1.8-", "t1.10-", "t1.11-")
        for (p in prefixes) assertTrue("$p vektörü yok", doc.vectors.any { it.name.startsWith(p) })
        val reasons = doc.vectors.mapNotNull { it.reason }.toSet()
        assertEquals(HEADER_REJECT_REASONS.map { it.name }.toSet(), reasons)
        assertEquals(setOf("TTL_EXHAUSTED", "HOP_LIMIT"), doc.vectors.mapNotNull { it.why }.toSet())
        assertTrue(doc.vectors.any { it.`in` == null }) // T-1.3 null veri
        assertTrue(doc.vectors.any { it.`in` == "" }) // T-1.3 boş dizi
    }

    /** T-1.20: her vektörün expect/out/why/reason alanı ayrıştırıcı + kuralların sonucuyla birebir eşleşir. */
    @Test fun allVectorsBehaveAsExpected() {
        assertTrue(doc.vectors.size >= 25)
        for (v in doc.vectors) {
            val companyId = parseCompanyId(v.companyId)
            val input = v.`in`?.let(::hex)
            val config = RelayConfig(hopLimit = v.hopLimit)
            val parsed = RelayHeaderParser.parse(companyId, input)
            when (v.expect) {
                "reject" -> {
                    assertNull("${v.name}: reject'te out/why olmamalı", v.out ?: v.why)
                    val reason = RejectReason.valueOf(requireNotNull(v.reason) { "${v.name}: reason eksik" })
                    assertEquals(v.name, RelayParseResult.Rejected(reason), parsed)
                    // Başlık düzeyindeki red, SosCodec'in nedeniyle aynı olmalı.
                    assertEquals(v.name, reason, SosCodec.decode(companyId, input).rejectReasonOrNull())
                }
                "forward" -> {
                    assertNull("${v.name}: forward'da why/reason olmamalı", v.why ?: v.reason)
                    val d = RelayRules.decide(parsed.okHeader(), config)
                    val fwd = d as? RelayDecision.Forward ?: throw AssertionError("${v.name}: Forward bekleniyordu, $d")
                    val out = RelayRules.rewrite(requireNotNull(input), fwd.ttl, fwd.hop)
                    assertEquals(v.name, requireNotNull(v.out) { "${v.name}: out eksik" }, out.toHex())
                }
                "drop" -> {
                    assertNull("${v.name}: drop'ta out/reason olmamalı", v.out ?: v.reason)
                    val why = DropReason.valueOf(requireNotNull(v.why) { "${v.name}: why eksik" })
                    assertEquals(v.name, RelayDecision.Drop(why), RelayRules.decide(parsed.okHeader(), config))
                }
                else -> throw AssertionError("${v.name}: bilinmeyen expect ${v.expect}")
            }
        }
    }

    /** T-1.20: dosyaya bilinmeyen anahtar eklenirse okuma başarısız olur (ignoreUnknownKeys = false). */
    @Test fun unknownKeyFailsTheLoader() {
        val withUnknown = file.readText().replaceFirst("\"version\"", "\"extra\": 1, \"version\"")
        assertThrows(SerializationException::class.java) { json.decodeFromString(VectorFile.serializer(), withUnknown) }
        val vectorUnknown = file.readText().replaceFirst("\"name\"", "\"note\": \"x\", \"name\"")
        assertThrows(SerializationException::class.java) { json.decodeFromString(VectorFile.serializer(), vectorUnknown) }
    }

    /** "0xFFFF" biçimindeki şirket kimliğini sayıya çevirir. */
    private fun parseCompanyId(s: String): Int {
        require(s.startsWith("0x")) { "companyId 0x önekli olmalı: $s" }
        return s.removePrefix("0x").toInt(16)
    }

    @Serializable
    private data class VectorFile(
        val version: Int,
        val vectors: List<Vector>,
    )

    /**
     * Şema (story S6-1). `in` null olabilir: T-1.3 "null veri" vakası (ScanRecord'da üretici verisi yok) JSON'da
     * `"in": null` ile ifade edilir. out yalnızca forward'da, why yalnızca drop'ta, reason yalnızca reject'te.
     */
    @Serializable
    private data class Vector(
        val name: String,
        val companyId: String,
        val `in`: String?,
        val hopLimit: Int,
        val expect: String,
        val out: String? = null,
        val why: String? = null,
        val reason: String? = null,
    )

    private companion object {
        const val FILE_NAME = "relay-test-vectors.json"
    }
}
