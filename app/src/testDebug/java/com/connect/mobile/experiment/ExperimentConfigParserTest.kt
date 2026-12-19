package com.connect.mobile.experiment

import com.connect.mobile.relay.RelayConfig
import com.connect.mobile.relay.RelayScanMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * OSP-108 (S6-9, AC-S6-9.4, T-9.7): experiment_config.json ayrıştırıcısı. Her geçersiz girdi → varsayılanlar + hata
 * satırı, istisna yok; bilinmeyen anahtar → uyarı, dosya yine uygulanır.
 */
class ExperimentConfigParserTest {

    private val dir: File = kotlin.io.path.createTempDirectory("osp108-config").toFile()
    private val file = File(dir, ExperimentConfigParser.FILE_NAME)

    @After fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun load(text: String?): LoadedExperimentConfig {
        if (text == null) file.delete() else file.writeText(text)
        return ExperimentConfigParser.load(file)
    }

    /** Jira S6-9 madde 2'deki örnek dosya, yorumları çıkarılmış hâliyle. */
    private val jiraExample = """
        {"v":1,
         "relayAcceptHop":[0],
         "rescuerAcceptHop":[2],
         "relayConfig":{"hopLimit":3,"retransmissions":3,"txWindowMs":2000,"jitterMinMs":100,"jitterMaxMs":1000,"scanMode":"BALANCED"},
         "synthetic":{"ratePerMin":6,"durationMin":10,"sessions":1,"ttl":5,"hop":0,
                      "bodies":[{"headcount":1},{"headcount":9,"healthAll":true,"battery":5}]}}
    """.trimIndent()

    private fun assertDefaults(result: LoadedExperimentConfig) {
        assertFalse(result.applied)
        assertEquals(ExperimentConfig(), result.config)
        assertTrue("hata satırı olmalı", result.errors.isNotEmpty())
        assertTrue(result.errors.all { it.endsWith("defaults used") })
    }

    @Test fun t9_7_validFileIsApplied() {
        val result = load(jiraExample)
        assertTrue("hatalar: ${result.errors}", result.applied)
        assertTrue(result.errors.isEmpty())
        assertTrue(result.warnings.isEmpty())
        val c = result.config
        assertEquals(setOf(0), c.relayAcceptHop)
        assertEquals(setOf(2), c.rescuerAcceptHop)
        val relay = c.relayConfig!!.applyTo(RelayConfig.DEFAULT)
        assertEquals(3, relay.hopLimit)
        assertEquals(RelayScanMode.BALANCED, relay.scanMode)
        assertEquals(SyntheticConfig(6, 10, 1, 5, 0, listOf(SyntheticBody(1), SyntheticBody(9, true, 5))), c.synthetic)
    }

    @Test fun t9_7_invalidJsonGivesDefaultsAndError() {
        assertDefaults(load("""{"v":1, "relayAcceptHop": [0"""))
    }

    @Test fun t9_7_hopLimitSevenIsOutOfRelayConfigRange() {
        val result = load("""{"v":1,"relayConfig":{"hopLimit":7}}""")
        assertDefaults(result)
        assertTrue(result.errors.joinToString(), result.errors.any { "relayConfig" in it && "hopLimit" in it })
    }

    @Test fun t9_7_unknownKeyIsIgnoredWithWarningAndTheRestApplies() {
        val result = load("""{"v":1,"relayAcceptHop":[1],"colour":"red","synthetic":{"ratePerMin":12,"speed":3}}""")
        assertTrue(result.applied)
        assertTrue(result.errors.isEmpty())
        assertEquals(setOf(1), result.config.relayAcceptHop)
        assertEquals(12, result.config.synthetic.ratePerMin)
        assertEquals(2, result.warnings.size)
        assertTrue(result.warnings.any { "colour" in it })
        assertTrue(result.warnings.any { "synthetic.speed" in it })
    }

    @Test fun t9_7_emptyFileGivesDefaultsAndError() {
        assertDefaults(load(""))
        assertDefaults(load("   \n"))
    }

    @Test fun t9_7_missingFileGivesDefaultsAndError() {
        val result = load(null)
        assertDefaults(result)
        assertTrue("not found" in result.errors.single())
    }

    /** AC-S6-9.4: geçersiz değerlerin hiçbiri istisna atmaz; hepsi varsayılan + görünür hata. */
    @Test fun outOfRangeAndWrongTypesNeverThrow() {
        val bad = listOf(
            """[]""",
            """{"relayAcceptHop":[0]}""", // v yok
            """{"v":2}""",
            """{"v":1,"relayAcceptHop":[6]}""",
            """{"v":1,"relayAcceptHop":["1"]}""",
            """{"v":1,"rescuerAcceptHop":"2"}""",
            """{"v":1,"relayConfig":{"retransmissions":0}}""",
            """{"v":1,"relayConfig":{"txWindowMs":"2000"}}""",
            """{"v":1,"relayConfig":{"jitterMinMs":900,"jitterMaxMs":100}}""",
            """{"v":1,"relayConfig":{"scanMode":"TURBO"}}""",
            """{"v":1,"relayConfig":[]}""",
            """{"v":1,"synthetic":{"ratePerMin":0}}""",
            """{"v":1,"synthetic":{"durationMin":121}}""",
            """{"v":1,"synthetic":{"ttl":0,"hop":0}}""",
            """{"v":1,"synthetic":{"hop":6}}""",
            """{"v":1,"synthetic":{"sessions":3,"ratePerMin":30}}""", // 2 sn aralık < 3 oturumluk tur
            """{"v":1,"synthetic":{"bodies":[]}}""",
            """{"v":1,"synthetic":{"bodies":[{"headcount":0}]}}""",
            """{"v":1,"synthetic":{"bodies":[{"battery":101}]}}""",
            """{"v":1,"synthetic":{"bodies":[{"healthAll":"yes"}]}}""",
            """{"v":1,"synthetic":{"bodies":[5]}}""",
            """{"v":1,"synthetic":{"ratePerMin":1.5}}""",
            "null",
        )
        for (text in bad) {
            val result = ExperimentConfigParser.parse(text)
            assertFalse(text, result.applied)
            assertEquals(text, ExperimentConfig(), result.config)
            assertTrue(text, result.errors.isNotEmpty())
        }
    }

    @Test fun nullOrAbsentFiltersAcceptAllAndEmptyListAcceptsNone() {
        val absent = ExperimentConfigParser.parse("""{"v":1}""")
        assertTrue(absent.applied)
        assertNull(absent.config.relayAcceptHop)
        assertNull(absent.config.rescuerAcceptHop)
        val explicitNull = ExperimentConfigParser.parse("""{"v":1,"relayAcceptHop":null,"rescuerAcceptHop":null}""")
        assertNull(explicitNull.config.relayAcceptHop)
        val empty = ExperimentConfigParser.parse("""{"v":1,"relayAcceptHop":[]}""")
        assertEquals(emptySet<Int>(), empty.config.relayAcceptHop)
    }
}
