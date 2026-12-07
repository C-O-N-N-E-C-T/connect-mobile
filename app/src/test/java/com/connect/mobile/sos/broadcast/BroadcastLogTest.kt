package com.connect.mobile.sos.broadcast

import com.connect.mobile.auth.grant.MonotonicClock
import com.connect.mobile.protocol.AgeGroup
import com.connect.mobile.protocol.Allergy
import com.connect.mobile.protocol.BloodType
import com.connect.mobile.protocol.ChronicCondition
import com.connect.mobile.protocol.Gender
import com.connect.mobile.protocol.HealthInfo
import com.connect.mobile.protocol.SosPacket
import com.connect.mobile.readiness.RadioState
import com.connect.mobile.sos.AdvertisingError
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** OSP-88 (K4, FR-V-13): yayın günlüğü kayıtları, hata tekilleştirme ve sağlık verisi yasağı. */
@OptIn(ExperimentalCoroutinesApi::class)
class BroadcastLogTest {
    private val lines = mutableListOf<String>()
    private val clock = object : MonotonicClock {
        override fun elapsedRealtimeMillis(): Long = 81_234_567L
        override fun bootCount(): Int = 1
    }
    private var wall = 1_796_562_312_345L // 2026-12-06T13:05:12.345Z
    private val log = JsonlBroadcastLog({ lines += it }, { wall }, clock)

    private fun parsed(): List<JsonObject> = lines.map { Json.parseToJsonElement(it).jsonObject }
    private fun JsonObject.str(k: String) = getValue(k).jsonPrimitive.content

    @Test fun recordsHaveSchemaV1AndBothClocks() {
        log.start(sid = 2_940_372_823L, seq = 3, phase = AdvPhase.LOW_LATENCY, bat = 71)
        val r = parsed().single()
        assertEquals(1, r.getValue("v").jsonPrimitive.int)
        assertEquals("2026-12-06T13:05:12.345Z", r.str("ts"))
        assertEquals(81_234_567L, r.getValue("el").jsonPrimitive.long)
        assertEquals("start", r.str("ev"))
        assertEquals(2_940_372_823L, r.getValue("sid").jsonPrimitive.long)
        assertEquals(3, r.getValue("seq").jsonPrimitive.int)
        assertEquals("LOW_LATENCY", r.str("ph"))
        assertEquals(100, r.getValue("iv").jsonPrimitive.int)
        assertEquals(71, r.getValue("bat").jsonPrimitive.int)
    }

    @Test fun timestampAlwaysHasMilliseconds() {
        wall = 1_796_562_312_000L
        log.stopped(1L)
        assertEquals("2026-12-06T13:05:12.000Z", parsed().single().str("ts"))
    }

    @Test fun absentKeysAreOmitted() {
        log.update(sid = 5L, seq = 1, phase = AdvPhase.BALANCED, bat = null, onAir = true, heartbeat = false, lateMs = null)
        assertEquals(setOf("v", "ts", "el", "ev", "sid", "seq", "ph"), parsed().single().keys)
        lines.clear()
        log.update(sid = 5L, seq = 2, phase = AdvPhase.BALANCED, bat = 50, onAir = false, heartbeat = true, lateMs = 4_200L)
        val r = parsed().single()
        assertEquals("false", r.str("air"))
        assertEquals("true", r.str("hb"))
        assertEquals(4_200L, r.getValue("late").jsonPrimitive.long)
    }

    @Test fun everyEventUsesItsSchemaKeys() {
        log.start(1L, 0, AdvPhase.LOW_LATENCY, 80)
        log.onAir(1L, 0, AdvPhase.LOW_LATENCY, 1)
        log.update(1L, 1, AdvPhase.LOW_LATENCY, 80, onAir = true, heartbeat = true, lateMs = 0L)
        log.rotate(2L, 1L, 0)
        log.phase(AdvPhase.LOW_LATENCY, AdvPhase.BALANCED, 80)
        log.interrupted(2L, 0)
        log.error(2L, 0, AdvertisingError.INTERNAL_ERROR, LogOp.START)
        log.resumed(2L, 0, AdvPhase.BALANCED)
        log.stop(2L, 0)
        log.stopped(2L)
        val evs = parsed().map { it.str("ev") }
        assertEquals(listOf("start", "on_air", "update", "rotate", "phase", "interrupted", "error", "resumed", "stop", "stopped"), evs)
        parsed().forEach { assertTrue("unknown keys in $it", ALLOWED_KEYS.containsAll(it.keys)) }
        val byEv = parsed().associateBy { it.str("ev") }
        assertEquals(1, byEv.getValue("on_air").getValue("tx").jsonPrimitive.int)
        assertEquals(1L, byEv.getValue("rotate").getValue("psid").jsonPrimitive.long)
        assertEquals("LOW_LATENCY", byEv.getValue("phase").str("from"))
        assertEquals(250, byEv.getValue("phase").getValue("iv").jsonPrimitive.int)
        assertEquals("BLUETOOTH_OFF", byEv.getValue("interrupted").str("err"))
        assertEquals("start", byEv.getValue("error").str("op"))
    }

    @Test fun identicalConsecutiveErrorsWrittenOnceWithCount() {
        repeat(5) { log.error(9L, 10 + it, AdvertisingError.TOO_MANY_ADVERTISERS, LogOp.START) }
        assertEquals(1, lines.size)
        log.resumed(9L, 14, AdvPhase.BALANCED)
        val r = parsed()
        assertEquals(listOf("error", "error", "resumed"), r.map { it.str("ev") })
        assertFalse(r[0].containsKey("n"))
        assertEquals(5, r[1].getValue("n").jsonPrimitive.int)
        assertEquals("TOO_MANY_ADVERTISERS", r[1].str("err"))
        assertEquals(14, r[1].getValue("seq").jsonPrimitive.int)
    }

    @Test fun singleErrorHasNoSummary() {
        log.error(9L, 1, AdvertisingError.INTERNAL_ERROR, LogOp.DATA)
        log.stop(9L, 1)
        assertEquals(listOf("error", "stop"), parsed().map { it.str("ev") })
    }

    @Test fun differentErrorEndsRun() {
        log.error(9L, 1, AdvertisingError.INTERNAL_ERROR, LogOp.START)
        log.error(9L, 1, AdvertisingError.INTERNAL_ERROR, LogOp.START)
        log.error(9L, 1, AdvertisingError.INTERNAL_ERROR, LogOp.WATCHDOG)
        log.error(9L, 1, AdvertisingError.TOO_MANY_ADVERTISERS, LogOp.WATCHDOG)
        log.error(8L, 1, AdvertisingError.TOO_MANY_ADVERTISERS, LogOp.WATCHDOG)
        val r = parsed()
        assertEquals(5, r.size)
        assertEquals(2, r[1].getValue("n").jsonPrimitive.int)
        assertEquals("watchdog", r[2].str("op"))
        assertEquals("TOO_MANY_ADVERTISERS", r[3].str("err"))
        assertEquals(8L, r[4].getValue("sid").jsonPrimitive.long)
    }

    /**
     * Bütün bir oturum, her rızası ve değeri dolu bir profille: hiçbir satırda sağlık/rıza/kişi sayısı
     * anahtarı ya da yük baytlarının (15..17 ve tüm üretici verisi) onaltılık hâli yok.
     */
    @Test fun logNeverContainsHealthData() = runTest {
        val rig = BRig(this, broadcastLog = JsonlBroadcastLog({ lines += it }, { wall }, clock))
        rig.inputs.inputs = PacketInputs(
            9,
            HealthInfo(
                bloodType = BloodType.B_NEG,
                ageGroup = AgeGroup.AGE_65_PLUS,
                gender = Gender.OTHER,
                allergies = Allergy.entries.toSet(),
                chronicConditions = ChronicCondition.entries.toSet(),
            ),
        )
        rig.broadcaster.start(rig.active)
        runCurrent()
        rig.radio.completeStart()
        runCurrent()
        advanceTimeBy(BleSosBroadcaster.HEARTBEAT_MS)
        runCurrent()
        rig.radio.completeData()
        runCurrent()
        rig.bt.emit(RadioState.OFF)
        runCurrent()
        rig.bt.emit(RadioState.ON)
        runCurrent()
        rig.radio.completeStart(status = BleStatus.TOO_MANY_ADVERTISERS)
        runCurrent()
        advanceTimeBy(5_000L)
        runCurrent()
        rig.radio.completeStart()
        runCurrent()
        advanceTimeBy(IntervalPolicy.FIRST_PHASE_MS)
        runCurrent()
        rig.broadcaster.stop()
        runCurrent()
        rig.radio.completeStopped()
        runCurrent()

        val packets = rig.radio.starts.map { it.data } + rig.radio.dataSets.map { it.second }
        assertTrue(packets.isNotEmpty())
        assertTrue(packets.all { it[17].toInt() != 0 && it[18].toInt() != 0 && it[19].toInt() != 0 })
        val records = parsed()
        assertTrue(records.size >= 8)
        records.forEach { r ->
            assertTrue("unknown keys in $r", ALLOWED_KEYS.containsAll(r.keys))
            assertFalse(r.keys.any { it.contains("consent") || it.contains("health") || it.contains("headcount") })
        }
        lines.forEach { line ->
            packets.forEach { bytes ->
                assertFalse(line.contains(hex(bytes), ignoreCase = true))
                assertFalse(line.contains(hex(bytes.copyOfRange(17, 20)), ignoreCase = true))
            }
        }
        // Kişi sayısı 9 hiçbir değer olarak görünmez.
        records.forEach { r -> r.values.forEach { v -> assertNotEquals("9", v.jsonPrimitive.content) } }
        assertEquals(listOf("start", "on_air"), records.take(2).map { it.str("ev") })
        assertEquals("stopped", records.last().str("ev"))
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    @Test fun apiHasNoByteOrHealthParameters() {
        val forbidden = setOf(
            ByteArray::class.java,
            HealthInfo::class.java,
            SosPacket::class.java,
            PacketInputs::class.java,
            BuiltPacket::class.java,
        )
        val methods = BroadcastLog::class.java.methods + JsonlBroadcastLog::class.java.methods
        val offenders = methods.filter { m -> m.parameterTypes.any { it in forbidden } }
        assertTrue("forbidden parameter types: $offenders", offenders.isEmpty())
    }

    companion object {
        /** Tasarım §4.7.3. */
        val ALLOWED_KEYS = setOf(
            "v", "ts", "el", "ev", "sid", "seq", "psid", "ph", "from", "iv", "tx", "bat", "air", "hb", "late", "err", "op", "n",
        )
    }
}
