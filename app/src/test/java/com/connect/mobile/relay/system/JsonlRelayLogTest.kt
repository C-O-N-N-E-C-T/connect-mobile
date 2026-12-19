package com.connect.mobile.relay.system

import com.connect.mobile.auth.grant.MonotonicClock
import com.connect.mobile.protocol.SosPacket
import com.connect.mobile.relay.RelayConfig
import com.connect.mobile.relay.RelayEventRecorder
import com.connect.mobile.relay.RelayLog
import com.connect.mobile.relay.RelayOffWhy
import com.connect.mobile.relay.RelaySuspendWhy
import com.connect.mobile.relay.SuspendReason
import com.connect.mobile.sos.broadcast.JsonlBroadcastLogWriter
import com.connect.mobile.util.AppLogger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** OSP-103 (S6-4, AC-S6-4.6): relay_log.jsonl şeması (§6.4), döndürme ve gövde verisi yasağı. */
@OptIn(ExperimentalCoroutinesApi::class)
class JsonlRelayLogTest {
    @get:Rule val tmp = TemporaryFolder()

    private val clock = object : MonotonicClock {
        override fun elapsedRealtimeMillis(): Long = 81_234_567L
        override fun bootCount(): Int = 1
    }
    private val wall = 1_797_685_200_000L
    private val lines = mutableListOf<String>()
    private val log: RelayLog = JsonlRelayLog({ lines += it }, { wall }, clock)

    private fun parsed(): List<JsonObject> = lines.map { Json.parseToJsonElement(it).jsonObject }
    private fun JsonObject.str(k: String) = getValue(k).jsonPrimitive.content

    /** T-4.14: her olay türü; anahtarlar ve SIRALARI §6.4 ile aynı. */
    @Test fun t4_14_everyEventHasExactlyItsSchemaKeysInOrder() = runTest {
        val dir = tmp.newFolder()
        val fileLog = JsonlRelayLog(JsonlRelayLog.writer(dir, backgroundScope, AppLogger { }), { wall }, clock)
        val sid = 4_294_967_295L // işaretsiz 32 bitin en büyüğü
        fileLog.relayOn(50, RelayConfig.DEFAULT)
        fileLog.relayOff(RelayOffWhy.USER)
        fileLog.suspended(RelaySuspendWhy.BATTERY_LOW, 14)
        fileLog.resumed(20)
        fileLog.rxForwarded(sid, 3, 0, 1, 4, -61)
        fileLog.rxDropped(sid, 3, 0, 5, 0, -61, "ttl")
        fileLog.rxDroppedTotal("parse:MAGIC", 12)
        fileLog.rxFiltered(sid, 3, 0, 0, 40)
        fileLog.dup(sid, 3, 0, 250, listOf(0, 1, 2))
        fileLog.cycle(sid, 3, 0, 2, 3)
        fileLog.tx(sid, 3, 0, 1, true)
        fileLog.replaced(sid, 0, 2, 3)
        runCurrent()

        val records = File(dir, "relay_log.jsonl").readLines().map { Json.parseToJsonElement(it).jsonObject }
        val common = listOf("v", "ts", "el", "ev")
        val expected = listOf(
            "relay_on" to listOf("bat", "cfg"),
            "relay_off" to listOf("why"),
            "suspend" to listOf("why", "bat"),
            "resume" to listOf("bat"),
            "rx" to listOf("sid", "seq", "seg", "hop", "ttl", "rssi", "act"),
            "rx" to listOf("sid", "seq", "seg", "hop", "ttl", "rssi", "act", "why"),
            "rx" to listOf("act", "why", "n"),
            "rx" to listOf("sid", "seq", "seg", "hop", "act", "why", "n"),
            "dup" to listOf("sid", "seq", "seg", "n", "hops"),
            "cycle" to listOf("sid", "seq", "seg", "hop", "ttl"),
            "tx" to listOf("sid", "seq", "seg", "n", "air"),
            "replaced" to listOf("sid", "seg", "old", "new"),
        )
        assertEquals(expected.map { it.first }, records.map { it.str("ev") })
        expected.zip(records).forEach { (e, r) -> assertEquals(common + e.second, r.keys.toList()) }
        records.forEach { r ->
            assertEquals("1", r.str("v"))
            assertTrue(r.str("ts"), Regex("""\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}Z""").matches(r.str("ts")))
            assertEquals("81234567", r.str("el"))
        }
        assertEquals("4294967295", records[4].str("sid"))
        assertEquals("[0,1,2]", records[8].getValue("hops").toString())
    }

    @Test fun relayOnWritesTheWholeConfig() {
        log.relayOn(50, RelayConfig(hopLimit = 4, retransmissions = 2, txWindowMs = 1_500L, jitterMinMs = 50L, jitterMaxMs = 900L, perSessionMinIntervalMs = 4_000L))
        assertEquals(
            """{"hl":4,"rt":2,"tw":1500,"jmin":50,"jmax":900,"ri":4000,"sm":"BALANCED"}""",
            parsed().single().getValue("cfg").toString(),
        )
    }

    @Test fun reasonsUseTheSchemaNames() {
        assertEquals(listOf("user", "consent_withdrawn", "sos", "mode_change", "service_killed"), RelayOffWhy.entries.map { it.key })
        assertEquals(
            listOf("battery_low", "battery_unknown", "bt_off", "permission", "adv_error", "scan_error"),
            RelaySuspendWhy.entries.map { it.key },
        )
        assertEquals(
            "yalnız kendi SOS'unun suspend nedeni yok (relay_off sos)",
            listOf(SuspendReason.OWN_SOS),
            SuspendReason.entries.filter { RelaySuspendWhy.of(it) == null },
        )
        assertEquals(RelaySuspendWhy.entries.toSet(), SuspendReason.entries.mapNotNull { RelaySuspendWhy.of(it) }.toSet())
    }

    @Test fun unknownBatteryIsOmitted() {
        log.suspended(RelaySuspendWhy.BATTERY_UNKNOWN, null)
        assertFalse(parsed().single().containsKey("bat"))
    }

    /**
     * T-4.15: arayüzden gövde verisi geçemez. Derlenmiş sınıfta parametre adları olmadığından türler yansımayla,
     * adlar kaynak metninden denetlenir.
     */
    @Test fun t4_15_interfaceHasNoBodyParameters() {
        val forbiddenTypes = setOf<Class<*>>(ByteArray::class.java, SosPacket::class.java)
        val offenders = RelayLog::class.java.declaredMethods.filter { m ->
            m.parameterTypes.any { it in forbiddenTypes || it.name.contains("Health") }
        }
        assertTrue("$offenders", offenders.isEmpty())

        val source = File("src/main/java/com/connect/mobile/relay/RelayLog.kt").readText()
            .substringAfter("interface RelayLog {").substringBefore("companion object")
        val params = Regex("""fun \w+\(([^)]*)\)""").findAll(source)
            .flatMap { it.groupValues[1].split(",") }.map { it.trim() }.filter { it.isNotEmpty() }.toList()
        assertTrue("imzalar okunamadı: $params", params.size >= 30)
        val banned = listOf("headcount", "health", "blood", "age", "allergy", "chronic", "flags", "consent", "activity", "victim")
        params.forEach { p ->
            // "camelCase" adı ve türü sözcüklere ayrılır ki "message" gibi adlar "age" sayılmasın.
            val words = Regex("[A-Z]?[a-z]+").findAll(p).map { it.value.lowercase() }.toSet()
            assertTrue("yasak parametre: $p", words.none { it in banned })
        }
    }

    /** T-4.16: 1 MiB − 10 bayt dolu dosyaya 100 baytlık satır. */
    @Test fun t4_16_rotatesAtOneMebibyteAndReplacesOldDotOne() = runTest {
        val dir = tmp.newFolder()
        val current = File(dir, "relay_log.jsonl")
        val previous = File(dir, "relay_log.jsonl.1")
        val filler = ByteArray(JsonlBroadcastLogWriter.MAX_BYTES.toInt() - 10) { 'x'.code.toByte() }
        filler[filler.size - 1] = '\n'.code.toByte()
        current.writeBytes(filler)
        previous.writeText("eski\n")
        val line = "y".repeat(99) // + '\n' = 100 bayt

        val writer = JsonlRelayLog.writer(dir, backgroundScope, AppLogger { })
        writer.append(line)
        runCurrent()

        assertEquals(filler.size.toLong(), previous.length())
        assertEquals("$line\n", current.readText())
        assertEquals(setOf("relay_log.jsonl", "relay_log.jsonl.1"), dir.list()!!.toSet())
    }

    /** Bir boşaltmanın en kötü hâli (iki dolu harita + nedenler) yazıcı kuyruğuna sığar. */
    @Test fun oneFlushFitsTheWriterQueue() {
        assertTrue(2 * RelayEventRecorder.MAX_KEYS + 32 <= JsonlRelayLog.QUEUE_CAPACITY)
    }
}
