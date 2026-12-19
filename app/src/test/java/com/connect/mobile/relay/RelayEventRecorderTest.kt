package com.connect.mobile.relay

import com.connect.mobile.protocol.RejectReason
import com.connect.mobile.sos.broadcast.BleFailure
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** OSP-103 (S6-4, AC-S6-4.6): motor olayları → günlük satırları, toplama ve sayaçlar. */
@OptIn(ExperimentalCoroutinesApi::class)
class RelayEventRecorderTest {

    /** Her çağrıyı okunur bir satır olarak tutar. */
    private class RecordingLog : RelayLog {
        val calls = mutableListOf<String>()
        override fun relayOn(bat: Int?, cfg: RelayConfig) { calls += "on $bat" }
        override fun relayOff(why: RelayOffWhy) { calls += "off ${why.key}" }
        override fun suspended(why: RelaySuspendWhy, bat: Int?) { calls += "suspend ${why.key} $bat" }
        override fun resumed(bat: Int?) { calls += "resume $bat" }
        override fun rxForwarded(sid: Long, seq: Int, seg: Int, hop: Int, ttl: Int, rssi: Int) {
            calls += "fwd $sid/$seq/$seg hop=$hop ttl=$ttl rssi=$rssi"
        }
        override fun rxDropped(sid: Long, seq: Int, seg: Int, hop: Int, ttl: Int, rssi: Int, why: String) {
            calls += "drop $sid/$seq/$seg hop=$hop ttl=$ttl rssi=$rssi why=$why"
        }
        override fun rxDroppedTotal(why: String, n: Int) { calls += "total $why n=$n" }
        override fun rxFiltered(sid: Long, seq: Int, seg: Int, hop: Int, n: Int) { calls += "filtered $sid/$seq/$seg hop=$hop n=$n" }
        override fun dup(sid: Long, seq: Int, seg: Int, n: Int, hops: List<Int>) { calls += "dup $sid/$seq/$seg n=$n hops=$hops" }
        override fun cycle(sid: Long, seq: Int, seg: Int, hop: Int, ttl: Int) { calls += "cycle $sid/$seq/$seg hop=$hop ttl=$ttl" }
        override fun tx(sid: Long, seq: Int, seg: Int, n: Int, air: Boolean) { calls += "tx $sid/$seq/$seg n=$n air=$air" }
        override fun replaced(sid: Long, seg: Int, old: Int, new: Int) { calls += "replaced $sid/$seg $old->$new" }
    }

    private val log = RecordingLog()
    private val key = RelayKey(sessionId = 7L, seq = 3, segIdx = 0)

    private fun dropped(why: DropReason?, key: RelayKey? = this.key, hop: Int? = 1, reject: RejectReason? = null) =
        RelayEngineEvent.Dropped(why, key, hop, if (key == null) null else 4, -70, reject)

    /** T-4.17, gerçek motorla: 1 iletim + 120 sn'de 500 yineleme. */
    @Test fun t4_17_fiveHundredDuplicatesGiveOneLinePerMinute() = runTest {
        val recorder = RelayEventRecorder(log)
        val rig = RunnerRig(this, onEvent = { _, e -> recorder.onEvent(e) })
        rig.runner.want()
        assertTrue(rig.runner.attach(backgroundScope))
        backgroundScope.launch { recorder.flushLoop() }
        runCurrent()
        val hops = listOf(2, 0, 1)
        rig.scanner.emit(distinctivePacket(ttl = 5, hop = 0).bytes())
        runCurrent()
        repeat(500) { i ->
            advanceTimeBy(239) // son yineleme 119,5 sn'de
            val hop = hops[i % 3]
            rig.scanner.emit(distinctivePacket(ttl = 5 - hop, hop = hop).bytes())
            runCurrent()
        }
        advanceTimeBy(120_001 - rig.clock())
        runCurrent()

        val dups = log.calls.filter { it.startsWith("dup ") }
        assertEquals(2, dups.size)
        assertEquals(500, dups.sumOf { Regex("n=(\\d+)").find(it)!!.groupValues[1].toInt() })
        assertTrue(dups.all { it.endsWith("hops=[0, 1, 2]") })
        assertEquals(500, recorder.counters.duplicates)
        assertEquals(1, recorder.counters.forwardedCycles)
    }

    @Test fun headerEventsAreWrittenOneByOne() {
        val recorder = RelayEventRecorder(log)
        recorder.onEvent(RelayEngineEvent.Forwarded(key, hop = 1, ttl = 4, rssi = -61))
        recorder.onEvent(RelayEngineEvent.Replaced(7L, 0, oldSeq = 2, newSeq = 3))
        recorder.onEvent(RelayEngineEvent.CycleStarted(key, hop = 2, ttl = 3))
        recorder.onEvent(RelayEngineEvent.Transmitted(key, attempt = 1, generation = 9, onAir = false))
        assertEquals(
            listOf("fwd 7/3/0 hop=1 ttl=4 rssi=-61", "replaced 7/0 2->3", "cycle 7/3/0 hop=2 ttl=3", "tx 7/3/0 n=1 air=false"),
            log.calls,
        )
    }

    /** §6.4'ün adları; DropReason'a yeni değer eklenirse bu test ve eşleme birlikte güncellenir. */
    @Test fun dropReasonsUseTheSchemaNames() {
        val expected = mapOf(
            DropReason.TTL_EXHAUSTED to "ttl",
            DropReason.HOP_LIMIT to "hop_limit",
            DropReason.RATE to "rate",
            DropReason.STALE to "stale",
            DropReason.QUEUE_FULL to "queue_full",
        )
        assertEquals(DropReason.entries.toSet(), expected.keys + DropReason.PARSE + DropReason.EXP_FILTER)
        val recorder = RelayEventRecorder(log)
        expected.forEach { (reason, name) ->
            log.calls.clear()
            recorder.onEvent(dropped(reason))
            assertEquals(listOf("drop 7/3/0 hop=1 ttl=4 rssi=-70 why=$name"), log.calls)
        }
        assertEquals(expected.size, recorder.counters.dropped)
    }

    @Test fun headerlessDropsAreAggregatedPerReason() {
        val recorder = RelayEventRecorder(log)
        repeat(3) { recorder.onEvent(dropped(DropReason.PARSE, key = null, hop = null, reject = RejectReason.MAGIC)) }
        recorder.onEvent(dropped(DropReason.PARSE, key = null, hop = null, reject = RejectReason.LEN))
        recorder.onEvent(RelayEngineEvent.Dropped(null, null, null, null, -70, local = LocalDropReason.INTERNAL_ERROR))
        assertEquals(emptyList<String>(), log.calls)
        recorder.flush()
        assertEquals(listOf("total parse:MAGIC n=3", "total parse:LEN n=1", "total internal_error n=1"), log.calls)
        recorder.flush()
        assertEquals("boş pencere satır yazmaz", 3, log.calls.size)
        assertEquals(5, recorder.counters.dropped)
    }

    @Test fun filteredFramesAreAggregatedPerInstanceAndHop() {
        val recorder = RelayEventRecorder(log)
        repeat(40) { recorder.onEvent(dropped(DropReason.EXP_FILTER, hop = 0)) }
        repeat(2) { recorder.onEvent(dropped(DropReason.EXP_FILTER, hop = 1)) }
        assertEquals(emptyList<String>(), log.calls)
        recorder.flush()
        assertEquals(listOf("filtered 7/3/0 hop=0 n=40", "filtered 7/3/0 hop=1 n=2"), log.calls)
    }

    /** NFR-SEC-07: sahte oturumlarla taşırma belleği büyütmez; sayılar da kaybolmaz. */
    @Test fun tooManyKeysFlushEarly() {
        val recorder = RelayEventRecorder(log, maxKeys = 10)
        repeat(25) { recorder.onEvent(RelayEngineEvent.Duplicate(key.copy(sessionId = it + 1L), 0, 5, -60)) }
        assertEquals(20, log.calls.size)
        recorder.flush()
        assertEquals(25, log.calls.size)
    }

    @Test fun countersNotifyOnlyOnChangeAndReset() {
        var notified = 0
        val recorder = RelayEventRecorder(log, onCountersChanged = { notified++ })
        recorder.onEvent(RelayEngineEvent.Forwarded(key, 0, 5, -60))
        recorder.onEvent(RelayEngineEvent.ScannerFailed(2, fatal = true))
        recorder.onEvent(RelayEngineEvent.AdvertiserFailed(BleFailure.Watchdog, fatal = true, key = key, attempt = 1))
        assertEquals(0, notified)
        recorder.onEvent(RelayEngineEvent.CycleStarted(key, 1, 4))
        assertEquals(1, notified)
        assertEquals(RelayCounters(forwardedCycles = 1), recorder.counters)
        recorder.resetCounters()
        assertEquals(RelayCounters(), recorder.counters)
    }
}
