package com.connect.mobile.experiment

import android.content.Context
import com.connect.mobile.protocol.DecodeResult
import com.connect.mobile.protocol.SosCodec
import com.connect.mobile.protocol.SosProtocol
import com.connect.mobile.readiness.RadioState
import com.connect.mobile.sos.SosState
import com.connect.mobile.sos.TriggerSource
import com.connect.mobile.sos.broadcast.BleAdvertiserPort
import com.connect.mobile.sos.broadcast.BleCallbacks
import com.connect.mobile.sos.broadcast.AdvParams
import com.connect.mobile.sos.broadcast.BleFailure
import com.connect.mobile.sos.broadcast.BleStatus
import com.connect.mobile.sos.broadcast.FakeBleAdvertiser
import com.connect.mobile.sos.broadcast.FakeBtState
import com.connect.mobile.util.AppLogger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** OSP-103 (tasarım §8): sentetik üretecin düzeltmeleri G1–G3 ve geç fark edilen başlatma hatası, sanal saatle. */
@OptIn(ExperimentalCoroutinesApi::class)
class SyntheticAbortTest {

    /** setData'yı [acks] sırasıyla (boşsa SUCCESS) hemen yanıtlayan yayıncı. */
    private class AckingAdvertiser(val fake: FakeBleAdvertiser) : BleAdvertiserPort by fake {
        val acks = ArrayDeque<BleStatus>()
        private lateinit var callbacks: BleCallbacks
        override fun start(generation: Int, params: AdvParams, manufacturerData: ByteArray, callbacks: BleCallbacks): BleFailure? {
            this.callbacks = callbacks
            return fake.start(generation, params, manufacturerData, callbacks)
        }

        override fun setData(generation: Int, manufacturerData: ByteArray): BleFailure? =
            fake.setData(generation, manufacturerData).also {
                if (it == null) callbacks.onDataSet(generation, acks.removeFirstOrNull() ?: BleStatus.SUCCESS)
            }
    }

    private class Rig(
        private val scope: TestScope,
        sessions: Int = 1,
        signals: Flow<SyntheticAbort> = emptyFlow(),
        started: BleStatus? = BleStatus.SUCCESS,
    ) {
        /** CPU uykusu: saat ilerler, zamanlayıcılar ilerlemez. */
        var jump = 0L
        val fake = FakeBleAdvertiser().apply { autoStartStatus = started }
        val advertiser = AckingAdvertiser(fake)
        val lines = mutableListOf<String>()
        val failures = mutableListOf<Int>()
        var outcome: SyntheticOutcome? = null
        private val clock = { scope.testScheduler.currentTime + jump }
        val schedule = SyntheticSchedule(
            config = SyntheticConfig(ratePerMin = 6, durationMin = 10, sessions = sessions),
            advertiser = advertiser,
            log = SyntheticLog({ lines += it }, wallClock = clock, elapsedClock = clock),
            clock = clock,
            random = Random(7),
            abortSignals = signals,
            onFailures = { failures += it },
        )

        init {
            scope.backgroundScope.launch { outcome = schedule.run() }
            scope.runCurrent()
        }

        fun advance(ms: Long) {
            scope.advanceTimeBy(ms)
            scope.runCurrent()
        }

        fun seqs(): List<Int> = fake.dataSets.map {
            (SosCodec.decode(SosProtocol.COMPANY_ID, it.second) as DecodeResult.Ok).packet.seqNum
        }

        fun count(ev: String) = lines.count { "\"ev\":\"$ev\"" in it }

        fun assertAborted(reason: SyntheticAbort) {
            assertEquals(SyntheticOutcome.Aborted(reason), outcome)
            assertEquals("yayın kapatılmalı", 1, fake.stops.size)
            assertEquals(schedule.sessions.size, count("stop"))
            val sent = fake.dataSets.size
            advance(600_000)
            assertEquals("durduktan sonra yayın yok", sent, fake.dataSets.size)
        }
    }

    // --- G1 ---

    @Test fun clockJumpSendsOnlyTheCurrentSeq() = runTest {
        val rig = Rig(this)
        rig.advance(15_000)
        assertEquals(listOf(2), rig.seqs())
        rig.jump = 60_000 // 15. sn'de uyudu, saat 75 sn oldu
        rig.advance(5_000)
        assertEquals("kaçırılan 3..8 toplu gönderilmez", listOf(2, 9), rig.seqs())
        rig.advance(10_000)
        assertEquals(listOf(2, 9, 10), rig.seqs())
        assertEquals("yayına çıkmayan seq'in satırı yok", 3, rig.count("update"))
        rig.advance(600_000)
        assertEquals(SyntheticOutcome.Completed, rig.outcome)
        assertEquals(60, rig.seqs().last())
    }

    @Test fun clockJumpWithTwoSessionsGivesNoBurst() = runTest {
        val rig = Rig(this, sessions = 2)
        rig.advance(5_500)
        assertEquals(5, rig.fake.dataSets.size)
        rig.jump = 60_000
        rig.advance(500)
        assertEquals(6, rig.fake.dataSets.size)
        assertEquals(7, rig.seqs().last()) // 66. sn
    }

    @Test fun jumpPastTheEndStopsWithoutALateSeq() = runTest {
        val rig = Rig(this)
        rig.advance(15_000)
        rig.jump = 3_600_000
        rig.advance(5_000)
        assertEquals(SyntheticOutcome.Completed, rig.outcome)
        assertEquals(listOf(2), rig.seqs())
    }

    // --- G2 ---

    @Test fun threeFailuresInARowAbort() = runTest {
        val rig = Rig(this)
        rig.fake.setDataFailure = BleFailure.Other
        rig.advance(20_000)
        assertEquals(null, rig.outcome)
        rig.advance(10_000)
        assertEquals(listOf(1, 2, 3), rig.failures)
        rig.assertAborted(SyntheticAbort.SET_DATA_FAILED)
    }

    @Test fun aSuccessResetsTheFailureRow() = runTest {
        val rig = Rig(this)
        val bad = BleStatus.INTERNAL_ERROR
        rig.advertiser.acks += listOf(bad, bad, BleStatus.SUCCESS, bad, bad, BleStatus.SUCCESS)
        rig.advance(600_000)
        assertEquals(SyntheticOutcome.Completed, rig.outcome)
        assertEquals(4, rig.schedule.setDataFailures)
        assertEquals(55, rig.count("update"))
    }

    // --- G2/G3: dış nedenler ---

    @Test fun ownSosRelayAndBluetoothEachAbortAtOnce() = runTest {
        class Sources {
            val sos = MutableStateFlow<SosState>(SosState.Standby)
            val relay = MutableStateFlow(false)
            val bt = FakeBtState()
        }
        val cases: List<Pair<SyntheticAbort, (Sources) -> Unit>> = listOf(
            SyntheticAbort.SOS_STARTED to { it.sos.value = SosState.Countdown(TriggerSource.SHAKE, 1L) },
            SyntheticAbort.SOS_STARTED to { it.sos.value = SosState.SosActive(1L, 0, 1L) },
            SyntheticAbort.RELAY_STARTED to { it.relay.value = true },
            SyntheticAbort.BLUETOOTH_OFF to { it.bt.emit(RadioState.TURNING_OFF) },
        )
        for ((reason, change) in cases) {
            val s = Sources()
            val rig = Rig(this, sessions = 2, signals = syntheticAbortSignals(s.sos, s.relay, s.bt.states()))
            rig.advance(3_500)
            assertEquals(null, rig.outcome)
            change(s)
            runCurrent()
            rig.assertAborted(reason)
            assertFalse("Bluetooth alıcısı kalmamalı", s.bt.isObserving)
        }
    }

    // --- Geç fark edilen başlatma hatası (Q4) ---

    @Test fun failedStartIsReportedAtOnce() = runTest {
        val rig = Rig(this, started = null)
        rig.advance(300)
        rig.fake.completeStart(status = BleStatus.TOO_MANY_ADVERTISERS)
        runCurrent()
        assertEquals(SyntheticOutcome.StartFailed(BleFailure.Status(BleStatus.TOO_MANY_ADVERTISERS)), rig.outcome)
        assertEquals(1, rig.fake.stops.size)
        assertTrue("hiç yayına çıkmadı", "\"seq\":0" in rig.lines.last())
    }

    @Test fun silentStartFailsAfterTwoSecondsAndALateAnswerIsNotLogged() = runTest {
        val rig = Rig(this, started = null)
        rig.advance(SyntheticSchedule.START_CONFIRM_MS - 1)
        assertEquals(null, rig.outcome)
        rig.advance(1)
        assertEquals(SyntheticOutcome.StartFailed(BleFailure.Watchdog), rig.outcome)
        rig.fake.completeStart()
        assertEquals(0, rig.count("on_air"))
    }

    @Test fun slowButConfirmedStartKeepsTheTiming() = runTest {
        val rig = Rig(this, started = null)
        rig.advance(1_500)
        rig.fake.completeStart()
        rig.advance(8_499)
        assertEquals(0, rig.fake.dataSets.size)
        rig.advance(1)
        assertEquals(listOf(2), rig.seqs())
    }

    // --- Ekran durumu ---

    @Test fun failureCountIsShownWhileRunningAndAfterwards() {
        val env = object : ExperimentEnvironment {
            override val appContext: Context get() = error("JVM testinde Context kullanılmaz")
            override val log: AppLogger = AppLogger.NONE
            override fun sosState(): SosState = SosState.Off
            override fun relayActive(): Boolean = false
            override fun elapsedRealtimeMs(): Long = 0L
        }
        val hooks = DebugExperimentHooks(env, warn = {})
        hooks.onSyntheticFailures(1)
        assertEquals("çalışmıyorken sayılmaz", SyntheticStatus.Idle, hooks.synthetic.value)
        hooks.onSyntheticStarted(listOf(5L))
        hooks.onSyntheticFailures(2)
        hooks.onSyntheticFailures(1)
        assertEquals(SyntheticStatus.Running(listOf(5L), failures = 2), hooks.synthetic.value)
        val outcome = SyntheticOutcome.Aborted(SyntheticAbort.BLUETOOTH_OFF)
        hooks.onSyntheticFinished(outcome)
        assertEquals(SyntheticStatus.Finished(outcome, failures = 2), hooks.synthetic.value)
    }
}
