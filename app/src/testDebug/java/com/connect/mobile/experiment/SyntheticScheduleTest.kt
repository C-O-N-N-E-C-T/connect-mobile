package com.connect.mobile.experiment

import com.connect.mobile.protocol.DecodeResult
import com.connect.mobile.protocol.SosCodec
import com.connect.mobile.protocol.SosProtocol
import com.connect.mobile.sos.broadcast.AdvParams
import com.connect.mobile.sos.broadcast.AdvPhase
import com.connect.mobile.sos.broadcast.BleAdvertiserPort
import com.connect.mobile.sos.broadcast.BleCallbacks
import com.connect.mobile.sos.broadcast.BleFailure
import com.connect.mobile.sos.broadcast.BleStatus
import com.connect.mobile.sos.broadcast.FakeBleAdvertiser
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

/**
 * OSP-108 (S6-9): sentetik üreteç zamanlaması, sanal saatle (runTest). Test adları Jira OSP-108 T-9.x numaralarıdır.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SyntheticScheduleTest {

    /**
     * setData anlarını kaydeden ve onDataSet geri çağrısını üreten sahte yayıncı (OSP-88 FakeBleAdvertiser üzerine;
     * ortak sahte onDataSet üretmez). [autoAck] true iken istek anında [ackStatuses] sırasıyla (boşsa SUCCESS) yanıtlanır;
     * false iken yanıtlar [ack] ile elle, gecikmeli verilir.
     */
    private class TimedAdvertiser(val fake: FakeBleAdvertiser, private val clock: () -> Long) : BleAdvertiserPort by fake {
        val setDataTimes = mutableListOf<Long>()
        var autoAck = true
        val ackStatuses = ArrayDeque<BleStatus>()
        private var callbacks: BleCallbacks? = null
        private var gen = 0

        override fun start(generation: Int, params: AdvParams, manufacturerData: ByteArray, callbacks: BleCallbacks): BleFailure? {
            this.callbacks = callbacks
            gen = generation
            return fake.start(generation, params, manufacturerData, callbacks)
        }

        override fun setData(generation: Int, manufacturerData: ByteArray): BleFailure? =
            fake.setData(generation, manufacturerData).also {
                if (it == null) {
                    setDataTimes += clock()
                    if (autoAck) ack(ackStatuses.removeFirstOrNull() ?: BleStatus.SUCCESS)
                }
            }

        fun ack(status: BleStatus) = callbacks!!.onDataSet(gen, status)
    }

    private class Rig(scope: TestScope, config: SyntheticConfig, seed: Int = 7) {
        val clock: () -> Long = { scope.testScheduler.currentTime }
        val fake = FakeBleAdvertiser().apply {
            now = clock
            autoStartStatus = BleStatus.SUCCESS
        }
        val advertiser = TimedAdvertiser(fake, clock)
        val lines = mutableListOf<String>()
        val schedule = SyntheticSchedule(
            config = config,
            advertiser = advertiser,
            log = SyntheticLog(append = { lines += it }, wallClock = { 1_700_000_000_000L + clock() }, elapsedClock = clock),
            clock = clock,
            random = Random(seed),
        )
        var outcome: SyntheticOutcome? = null
        var finishedAt: Long? = null

        fun events(): List<JsonObject> = lines.map { Json.parseToJsonElement(it) as JsonObject }
    }

    private fun TestScope.runToEnd(rig: Rig) {
        backgroundScope.launch {
            rig.outcome = rig.schedule.run()
            rig.finishedAt = testScheduler.currentTime
        }
        runCurrent()
    }

    private fun decodeOk(data: ByteArray) =
        (SosCodec.decode(SosProtocol.COMPANY_ID, data) as? DecodeResult.Ok)?.packet
            ?: throw AssertionError("decode Ok değil: ${SosCodec.decode(SosProtocol.COMPANY_ID, data)}")

    // --- T-9.1 / AC-S6-9.1 ---

    @Test fun t9_1_sixPerMinuteForTenMinutesGives59SetDataAndStopsAt600s() = runTest {
        val rig = Rig(this, SyntheticConfig(ratePerMin = 6, durationMin = 10))
        runToEnd(rig)
        advanceTimeBy(600_000)
        runCurrent()

        val start = rig.fake.starts.single()
        assertEquals(1, decodeOk(start.data).seqNum)
        assertEquals(listOf(0L), rig.fake.startTimes.map { it.second })
        assertEquals(59, rig.fake.dataSets.size)
        assertEquals((1..59).map { it * 10_000L }, rig.advertiser.setDataTimes)
        assertEquals((2..60).toList(), rig.fake.dataSets.map { decodeOk(it.second).seqNum })
        val sid = decodeOk(start.data).sessionId
        assertTrue(rig.fake.dataSets.all { decodeOk(it.second).sessionId == sid })
        assertEquals(listOf(start.gen to 600_000L), rig.fake.stopTimes)
        assertEquals(SyntheticOutcome.Completed, rig.outcome)
        assertEquals(600_000L, rig.finishedAt)
        assertEquals(AdvPhase.LOW_LATENCY, start.params.phase)
    }

    // --- T-9.2 / AC-S6-9.1 (parametreli) ---

    @Test fun t9_2_ratesOneFiveTwelveWithTwoSessionsAlternateBodies() = runTest {
        val bodies = listOf(SyntheticBody(headcount = 1), SyntheticBody(headcount = 9, healthAll = true, battery = 5))
        for ((rate, interval) in listOf(1 to 60_000L, 5 to 12_000L, 12 to 5_000L)) {
            val config = SyntheticConfig(ratePerMin = rate, durationMin = 3, sessions = 2, bodies = bodies)
            assertEquals("rate $rate aralığı", interval, config.intervalMs)
            val rig = Rig(this, config, seed = rate)
            val t0 = testScheduler.currentTime // üç oran aynı sanal saatte arka arkaya koşar
            runToEnd(rig)
            advanceTimeBy(config.durationMs)
            runCurrent()

            val ids = rig.schedule.sessions.map { it.sessionId }
            assertEquals(2, ids.size)
            assertNotEquals(ids[0], ids[1])
            assertTrue(ids.all { it in 1L..SosProtocol.UINT32_MAX })
            assertEquals(bodies, rig.schedule.sessions.map { it.body })

            // Her setData'nın oturumu, gövdesi ve seq'i: seq = 1 + t / aralık (oturum başına).
            val packets = rig.fake.dataSets.map { decodeOk(it.second) }
            assertEquals(rig.advertiser.setDataTimes.size, packets.size)
            packets.zip(rig.advertiser.setDataTimes.map { it - t0 }).forEach { (p, t) ->
                val index = ids.indexOf(p.sessionId)
                assertEquals("t=$t oturum dilimi", (t / SyntheticSchedule.SLOT_MS % 2).toInt(), index)
                assertEquals("t=$t seq", (1 + t / interval).toInt(), p.seqNum)
                assertEquals(bodies[index].headcount, p.headcount)
            }
            // Her oturumda seq artışları tam aralıkla: k. seq'in ilk yayını k·aralık'tan en çok bir tur (2 sn) sonra.
            for (index in 0..1) {
                val firstAir = rig.events()
                    .filter { it["ev"]!!.jsonPrimitive.content == "update" && it["sid"]!!.jsonPrimitive.long == ids[index] }
                    .associate { it["seq"]!!.jsonPrimitive.int to it["el"]!!.jsonPrimitive.long - t0 }
                for ((seq, el) in firstAir) {
                    if (seq == 1) continue
                    val due = (seq - 1) * interval
                    assertTrue("oturum $index seq $seq: el=$el due=$due", el - due in 0 until 2 * SyntheticSchedule.SLOT_MS)
                }
                assertEquals("oturum $index seq sayısı", (config.durationMs - 1) / interval + 1, firstAir.keys.max().toLong())
            }
        }
    }

    // --- T-9.3 / AC-S6-9.1 ---

    @Test fun t9_3_routingByteFromConfigFile() {
        val dir = createTempDir()
        try {
            for ((ttlHop, expected) in listOf((1 to 0) to 0x10, (3 to 2) to 0x32)) {
                val (ttl, hop) = ttlHop
                val file = File(dir, ExperimentConfigParser.FILE_NAME)
                file.writeText("""{"v":1,"synthetic":{"ttl":$ttl,"hop":$hop}}""")
                val loaded = ExperimentConfigParser.load(file)
                assertTrue("hatalar: ${loaded.errors}", loaded.applied)
                val s = loaded.config.synthetic
                val data = SyntheticPackets.manufacturerData(0x1234L, 1, s.bodies[0], s.ttl, s.hop)
                assertEquals(expected.toByte(), data[ROUTING_INDEX])
                val packet = decodeOk(data)
                assertEquals(ttl, packet.ttl)
                assertEquals(hop, packet.hopCount)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    // --- T-9.4 / AC-S6-9.2 ---

    @Test fun t9_4_syntheticLogHasStartOnAir59UpdatesStopWithSynTrue() = runTest {
        val rig = Rig(this, SyntheticConfig(ratePerMin = 6, durationMin = 10))
        runToEnd(rig)
        advanceTimeBy(600_000)
        runCurrent()

        val events = rig.events()
        val kinds = events.map { it["ev"]!!.jsonPrimitive.content }
        assertEquals(1, kinds.count { it == "start" })
        assertEquals(1, kinds.count { it == "on_air" })
        assertEquals(59, kinds.count { it == "update" })
        assertEquals(1, kinds.count { it == "stop" })
        assertEquals(62, events.size)
        for (e in events) {
            for (key in listOf("v", "ts", "el", "ev", "sid", "seq", "syn")) assertTrue("$key yok: $e", key in e)
            assertTrue(e["syn"]!!.jsonPrimitive.boolean)
            assertEquals(1, e["v"]!!.jsonPrimitive.int)
        }
        // update satırı setData'nın başarılı olduğu anda (S6-10 t0): el = 10 000·k, seq = k + 1.
        val updates = events.filter { it["ev"]!!.jsonPrimitive.content == "update" }
        assertEquals((1..59).map { it * 10_000L }, updates.map { it["el"]!!.jsonPrimitive.long })
        assertEquals((2..60).toList(), updates.map { it["seq"]!!.jsonPrimitive.int })
        assertTrue(updates.all { it["ph"]!!.jsonPrimitive.content == "LOW_LATENCY" })
        assertEquals(60, events.last()["seq"]!!.jsonPrimitive.int)
        assertEquals(600_000L, events.last()["el"]!!.jsonPrimitive.long)
    }

    // --- S5 / AC-S6-9.2: update satırı onDataSet(SUCCESS) anında, istek anında değil ---

    @Test fun updateLineWaitsForOnDataSetSuccessAndSkipsFailures() = runTest {
        val rig = Rig(this, SyntheticConfig(ratePerMin = 6, durationMin = 1))
        rig.advertiser.autoAck = false
        runToEnd(rig)
        advanceTimeBy(10_000)
        runCurrent()
        // seq 2 istendi ama yığın henüz yanıtlamadı: update yok.
        assertEquals(1, rig.fake.dataSets.size)
        assertTrue(rig.events().none { it["ev"]!!.jsonPrimitive.content == "update" })
        advanceTimeBy(300)
        rig.advertiser.ack(BleStatus.SUCCESS) // seq 2 başarılı, 10 300 ms'de
        advanceTimeBy(9_700)
        runCurrent()
        rig.advertiser.ack(BleStatus.INTERNAL_ERROR) // seq 3 reddedildi: havaya çıkmadı
        advanceTimeBy(60_000)
        runCurrent()
        rig.advertiser.ack(BleStatus.SUCCESS) // geç gelen yanıtlar stop'tan sonra (seq 4) yazılmaz
        runCurrent()

        val updates = rig.events().filter { it["ev"]!!.jsonPrimitive.content == "update" }
        assertEquals(listOf(2), updates.map { it["seq"]!!.jsonPrimitive.int })
        assertEquals(listOf(10_300L), updates.map { it["el"]!!.jsonPrimitive.long })
        assertEquals(1, rig.schedule.setDataFailures)
        val stop = rig.events().last()
        assertEquals("stop", stop["ev"]!!.jsonPrimitive.content)
        assertEquals("yayına çıkmış son seq", 2, stop["seq"]!!.jsonPrimitive.int)
    }

    // --- AC-S6-9.1: 60 000'i tam bölmeyen hızda kayma yok ---

    @Test fun rateThatDoesNotDivideAMinuteKeepsExactSeqCount() = runTest {
        val rig = Rig(this, SyntheticConfig(ratePerMin = 7, durationMin = 10))
        runToEnd(rig)
        advanceTimeBy(600_000)
        runCurrent()

        // 7/dk × 10 dk = 70 seq (1..70); k. değişim ⌈k·60 000/7⌉ ms'de.
        assertEquals((2..70).toList(), rig.fake.dataSets.map { decodeOk(it.second).seqNum })
        assertEquals((1..69).map { (it * 60_000L + 6) / 7 }, rig.advertiser.setDataTimes)
        assertEquals(SyntheticOutcome.Completed, rig.outcome)
        assertEquals(70, rig.events().last()["seq"]!!.jsonPrimitive.int)
    }

    // --- Ek: durdurma ve hata yolları ---

    @Test fun stopBeforeDurationStopsAdvertisingAndWritesStop() = runTest {
        val rig = Rig(this, SyntheticConfig(ratePerMin = 6, durationMin = 10))
        val job = backgroundScope.launch { rig.outcome = rig.schedule.run() }
        runCurrent()
        advanceTimeBy(25_000)
        runCurrent()
        job.cancelAndJoin()

        assertEquals(listOf(rig.fake.starts.single().gen), rig.fake.stops)
        val last = rig.events().last()
        assertEquals("stop", last["ev"]!!.jsonPrimitive.content)
        assertEquals(3, last["seq"]!!.jsonPrimitive.int)
        advanceTimeBy(600_000)
        assertEquals(2, rig.fake.dataSets.size)
    }

    @Test fun startFailureEndsTheRunWithoutAdvertising() = runTest {
        val rig = Rig(this, SyntheticConfig())
        rig.fake.startFailures.addLast(BleFailure.RadioNotOn)
        runToEnd(rig)
        assertEquals(SyntheticOutcome.StartFailed(BleFailure.RadioNotOn), rig.outcome)
        assertTrue(rig.fake.dataSets.isEmpty())
        assertEquals(listOf("start", "stop"), rig.events().map { it["ev"]!!.jsonPrimitive.content })
    }

    @Test fun samePacketBytesAsTheEncoderAtLowLatency() {
        val body = SyntheticBody(headcount = 9, healthAll = true, battery = 5)
        val data = SyntheticPackets.manufacturerData(0xA1B2C3D4L, 42, body, ttl = 5, hop = 0)
        assertArrayEquals(SosCodec.encodeManufacturerData(SyntheticPackets.packet(0xA1B2C3D4L, 42, body, 5, 0)), data)
        assertEquals(42, decodeOk(data).seqNum)
    }

    private companion object {
        /** Üretici verisinde routing baytı (ttl << 4 | hop): "CN" + yükün 7. baytı. */
        const val ROUTING_INDEX = 9

        fun createTempDir(): File = kotlin.io.path.createTempDirectory("osp108").toFile()
    }
}
