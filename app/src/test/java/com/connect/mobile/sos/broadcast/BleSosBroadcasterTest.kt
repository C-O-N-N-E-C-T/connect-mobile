package com.connect.mobile.sos.broadcast

import com.connect.mobile.protocol.AgeGroup
import com.connect.mobile.protocol.Allergy
import com.connect.mobile.protocol.BloodType
import com.connect.mobile.protocol.ChronicCondition
import com.connect.mobile.protocol.DecodeResult
import com.connect.mobile.protocol.Gender
import com.connect.mobile.protocol.HealthInfo
import com.connect.mobile.protocol.SosCodec
import com.connect.mobile.protocol.SosPacket
import com.connect.mobile.protocol.SosProtocol
import com.connect.mobile.readiness.RadioState
import com.connect.mobile.sos.AdvertisingError
import com.connect.mobile.sos.SosEvent
import com.connect.mobile.sos.SosState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * OSP-88 (#9): BLE yayıncısının aktör davranışı (sanal zaman; tasarım §7.1). Zamanlayıcılar sonsuza dek
 * yeniden kurulduğu için `advanceUntilIdle` kullanılmaz; yalnızca `advanceTimeBy` + `runCurrent`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BleSosBroadcasterTest {
    private val hb = BleSosBroadcaster.HEARTBEAT_MS
    private val tenMin = IntervalPolicy.FIRST_PHASE_MS

    private fun TestScope.advance(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    /** SOS başlar; [complete] ise ilk set başarıyla yayına girer. */
    private fun TestScope.started(rig: BRig = BRig(this), complete: Boolean = true): BRig {
        rig.broadcaster.start(rig.active)
        runCurrent()
        if (complete) {
            rig.radio.completeStart()
            runCurrent()
        }
        return rig
    }

    private fun TestScope.update(rig: BRig, a: SosState.SosActive) {
        rig.controller.active = a
        rig.broadcaster.update(a)
        runCurrent()
    }

    private fun decode(bytes: ByteArray): SosPacket =
        (SosCodec.decode(SosProtocol.COMPANY_ID, bytes) as DecodeResult.Ok).packet

    private fun BRig.enableCalls() = radio.calls.filter { it.startsWith("enable") || it.startsWith("params") }

    private val fullHealth = HealthInfo(
        bloodType = BloodType.AB_NEG,
        ageGroup = AgeGroup.AGE_18_64,
        gender = Gender.MALE,
        allergies = setOf(Allergy.ANTIBIOTICS, Allergy.NSAID),
        chronicConditions = setOf(ChronicCondition.DIABETES_INSULIN),
    )

    // ---- başlangıç ---------------------------------------------------------------------------------

    @Test fun startEnqueuesWithoutBlocking() = runTest {
        val rig = BRig(this)
        rig.broadcaster.start(rig.active)
        rig.broadcaster.update(rig.active.copy(seq = 1))
        rig.broadcaster.stop()
        // Aktör henüz çalışmadı: hiçbir radyo çağrısı yok, çağıran beklemedi.
        assertTrue(rig.radio.calls.isEmpty())
        assertTrue(rig.controller.events.isEmpty())
        runCurrent()
        assertEquals(1, rig.radio.starts.size)
    }

    @Test fun startBeforeAttachIsBufferedAndRunsOnAttach() = runTest {
        val rig = BRig(this, attach = false)
        rig.broadcaster.start(rig.active)
        runCurrent()
        assertTrue(rig.radio.calls.isEmpty())
        assertFalse(rig.bt.isObserving)
        rig.attach()
        rig.attach() // ikinci çağrı yok sayılır
        runCurrent()
        assertEquals(1, rig.radio.starts.size)
        rig.radio.completeStart()
        runCurrent()
        assertEquals(1, rig.controller.count(SosEvent.AdvertisingStarted))
    }

    @Test fun startRequestsLegacyNonConnectableSet() = runTest {
        val rig = started(complete = false)
        val call = rig.radio.starts.single()
        assertEquals(AdvParams(AdvPhase.LOW_LATENCY, 1), call.params)
        assertEquals(BleSosBroadcaster.TX_POWER_HIGH_DBM, call.params.txPowerLevel)
        val expected = PacketBuilder.build(rig.active, PacketInputs.NO_PROFILE, 80, rig.wall).manufacturerData
        assertArrayEquals(expected, call.data)
        assertEquals(listOf("start sid=${rig.active.sessionId} seq=0 ph=LOW_LATENCY bat=80"), rig.log.events)
    }

    @Test fun startBroadcastsTheGivenSessionId() = runTest {
        val rig = started(complete = false)
        val p = decode(rig.radio.starts.single().data)
        assertEquals(rig.active.sessionId, p.sessionId)
        assertEquals(0, p.seqNum)
        assertEquals(80, p.batteryPct)
        assertEquals(HealthInfo.NONE, p.health)
    }

    @Test fun successSendsAdvertisingStartedOnce() = runTest {
        val rig = started()
        assertEquals(listOf<SosEvent>(SosEvent.AdvertisingStarted), rig.controller.events)
        update(rig, rig.active.copy(seq = 1))
        rig.radio.completeData()
        runCurrent()
        assertEquals(1, rig.controller.count(SosEvent.AdvertisingStarted))
        assertTrue(rig.log.events.contains("on_air sid=${rig.active.sessionId} seq=0 ph=LOW_LATENCY tx=1"))
        assertTrue(rig.logs.any { it.startsWith("AC01 broadcaster.start=") })
        assertTrue(rig.logs.any { it.startsWith("AC01 onair=") })
    }

    // ---- yerinde güncelleme (K1) -------------------------------------------------------------------

    @Test fun updateUsesSetAdvertisingDataOnSameSet() = runTest {
        val rig = started()
        val gen = rig.radio.lastGen
        update(rig, rig.active.copy(seq = 1))
        assertEquals(listOf("start:$gen:LOW_LATENCY:tx=1", "data:$gen"), rig.radio.calls)
        assertEquals(1, decode(rig.radio.dataSets.single().second).seqNum)
        rig.radio.completeData()
        runCurrent()
        assertTrue(rig.radio.stops.isEmpty())
        assertEquals(1, rig.radio.starts.size)
        assertEquals("update sid=${rig.active.sessionId} seq=1 ph=LOW_LATENCY bat=80 air=true hb=false late=null", rig.log.events.last())
    }

    @Test fun updatesDuringPendingOpAreCoalesced() = runTest {
        val rig = started()
        update(rig, rig.active.copy(seq = 1))
        update(rig, rig.active.copy(seq = 2))
        update(rig, rig.active.copy(seq = 3))
        assertEquals(1, rig.radio.dataSets.size)
        rig.radio.completeData()
        runCurrent()
        assertEquals(2, rig.radio.dataSets.size)
        assertEquals(3, decode(rig.radio.dataSets.last().second).seqNum)
        rig.radio.completeData()
        runCurrent()
        assertEquals(2, rig.radio.dataSets.size)
    }

    @Test fun updatesDuringStartAreAppliedAfterSuccess() = runTest {
        val rig = started(complete = false)
        update(rig, rig.active.copy(seq = 1))
        assertTrue(rig.radio.dataSets.isEmpty())
        rig.radio.completeStart()
        runCurrent()
        assertEquals(1, decode(rig.radio.dataSets.single().second).seqNum)
    }

    @Test fun rotationIsAppliedInPlaceAndKeepsPhase() = runTest {
        val rig = BRig(this, wall = BRig.DEFAULT_ACTIVE.startedAtEpochMs + 12 * 60_000L)
        started(rig)
        val gen = rig.radio.lastGen
        val rotated = SosState.SosActive(0x0102_0304L, 0, rig.active.startedAtEpochMs)
        update(rig, rotated)
        assertEquals(listOf("start:$gen:BALANCED:tx=1", "data:$gen"), rig.radio.calls)
        assertEquals(0x0102_0304L, decode(rig.radio.dataSets.single().second).sessionId)
        assertTrue(rig.log.events.contains("rotate sid=${0x0102_0304L} psid=${rig.active.sessionId} seq=0"))
        rig.radio.completeData()
        runCurrent()
        assertTrue(rig.enableCalls().isEmpty())
    }

    // ---- aralık evresi (K2) ------------------------------------------------------------------------

    @Test fun phaseSwitchesToBalancedAtTenMinutes() = runTest {
        val rig = started()
        rig.controller.echoHeartbeat = false
        advance(tenMin - 1)
        assertTrue(rig.enableCalls().isEmpty())
        advance(1)
        assertEquals(listOf("enable:${rig.radio.lastGen}:false"), rig.enableCalls())
        rig.radio.completeEnabled(false)
        runCurrent()
        rig.radio.completeParams()
        runCurrent()
        rig.radio.completeEnabled(true)
        runCurrent()
        assertTrue(rig.log.events.contains("phase from=LOW_LATENCY ph=BALANCED bat=80"))
    }

    @Test fun phaseChangeDisablesSetsParamsEnablesSameSet() = runTest {
        val rig = started()
        rig.controller.echoHeartbeat = false
        val gen = rig.radio.lastGen
        advance(tenMin)
        rig.radio.completeEnabled(false)
        runCurrent()
        rig.radio.completeParams()
        runCurrent()
        rig.radio.completeEnabled(true)
        runCurrent()
        assertEquals(
            listOf("start:$gen:LOW_LATENCY:tx=1", "enable:$gen:false", "params:$gen:BALANCED", "enable:$gen:true"),
            rig.radio.calls,
        )
        assertTrue(rig.radio.stops.isEmpty())
        assertTrue(rig.logs.any { it.contains("LOW_LATENCY -> BALANCED offair=") })
    }

    @Test fun phaseChangeThenNewDataOnOneUpdate() = runTest {
        val rig = started()
        rig.battery.value = 25
        update(rig, rig.active.copy(seq = 1))
        val gen = rig.radio.lastGen
        rig.radio.completeEnabled(false)
        runCurrent()
        rig.radio.completeParams()
        runCurrent()
        rig.radio.completeEnabled(true)
        runCurrent()
        rig.radio.completeData()
        runCurrent()
        assertEquals(
            listOf("enable:$gen:false", "params:$gen:LOW_POWER", "enable:$gen:true", "data:$gen"),
            rig.radio.calls.drop(1),
        )
        assertEquals("update sid=${rig.active.sessionId} seq=1 ph=LOW_POWER bat=25 air=true hb=false late=null", rig.log.events.last())
    }

    @Test fun lowBatteryInFirstTenMinutesSwitchesToLowPower() = runTest {
        val rig = started()
        rig.battery.value = 25
        advance(hb) // kalp atışı → #4 seq + 1 → update(): pil yeniden okunur
        rig.radio.completeEnabled(false)
        runCurrent()
        rig.radio.completeParams()
        runCurrent()
        assertTrue(rig.radio.calls.contains("params:${rig.radio.lastGen}:LOW_POWER"))
        rig.radio.completeEnabled(true)
        runCurrent()
        assertTrue(rig.log.events.contains("phase from=LOW_LATENCY ph=LOW_POWER bat=25"))
    }

    @Test fun restoreTwelveMinutesAfterStartBeginsInBalanced() = runTest {
        val rig = BRig(this, wall = BRig.DEFAULT_ACTIVE.startedAtEpochMs + 12 * 60_000L)
        started(rig)
        rig.controller.echoHeartbeat = false
        assertEquals(AdvPhase.BALANCED, rig.radio.starts.single().params.phase)
        assertEquals(12, decode(rig.radio.starts.single().data).sosDurationMin)
        advance(2 * tenMin)
        assertTrue(rig.enableCalls().isEmpty())
    }

    @Test fun wallClockJumpDuringSosDoesNotMovePhase() = runTest {
        val rig = started()
        rig.wall += 3_600_000L
        advance(hb)
        rig.radio.completeData()
        runCurrent()
        assertTrue(rig.enableCalls().isEmpty())
        rig.wall -= 7_200_000L
        advance(tenMin - hb - 1)
        assertTrue(rig.enableCalls().isEmpty())
        advance(1)
        assertEquals(listOf("enable:${rig.radio.lastGen}:false"), rig.enableCalls())
    }

    // ---- kalp atışı --------------------------------------------------------------------------------

    @Test fun heartbeatFiresFiveMinutesAfterLastSeqChange() = runTest {
        val rig = started()
        rig.controller.echoHeartbeat = false
        advance(hb - 1)
        assertEquals(0, rig.controller.count(SosEvent.Heartbeat))
        advance(1)
        assertEquals(1, rig.controller.count(SosEvent.Heartbeat))
        // Olay yok sayılsa da tempo sürer.
        advance(hb)
        assertEquals(2, rig.controller.count(SosEvent.Heartbeat))
    }

    @Test fun heartbeatResetsOnProfileUpdate() = runTest {
        val rig = started()
        rig.controller.echoHeartbeat = false
        advance(200_000L)
        update(rig, rig.active.copy(seq = 1)) // ProfileChanged → #4 seq + 1
        rig.radio.completeData()
        runCurrent()
        advance(hb - 1)
        assertEquals(0, rig.controller.count(SosEvent.Heartbeat))
        advance(1)
        assertEquals(1, rig.controller.count(SosEvent.Heartbeat))
    }

    @Test fun heartbeatUpdateIsAppliedInPlaceAndLogged() = runTest {
        val rig = started()
        advance(hb)
        assertEquals(1, rig.radio.dataSets.size)
        rig.radio.completeData()
        runCurrent()
        assertEquals("update sid=${rig.active.sessionId} seq=1 ph=LOW_LATENCY bat=80 air=true hb=true late=0", rig.log.events.last())
    }

    @Test fun heartbeatContinuesWhileBluetoothOff() = runTest {
        val rig = started()
        rig.bt.emit(RadioState.OFF)
        runCurrent()
        advance(hb)
        advance(hb)
        assertEquals(2, rig.controller.count(SosEvent.Heartbeat))
        val updates = rig.log.named("update")
        assertEquals(
            listOf(
                "update sid=${rig.active.sessionId} seq=1 ph=LOW_LATENCY bat=80 air=false hb=true late=0",
                "update sid=${rig.active.sessionId} seq=2 ph=BALANCED bat=80 air=false hb=true late=0",
            ),
            updates,
        )
        assertEquals(1, rig.radio.starts.size)
    }

    @Test fun heartbeatCancelledOnStop() = runTest {
        val rig = started()
        rig.broadcaster.stop()
        runCurrent()
        advance(3 * hb)
        assertEquals(0, rig.controller.count(SosEvent.Heartbeat))
    }

    @Test fun heartbeatLatenessIsLogged() = runTest {
        val rig = started()
        advance(285_000L)
        // CPU uyudu: saat 20 sn ilerledi, zamanlayıcı ilerlemedi; döngü ilk uyanışta (290 sn) fark eder.
        rig.clock.jump = 20_000L
        advance(5_000L)
        assertEquals(1, rig.controller.count(SosEvent.Heartbeat))
        rig.radio.completeData()
        runCurrent()
        assertEquals("update sid=${rig.active.sessionId} seq=1 ph=LOW_LATENCY bat=80 air=true hb=true late=10000", rig.log.events.last())
    }

    // ---- K3 girdileri ------------------------------------------------------------------------------

    @Test fun inputsTimeoutFailsClosedAndShortensHeartbeat() = runTest {
        val rig = BRig(this)
        rig.controller.echoHeartbeat = false
        rig.inputs.inputs = PacketInputs(3, fullHealth)
        rig.inputs.delayMs = 5_000L
        rig.broadcaster.start(rig.active)
        runCurrent()
        assertTrue(rig.radio.starts.isEmpty())
        advance(BleSosBroadcaster.INPUTS_TIMEOUT_MS)
        val p = decode(rig.radio.starts.single().data)
        assertEquals(HealthInfo.NONE, p.health)
        assertEquals(1, p.headcount)
        rig.radio.completeStart()
        runCurrent()
        advance(BleSosBroadcaster.DEGRADED_HEARTBEAT_MS - 1)
        assertEquals(0, rig.controller.count(SosEvent.Heartbeat))
        advance(1)
        assertEquals(1, rig.controller.count(SosEvent.Heartbeat))
    }

    @Test fun inputsFailureFailsClosed() = runTest {
        val rig = BRig(this)
        rig.inputs.inputs = PacketInputs(4, fullHealth)
        started(rig)
        val first = decode(rig.radio.starts.single().data)
        assertEquals(fullHealth, first.health)
        assertEquals(4, first.headcount)
        rig.inputs.fail = true
        update(rig, rig.active.copy(seq = 1))
        val second = decode(rig.radio.dataSets.single().second)
        assertEquals(HealthInfo.NONE, second.health)
        assertEquals(4, second.headcount)
    }

    @Test fun inputsReadOncePerNewSessionSeq() = runTest {
        val rig = started()
        assertEquals(1, rig.inputs.reads)
        update(rig, rig.active.copy(seq = 1))
        update(rig, rig.active.copy(seq = 1)) // aynı (sid, seq): yok sayılır
        assertEquals(2, rig.inputs.reads)
    }

    @Test fun unknownBatteryUsesLastGoodValueElseZero() = runTest {
        val rig = BRig(this, batteryPct = null)
        started(rig)
        assertEquals(0, decode(rig.radio.starts.single().data).batteryPct)
        rig.battery.value = 64
        update(rig, rig.active.copy(seq = 1))
        rig.radio.completeData()
        runCurrent()
        rig.battery.value = null
        update(rig, rig.active.copy(seq = 2))
        assertEquals(64, decode(rig.radio.dataSets.last().second).batteryPct)
    }

    // ---- Bluetooth kapalı / açık (K5) --------------------------------------------------------------

    @Test fun btOffSendsBluetoothOffAndLogsInterrupted() = runTest {
        val rig = started()
        val gen = rig.radio.lastGen
        rig.bt.emit(RadioState.TURNING_OFF)
        runCurrent()
        rig.bt.emit(RadioState.OFF)
        runCurrent()
        assertEquals(listOf(gen), rig.radio.stops)
        assertEquals(listOf(AdvertisingError.BLUETOOTH_OFF), rig.controller.failures())
        assertEquals(listOf("interrupted sid=${rig.active.sessionId} seq=0"), rig.log.named("interrupted"))
    }

    @Test fun btOnCreatesNewSetWithSameSessionAndSeq() = runTest {
        val rig = started()
        val first = rig.radio.starts.single()
        rig.bt.emit(RadioState.OFF)
        runCurrent()
        rig.bt.emit(RadioState.TURNING_ON)
        runCurrent()
        assertEquals(1, rig.radio.starts.size)
        rig.bt.emit(RadioState.ON)
        runCurrent()
        val second = rig.radio.starts.last()
        assertNotEquals(first.gen, second.gen)
        assertEquals(rig.active.sessionId, decode(second.data).sessionId)
        assertEquals(0, decode(second.data).seqNum)
        rig.radio.completeStart()
        runCurrent()
        assertEquals(2, rig.controller.count(SosEvent.AdvertisingStarted))
        assertEquals("resumed sid=${rig.active.sessionId} seq=0 ph=LOW_LATENCY", rig.log.events.last())
        // Yinelenen ON yayını hiçbir şey yapmaz.
        rig.bt.emit(RadioState.ON)
        runCurrent()
        assertEquals(2, rig.radio.starts.size)
    }

    @Test fun resumeAfterBtOnReusesCachedBytes() = runTest {
        val rig = started()
        val original = rig.radio.starts.single().data
        rig.bt.emit(RadioState.OFF)
        runCurrent()
        // Pil ve süre değişti; aynı (sid, seq) yine de AYNI baytlarla yayınlanmalı (E3).
        rig.battery.value = 41
        rig.wall += 3 * 60_000L
        advance(3 * 60_000L)
        rig.bt.emit(RadioState.ON)
        runCurrent()
        assertArrayEquals(original, rig.radio.starts.last().data)
    }

    @Test fun resumeUsesPhaseFromElapsedTimeSinceSosStart() = runTest {
        val rig = started()
        rig.controller.echoHeartbeat = false
        rig.bt.emit(RadioState.OFF)
        runCurrent()
        advance(tenMin + 60_000L)
        rig.bt.emit(RadioState.ON)
        runCurrent()
        assertEquals(AdvPhase.BALANCED, rig.radio.starts.last().params.phase)
    }

    @Test fun startWhileRadioOffWaitsForOn() = runTest {
        val rig = started(BRig(this, radioState = RadioState.OFF), complete = false)
        assertTrue(rig.radio.starts.isEmpty())
        assertEquals(listOf(AdvertisingError.BLUETOOTH_OFF), rig.controller.failures())
        assertEquals(1, rig.log.named("interrupted").size)
        rig.bt.emit(RadioState.ON)
        runCurrent()
        assertEquals(1, rig.radio.starts.size)
        rig.radio.completeStart()
        runCurrent()
        assertTrue(rig.log.events.last().startsWith("on_air "))
    }

    @Test fun missedOnEventIsCaughtByHeartbeat() = runTest {
        val rig = started()
        rig.bt.emit(RadioState.OFF)
        runCurrent()
        rig.bt.state = RadioState.ON // alıcı teslim etmedi (ör. CONNECT izni yok)
        advance(hb)
        assertEquals(2, rig.radio.starts.size)
    }

    // ---- hatalar ve merdiven -----------------------------------------------------------------------

    @Test fun transientRetriesAt5s15s60sThenOnHeartbeat() = runTest {
        val rig = started(complete = false)
        val t0 = testScheduler.currentTime
        val startTimes = mutableListOf<Long>()
        fun failLast() {
            startTimes += testScheduler.currentTime - t0
            rig.radio.completeStart(status = BleStatus.TOO_MANY_ADVERTISERS)
            runCurrent()
        }
        failLast()
        advance(5_000L)
        failLast()
        advance(15_000L)
        failLast()
        advance(60_000L)
        failLast()
        assertEquals(4, rig.radio.starts.size)
        advance(hb - 80_000L - 1)
        assertEquals(4, rig.radio.starts.size)
        advance(1)
        assertEquals(5, rig.radio.starts.size)
        failLast()
        advance(hb)
        assertEquals(6, rig.radio.starts.size)
        assertEquals(listOf(0L, 5_000L, 20_000L, 80_000L, hb), startTimes)
        // Her yeniden deneme yeni kuşak; merdiven denemeleri aynı (sid, seq)'in önbellekteki baytlarıyla,
        // kalp atışı denemeleri #4'ün verdiği yeni seq ile.
        assertEquals(6, rig.radio.starts.map { it.gen }.toSet().size)
        rig.radio.starts.take(4).forEach { assertArrayEquals(rig.radio.starts.first().data, it.data) }
        assertEquals(listOf(0, 0, 0, 0, 1, 2), rig.radio.starts.map { decode(it.data).seqNum })
    }

    @Test fun failureEventSentOnEveryAttempt() = runTest {
        val rig = started(complete = false)
        rig.radio.completeStart(status = BleStatus.INTERNAL_ERROR)
        runCurrent()
        advance(5_000L)
        rig.radio.completeStart(status = BleStatus.ALREADY_STARTED)
        runCurrent()
        advance(15_000L)
        rig.radio.completeStart(status = BleStatus.INTERNAL_ERROR)
        runCurrent()
        assertEquals(List(3) { AdvertisingError.INTERNAL_ERROR }, rig.controller.failures())
        // ALREADY_STARTED sonrası eski geri çağrı nesnesi bırakılır (yeni deneme yeni kuşak).
        assertEquals(rig.radio.starts.map { it.gen }, rig.radio.stops)
        // Aynı hata koşusu günlüğe bir kez yazılır (tekilleştirme günlük uygulamasında).
        assertEquals(3, rig.log.named("error").size)
    }

    @Test fun permissionRetriesOnlyOnHeartbeat() = runTest {
        val rig = BRig(this)
        repeat(3) { rig.radio.startFailures.addLast(BleFailure.PermissionDenied) }
        started(rig, complete = false)
        assertEquals(listOf(AdvertisingError.PERMISSION_MISSING), rig.controller.failures())
        advance(hb - 1)
        assertEquals(1, rig.radio.starts.size)
        advance(1)
        assertEquals(2, rig.radio.starts.size)
        // Yeniden bildirim + başarısız deneme.
        assertEquals(List(3) { AdvertisingError.PERMISSION_MISSING }, rig.controller.failures())
    }

    @Test fun permanentErrorNeverRetries() = runTest {
        val rig = started(complete = false)
        rig.radio.completeStart(status = BleStatus.FEATURE_UNSUPPORTED)
        runCurrent()
        assertEquals(listOf(AdvertisingError.NOT_SUPPORTED), rig.controller.failures())
        rig.bt.emit(RadioState.OFF)
        runCurrent()
        rig.bt.emit(RadioState.ON)
        runCurrent()
        advance(3 * hb)
        assertEquals(1, rig.radio.starts.size)
        // Kalıcı hata kalp atışında yeniden bildirilir ama denenmez.
        assertTrue(rig.controller.failures().all { it == AdvertisingError.NOT_SUPPORTED })
        assertTrue(rig.controller.failures().size > 1)
    }

    @Test fun noAdapterIsPermanentNotSupported() = runTest {
        val rig = BRig(this, radioState = RadioState.NO_ADAPTER)
        rig.radio.startFailures.addLast(BleFailure.NoAdapter)
        started(rig, complete = false)
        assertEquals(listOf(AdvertisingError.NOT_SUPPORTED), rig.controller.failures())
        advance(3 * hb)
        assertEquals(1, rig.radio.starts.size)
    }

    @Test fun nullAdvertiserWhileRadioOnFollowsTransientLadder() = runTest {
        val rig = BRig(this)
        repeat(2) { rig.radio.startFailures.addLast(BleFailure.NoAdvertiser) }
        started(rig, complete = false)
        assertEquals(listOf(AdvertisingError.INTERNAL_ERROR), rig.controller.failures())
        advance(5_000L)
        advance(15_000L)
        assertEquals(3, rig.radio.starts.size)
        rig.radio.completeStart()
        runCurrent()
        assertEquals(1, rig.controller.count(SosEvent.AdvertisingStarted))
    }

    @Test fun failedUpdateRecreatesSetWithCachedBytes() = runTest {
        val rig = started()
        val gen = rig.radio.lastGen
        update(rig, rig.active.copy(seq = 1))
        rig.radio.completeData(status = BleStatus.INTERNAL_ERROR)
        runCurrent()
        assertEquals(listOf(gen), rig.radio.stops)
        assertEquals(listOf(AdvertisingError.INTERNAL_ERROR), rig.controller.failures())
        assertTrue(rig.log.events.contains("error sid=${rig.active.sessionId} seq=1 err=INTERNAL_ERROR op=data"))
        advance(5_000L)
        val retry = rig.radio.starts.last()
        assertNotEquals(gen, retry.gen)
        assertArrayEquals(rig.radio.dataSets.single().second, retry.data)
        rig.radio.completeStart()
        runCurrent()
        assertEquals("resumed sid=${rig.active.sessionId} seq=1 ph=LOW_LATENCY", rig.log.events.last())
    }

    @Test fun watchdogTurnsMissingCallbackIntoInternalError() = runTest {
        val rig = started(complete = false)
        val gen = rig.radio.lastGen
        advance(BleSosBroadcaster.OP_TIMEOUT_MS - 1)
        assertTrue(rig.controller.failures().isEmpty())
        advance(1)
        assertEquals(listOf(AdvertisingError.INTERNAL_ERROR), rig.controller.failures())
        assertEquals(listOf(gen), rig.radio.stops)
        assertTrue(rig.log.events.contains("error sid=${rig.active.sessionId} seq=0 err=INTERNAL_ERROR op=watchdog"))
        advance(5_000L)
        assertEquals(2, rig.radio.starts.size)
        // Eski kuşağın geç gelen başarısı yetim set bırakmaz.
        rig.radio.completeStart(gen = gen)
        runCurrent()
        assertEquals(listOf(gen, gen), rig.radio.stops)
        assertEquals(0, rig.controller.count(SosEvent.AdvertisingStarted))
    }

    @Test fun duplicateStartCallbackOfLiveSetIsIgnored() = runTest {
        val rig = started()
        rig.radio.completeStart()
        runCurrent()
        assertTrue(rig.radio.stops.isEmpty())
        assertEquals(1, rig.controller.count(SosEvent.AdvertisingStarted))
    }

    @Test fun unrequestedStopWhileRadioOnIsInternalError() = runTest {
        val rig = started()
        rig.radio.completeStopped()
        runCurrent()
        assertEquals(listOf(AdvertisingError.INTERNAL_ERROR), rig.controller.failures())
        advance(5_000L)
        assertEquals(2, rig.radio.starts.size)
    }

    // ---- durdurma ----------------------------------------------------------------------------------

    @Test fun stopStopsTheSetAndLogsStoppedOnCallback() = runTest {
        val rig = started()
        val gen = rig.radio.lastGen
        rig.broadcaster.stop()
        runCurrent()
        assertEquals(listOf(gen), rig.radio.stops)
        assertTrue(rig.logs.any { it.startsWith("AC01 broadcaster.stop=") })
        assertEquals("stop sid=${rig.active.sessionId} seq=0", rig.log.events.last())
        rig.radio.completeStopped(gen)
        runCurrent()
        assertEquals("stopped sid=${rig.active.sessionId}", rig.log.events.last())
        assertTrue(rig.logs.any { it.startsWith("AC01 stopped=") })
    }

    @Test fun stopWithoutSetLogsStoppedAtOnce() = runTest {
        val rig = started(BRig(this, radioState = RadioState.OFF), complete = false)
        rig.broadcaster.stop()
        runCurrent()
        assertEquals(listOf("stop sid=${rig.active.sessionId} seq=0", "stopped sid=${rig.active.sessionId}"), rig.log.events.takeLast(2))
    }

    @Test fun stopCancelsPendingRetryAndTimers() = runTest {
        val rig = started(complete = false)
        rig.radio.completeStart(status = BleStatus.TOO_MANY_ADVERTISERS)
        runCurrent()
        rig.broadcaster.stop()
        runCurrent()
        advance(3 * hb)
        assertEquals(1, rig.radio.starts.size)
        assertEquals(0, rig.controller.count(SosEvent.Heartbeat))
        assertEquals(1, rig.bt.closed)
    }

    @Test fun staleCallbackAfterStopIsIgnored() = runTest {
        val rig = started()
        val gen = rig.radio.lastGen
        update(rig, rig.active.copy(seq = 1))
        rig.broadcaster.stop()
        runCurrent()
        val eventsBefore = rig.controller.events.toList()
        rig.radio.completeData(gen, BleStatus.INTERNAL_ERROR)
        rig.radio.completeEnabled(true, gen)
        runCurrent()
        assertEquals(eventsBefore, rig.controller.events)
        assertEquals(listOf(gen), rig.radio.stops)
        // F2: işlem yokken gelen eski geri çağrı kilidi tutmaz.
        assertFalse(rig.wake.held)
    }

    @Test fun lateStartSuccessAfterStopIsStoppedAtOnce() = runTest {
        val rig = started(complete = false)
        val gen = rig.radio.lastGen
        rig.broadcaster.stop()
        runCurrent()
        assertEquals(listOf(gen), rig.radio.stops)
        rig.radio.completeStart(gen = gen)
        runCurrent()
        assertEquals(listOf(gen, gen), rig.radio.stops)
        assertEquals(0, rig.controller.count(SosEvent.AdvertisingStarted))
    }

    @Test fun newSosAfterStopResetsEverything() = runTest {
        val rig = started()
        rig.bt.emit(RadioState.OFF)
        runCurrent()
        rig.broadcaster.stop()
        runCurrent()
        rig.bt.emit(RadioState.ON)
        runCurrent()
        advance(tenMin)
        val next = SosState.SosActive(0x0BAD_CAFEL, 0, rig.active.startedAtEpochMs + tenMin)
        rig.wall = next.startedAtEpochMs
        rig.controller.active = next
        rig.broadcaster.start(next)
        runCurrent()
        val call = rig.radio.starts.last()
        assertEquals(AdvPhase.LOW_LATENCY, call.params.phase)
        assertEquals(0x0BAD_CAFEL, decode(call.data).sessionId)
        rig.radio.completeStart()
        runCurrent()
        assertEquals("on_air sid=${0x0BAD_CAFEL} seq=0 ph=LOW_LATENCY tx=1", rig.log.events.last())
        assertEquals(2, rig.bt.opened)
        assertEquals(2, rig.logs.count { it.startsWith("AC01 broadcaster.start=") })
    }

    @Test fun newSosWithoutStopResetsSession() = runTest {
        val rig = started()
        val gen = rig.radio.lastGen
        val next = SosState.SosActive(0x0BAD_CAFEL, 0, rig.active.startedAtEpochMs + 1)
        rig.broadcaster.start(next)
        runCurrent()
        assertEquals(listOf(gen), rig.radio.stops)
        assertEquals(0x0BAD_CAFEL, decode(rig.radio.starts.last().data).sessionId)
        assertEquals(1, rig.bt.closed)
        assertEquals(2, rig.bt.opened)
    }

    @Test fun receiverOpenOnlyWhileActive() = runTest {
        val rig = BRig(this)
        assertFalse(rig.bt.isObserving)
        started(rig)
        assertTrue(rig.bt.isObserving)
        val listener = rig.bt.listener!!
        rig.broadcaster.stop()
        runCurrent()
        assertFalse(rig.bt.isObserving)
        assertEquals(1, rig.bt.closed)
        // Kapatıldıktan sonra gelen yayın (eski oturum) yok sayılır.
        listener(RadioState.OFF)
        runCurrent()
        assertTrue(rig.controller.failures().isEmpty())
    }

    @Test fun errorReassertedOnHeartbeatWhileOffAir() = runTest {
        val rig = started()
        rig.bt.emit(RadioState.OFF)
        runCurrent()
        assertEquals(listOf(AdvertisingError.BLUETOOTH_OFF), rig.controller.failures())
        // #4 arada hatayı sildi (D8 hostStarted): sonraki kalp atışı yeniden bildirir.
        advance(hb)
        assertEquals(List(2) { AdvertisingError.BLUETOOTH_OFF }, rig.controller.failures())
        assertEquals(1, rig.radio.starts.size)
    }

    // ---- Q2 (c): "yayında olduğundan emin ol" -------------------------------------------------------

    @Test fun ensureOnAirWithSameSessionLeavesLiveSetAlone() = runTest {
        val rig = started()
        rig.broadcaster.start(rig.active)
        runCurrent()
        assertEquals(1, rig.radio.calls.size)
        assertEquals(1, rig.log.named("start").size)
        assertEquals(1, rig.logs.count { it.startsWith("AC01 broadcaster.start=") })
        assertEquals(1, rig.inputs.reads)
    }

    @Test fun ensureOnAirRetriesAtOnceWithCachedBytesAndSameSeq() = runTest {
        val rig = BRig(this)
        rig.radio.startFailures.addLast(BleFailure.PermissionDenied)
        started(rig, complete = false)
        assertEquals(listOf(AdvertisingError.PERMISSION_MISSING), rig.controller.failures())
        advance(60_000L)
        rig.broadcaster.start(rig.active) // hostStarted → BroadcastStart(aynı sid, seq)
        runCurrent()
        assertEquals(2, rig.radio.starts.size)
        assertArrayEquals(rig.radio.starts.first().data, rig.radio.starts.last().data)
        rig.radio.completeStart()
        runCurrent()
        assertEquals(1, rig.controller.count(SosEvent.AdvertisingStarted))
        // Oturumun ilk başarısı her zaman on_air'dir (resumed yalnızca daha önce yayındaysa).
        assertEquals("on_air sid=${rig.active.sessionId} seq=0 ph=LOW_LATENCY tx=1", rig.log.events.last())
        assertEquals(1, rig.inputs.reads)
    }

    @Test fun ensureOnAirDoesNotRearmHeartbeat() = runTest {
        val rig = BRig(this)
        rig.controller.echoHeartbeat = false
        rig.radio.startFailures.addLast(BleFailure.PermissionDenied)
        started(rig, complete = false)
        advance(hb - 10_000L)
        rig.broadcaster.start(rig.active)
        runCurrent()
        advance(10_000L)
        assertEquals(1, rig.controller.count(SosEvent.Heartbeat))
    }

    @Test fun ensureOnAirFailureFollowsLadder() = runTest {
        val rig = BRig(this)
        rig.controller.echoHeartbeat = false
        started(rig, complete = false)
        rig.radio.completeStart(status = BleStatus.INTERNAL_ERROR)
        runCurrent()
        listOf(5_000L, 15_000L, 60_000L).forEach {
            advance(it)
            rig.radio.completeStart(status = BleStatus.INTERNAL_ERROR)
            runCurrent()
        }
        assertEquals(4, rig.radio.starts.size)
        advance(60_000L) // merdiven bitti: yalnızca kalp atışı
        assertEquals(4, rig.radio.starts.size)
        rig.broadcaster.start(rig.active)
        runCurrent()
        assertEquals(5, rig.radio.starts.size)
        rig.radio.completeStart(status = BleStatus.INTERNAL_ERROR)
        runCurrent()
        advance(5_000L)
        assertEquals(6, rig.radio.starts.size)
    }

    @Test fun ensureOnAirWhileBluetoothOffReassertsError() = runTest {
        val rig = started()
        rig.bt.emit(RadioState.OFF)
        runCurrent()
        rig.broadcaster.start(rig.active)
        runCurrent()
        assertEquals(List(2) { AdvertisingError.BLUETOOTH_OFF }, rig.controller.failures())
        assertEquals(1, rig.radio.starts.size)
    }

    @Test fun ensureOnAirWithPermanentErrorOnlyReasserts() = runTest {
        val rig = started(complete = false)
        rig.radio.completeStart(status = BleStatus.DATA_TOO_LARGE)
        runCurrent()
        rig.broadcaster.start(rig.active)
        runCurrent()
        assertEquals(List(2) { AdvertisingError.DATA_TOO_LARGE }, rig.controller.failures())
        assertEquals(1, rig.radio.starts.size)
    }

    @Test fun debugLogNeverContainsPayloadHex() = runTest {
        val rig = BRig(this)
        rig.inputs.inputs = PacketInputs(7, fullHealth)
        started(rig)
        advance(hb)
        rig.radio.completeData()
        runCurrent()
        val hex = rig.radio.starts.single().data.joinToString("") { "%02x".format(it) }
        assertTrue(rig.logs.none { it.contains(hex, ignoreCase = true) })
        assertTrue(rig.logs.none { it.contains("headcount") || it.contains("consent") })
    }

    // ---- review R2: aktör asla ölmez --------------------------------------------------------------------

    /**
     * Aktör hâlâ çalışıyor mu: stop yeni bir radyo çağrısı üretmeli. Re-review F2: stop'tan sonra yayıncının
     * kilidi de bırakılmış olmalı (R1 b).
     */
    private fun TestScope.assertActorAlive(rig: BRig, log: RecordingBroadcastLog = rig.log) {
        val stopsBefore = rig.radio.stops.size
        rig.broadcaster.stop()
        runCurrent()
        assertTrue("actor dead", rig.radio.stops.size > stopsBefore || log.named("stopped").isNotEmpty())
        assertTrue(log.named("stop").isNotEmpty())
        assertFalse("broadcaster wake lock still held", rig.wake.held)
    }

    @Test fun cancellationFromInputsIsAnInputFailureAndActorSurvives() = runTest {
        val rig = BRig(this)
        rig.inputs.inputs = PacketInputs(3, fullHealth)
        rig.inputs.throwCancellation = true
        started(rig)
        val p = decode(rig.radio.starts.single().data)
        assertEquals(HealthInfo.NONE, p.health)
        assertEquals(1, rig.controller.count(SosEvent.AdvertisingStarted))
        // Sonraki güncelleme de işlenir (aktör yaşıyor).
        update(rig, rig.active.copy(seq = 1))
        assertEquals(1, rig.radio.dataSets.size)
        assertActorAlive(rig)
    }

    @Test fun nestedTimeoutInsideInputsIsAnInputFailureAndActorSurvives() = runTest {
        val rig = BRig(this)
        rig.controller.echoHeartbeat = false
        rig.inputs.nestedTimeoutMs = 100L
        rig.broadcaster.start(rig.active)
        runCurrent()
        advance(100L)
        assertEquals(HealthInfo.NONE, decode(rig.radio.starts.single().data).health)
        rig.radio.completeStart()
        runCurrent()
        // Kalp atışı güncellemesinde de aynı hata: aktör durmaz, kısa kalp atışı sürer.
        advance(BleSosBroadcaster.DEGRADED_HEARTBEAT_MS)
        assertEquals(1, rig.controller.count(SosEvent.Heartbeat))
        update(rig, rig.active.copy(seq = 1))
        advance(100L)
        assertEquals(1, rig.radio.dataSets.size)
        assertActorAlive(rig)
    }

    @Test fun buildExceptionAtStartReportsErrorKeepsHeartbeatAndRecovers() = runTest {
        var failNext = 1
        val rig = BRig(this, buildPacket = { a, i, b, w ->
            if (failNext-- > 0) throw IllegalStateException("codec bug")
            PacketBuilder.build(a, i, b, w).manufacturerData
        })
        rig.broadcaster.start(rig.active)
        runCurrent()
        assertTrue(rig.radio.starts.isEmpty())
        // F2: kurma hatasında işlem yok; kilit komutun sonunda bırakılır.
        assertFalse(rig.wake.held)
        assertEquals(listOf(AdvertisingError.INTERNAL_ERROR), rig.controller.failures())
        assertTrue(rig.log.events.contains("error sid=${rig.active.sessionId} seq=0 err=INTERNAL_ERROR op=build"))
        // Kurulamayan paket kalıcı hata değildir; kalp atışı (30 sn) yeni seq ile yeniden kurar ve dener.
        advance(BleSosBroadcaster.DEGRADED_HEARTBEAT_MS)
        assertEquals(1, rig.controller.count(SosEvent.Heartbeat))
        assertEquals(1, decode(rig.radio.starts.single().data).seqNum)
        rig.radio.completeStart()
        runCurrent()
        assertEquals(1, rig.controller.count(SosEvent.AdvertisingStarted))
        assertActorAlive(rig)
    }

    @Test fun genericExceptionInHandleKeepsTheActorAndReleasesTheLock() = runTest {
        val rec = RecordingBroadcastLog()
        var throwOnce = true
        val flaky = object : BroadcastLog by rec {
            override fun start(sid: Long, seq: Int, phase: AdvPhase, bat: Int?) {
                if (throwOnce) {
                    throwOnce = false
                    throw IllegalStateException("log broken")
                }
                rec.start(sid, seq, phase, bat)
            }
        }
        val rig = BRig(this, broadcastLog = flaky)
        rig.broadcaster.start(rig.active)
        runCurrent()
        assertTrue(rig.logs.contains("sos broadcast command failed: IllegalStateException"))
        assertTrue(rig.radio.starts.isEmpty())
        // F2: komut istisnayla bitti, işlem yok: kilit `finally` içinde bırakıldı.
        assertFalse(rig.wake.held)
        assertTrue(rig.wake.releases > 0)
        assertActorAlive(rig, rec)
    }

    @Test fun staleGenerationCallbackWhileLiveKeepsTheActorAndNoLock() = runTest {
        val rig = started()
        val oldGen = rig.radio.lastGen
        // Yığın seti düşürür; merdiven 5 sn sonra yeni kuşakla yeniden kurar.
        rig.radio.completeStopped()
        runCurrent()
        advance(RetryPolicy.LADDER_MS[0])
        rig.radio.completeStart()
        runCurrent()
        assertNotEquals(oldGen, rig.radio.lastGen)
        assertFalse(rig.wake.held)
        val eventsBefore = rig.controller.events.toList()
        val releases = rig.wake.releases
        // Set Live, işlem yok: eski kuşağın geri çağrıları atılır, kilit komut sonunda bırakılır.
        rig.radio.completeData(oldGen, BleStatus.INTERNAL_ERROR)
        rig.radio.completeEnabled(false, oldGen)
        runCurrent()
        assertEquals(eventsBefore, rig.controller.events)
        assertFalse(rig.wake.held)
        assertEquals(releases + 2, rig.wake.releases)
        assertActorAlive(rig)
    }

    // ---- review R3: kurma hatası kalıcı değildir -----------------------------------------------------

    @Test fun buildFailureWhileLiveKeepsOldBytesAndIsNotPermanent() = runTest {
        var fail = false
        val rig = BRig(this, buildPacket = { a, i, b, w ->
            if (fail) throw IllegalArgumentException("bad seq")
            PacketBuilder.build(a, i, b, w).manufacturerData
        })
        started(rig)
        val gen = rig.radio.lastGen
        fail = true
        update(rig, rig.active.copy(seq = 1))
        assertTrue(rig.radio.dataSets.isEmpty())
        assertEquals(listOf(AdvertisingError.INTERNAL_ERROR), rig.controller.failures())
        assertTrue(rig.radio.stops.isEmpty())
        // BT kapanınca yine bildirilir ve açılınca yeniden kurulur (kalıcı sayılsaydı ikisi de olmazdı).
        rig.bt.emit(RadioState.OFF)
        runCurrent()
        assertEquals(AdvertisingError.BLUETOOTH_OFF, rig.controller.failures().last())
        assertTrue(rig.log.events.contains("interrupted sid=${rig.active.sessionId} seq=1"))
        assertEquals(listOf(gen), rig.radio.stops)
        rig.bt.emit(RadioState.ON)
        runCurrent()
        assertEquals(2, rig.radio.starts.size)
        // Önceki geçerli baytlar (seq 0) yeniden yayınlanır.
        assertEquals(0, decode(rig.radio.starts.last().data).seqNum)
    }

    @Test fun buildFailureIsClearedByTheNextSuccessfulDataOp() = runTest {
        var fail = false
        val rig = BRig(this, buildPacket = { a, i, b, w ->
            if (fail) throw IllegalArgumentException("bad seq")
            PacketBuilder.build(a, i, b, w).manufacturerData
        })
        started(rig)
        fail = true
        update(rig, rig.active.copy(seq = 1))
        fail = false
        update(rig, rig.active.copy(seq = 2))
        assertEquals(2, decode(rig.radio.dataSets.single().second).seqNum)
        rig.radio.completeData()
        runCurrent()
        assertEquals(
            listOf(SosEvent.AdvertisingStarted, SosEvent.AdvertisingFailed(AdvertisingError.INTERNAL_ERROR), SosEvent.AdvertisingStarted),
            rig.controller.events,
        )
        // Sonraki başarılı güncelleme tekrar AdvertisingStarted göndermez.
        update(rig, rig.active.copy(seq = 3))
        rig.radio.completeData()
        runCurrent()
        assertEquals(2, rig.controller.count(SosEvent.AdvertisingStarted))
    }

    // ---- review R4: boyut denetimi bizde; Android'in IAE'si geçici ----------------------------------

    @Test fun oversizedPacketIsPermanentDataTooLargeWithoutAndroidCall() = runTest {
        // 4 bayt üretici AD başlığı + 28 = 32 > 31.
        val rig = BRig(this, buildPacket = { _, _, _, _ -> ByteArray(28) })
        rig.broadcaster.start(rig.active)
        runCurrent()
        assertTrue(rig.radio.calls.isEmpty())
        assertEquals(listOf(AdvertisingError.DATA_TOO_LARGE), rig.controller.failures())
        assertTrue(rig.log.events.contains("error sid=${rig.active.sessionId} seq=0 err=DATA_TOO_LARGE op=build"))
        advance(hb)
        rig.bt.emit(RadioState.OFF)
        runCurrent()
        rig.bt.emit(RadioState.ON)
        runCurrent()
        assertTrue(rig.radio.starts.isEmpty())
    }

    @Test fun packetOfExactly31BytesIsSentToAndroid() = runTest {
        val rig = BRig(this, buildPacket = { _, _, _, _ -> ByteArray(27) })
        rig.broadcaster.start(rig.active)
        runCurrent()
        assertEquals(27, rig.radio.starts.single().data.size)
        assertTrue(rig.controller.failures().isEmpty())
    }

    @Test fun illegalArgumentFromStartFollowsTransientLadder() = runTest {
        val rig = BRig(this)
        rig.radio.startFailures += BleFailure.IllegalArgument
        started(rig, complete = false)
        assertEquals(listOf(AdvertisingError.INTERNAL_ERROR), rig.controller.failures())
        advance(RetryPolicy.LADDER_MS[0] - 1)
        assertEquals(1, rig.radio.starts.size)
        advance(1)
        assertEquals(2, rig.radio.starts.size)
    }

    @Test fun illegalArgumentFromParamsDuringPhaseChangeIsTransient() = runTest {
        val rig = started()
        rig.controller.echoHeartbeat = false
        val gen = rig.radio.lastGen
        rig.radio.setParamsFailure = BleFailure.IllegalArgument
        advance(tenMin)
        // F1: aynı andaki kalp atışının gidiş-dönüşü kapanır (aynı seq: işlem yok); kilit yalnızca zincir için kalır.
        rig.broadcaster.heartbeatUpdate(rig.controller.active)
        runCurrent()
        rig.radio.completeEnabled(false)
        runCurrent()
        assertEquals(AdvertisingError.INTERNAL_ERROR, rig.controller.failures().last())
        assertEquals(listOf(gen), rig.radio.stops)
        // R1 b: zincirin ortasındaki eşzamanlı hata da kilidi bırakır.
        assertFalse(rig.wake.held)
        rig.radio.setParamsFailure = null
        advance(RetryPolicy.LADDER_MS[0])
        assertEquals(2, rig.radio.starts.size)
        assertEquals(AdvPhase.BALANCED, rig.radio.starts.last().params.phase)
    }

    @Test fun illegalArgumentFromSetDataIsTransient() = runTest {
        val rig = started()
        rig.radio.setDataFailure = BleFailure.IllegalArgument
        update(rig, rig.active.copy(seq = 1))
        assertEquals(AdvertisingError.INTERNAL_ERROR, rig.controller.failures().last())
        rig.radio.setDataFailure = null
        advance(RetryPolicy.LADDER_MS[0])
        assertEquals(1, decode(rig.radio.starts.last().data).seqNum)
    }

    // ---- review R5: BLUETOOTH_OFF yalnızca radyo gerçekten kapalıysa --------------------------------

    @Test fun illegalStateWhileRadioOnIsTransientNotBluetoothOff() = runTest {
        val rig = BRig(this)
        rig.radio.startFailures += BleFailure.IllegalState
        started(rig, complete = false)
        assertEquals(listOf(AdvertisingError.INTERNAL_ERROR), rig.controller.failures())
        advance(RetryPolicy.LADDER_MS[0])
        assertEquals(2, rig.radio.starts.size)
    }

    @Test fun unknownRadioReadAtStartStillAttempts() = runTest {
        val rig = BRig(this, radioState = RadioState.UNKNOWN)
        started(rig)
        assertEquals(1, rig.radio.starts.size)
        assertEquals(1, rig.controller.count(SosEvent.AdvertisingStarted))
    }

    @Test fun radioNotOnWhileReadIsUnknownWaitsForOn() = runTest {
        val rig = BRig(this, radioState = RadioState.UNKNOWN)
        rig.radio.startFailures += BleFailure.RadioNotOn
        started(rig, complete = false)
        assertEquals(listOf(AdvertisingError.BLUETOOTH_OFF), rig.controller.failures())
        advance(RetryPolicy.LADDER_MS.sum())
        assertEquals(1, rig.radio.starts.size)
        rig.bt.emit(RadioState.ON)
        runCurrent()
        assertEquals(2, rig.radio.starts.size)
    }

    @Test fun unrequestedStopWithRadioOffWaitsForOn() = runTest {
        val rig = started()
        rig.bt.state = RadioState.OFF
        rig.radio.completeStopped()
        runCurrent()
        assertEquals(listOf(AdvertisingError.BLUETOOTH_OFF), rig.controller.failures())
    }

    // ---- review R6: ardışık sayı hata sınıfı başına ---------------------------------------------------

    @Test fun firstTransientErrorAfterLongPermissionRunStartsTheLadderAt5s() = runTest {
        val rig = BRig(this)
        repeat(4) { rig.radio.startFailures.addLast(BleFailure.PermissionDenied) }
        rig.radio.startFailures.addLast(BleFailure.Status(BleStatus.TOO_MANY_ADVERTISERS))
        started(rig, complete = false)
        repeat(3) { advance(hb) }
        assertEquals(4, rig.radio.starts.size)
        assertEquals(AdvertisingError.PERMISSION_MISSING, rig.controller.failures().last())
        // İzin verildi; sonraki kalp atışı denemesi geçici hata alır: merdiven 5 sn'den başlar.
        advance(hb)
        assertEquals(5, rig.radio.starts.size)
        assertEquals(AdvertisingError.TOO_MANY_ADVERTISERS, rig.controller.failures().last())
        advance(RetryPolicy.LADDER_MS[0] - 1)
        assertEquals(5, rig.radio.starts.size)
        advance(1)
        assertEquals(6, rig.radio.starts.size)
    }

    // ---- review R7: hemen düşen set merdiveni sıfırlamaz ------------------------------------------------

    /** Yayındaki set [liveMs] sonra yığın tarafından durdurulur; bir sonraki start'a kadar geçen süre döner. */
    private fun TestScope.dropAndWait(rig: BRig, liveMs: Long): Long {
        advance(liveMs)
        rig.radio.completeStopped()
        runCurrent()
        val n = rig.radio.starts.size
        var waited = 0L
        while (rig.radio.starts.size == n && waited < 2 * hb) {
            advance(1_000L)
            waited += 1_000L
        }
        // Re-review F2: yeniden deneme gerçekten oldu (vazgeçilseydi döngü 2 kalp atışında biterdi).
        assertTrue("no retry within ${2 * hb} ms", rig.radio.starts.size > n)
        rig.radio.completeStart()
        runCurrent()
        return waited
    }

    @Test fun setDroppedRightAfterEachStartEscalatesTheLadder() = runTest {
        val rig = started()
        val gaps = List(4) { dropAndWait(rig, liveMs = 1_000L) }
        assertEquals(listOf(5_000L, 15_000L, 60_000L), gaps.take(3))
        // Sonra yalnızca kalp atışında (5 sn döngüsü yok), ama vazgeçmeden: en geç bir kalp atışı (+ bir tik).
        assertTrue("gaps=$gaps", gaps[3] > 60_000L)
        assertTrue("gaps=$gaps", gaps[3] <= hb + BleSosBroadcaster.TICK_MS)
    }

    @Test fun setLostAfterAMinuteOnAirRestartsTheLadder() = runTest {
        val rig = BRig(this)
        rig.controller.echoHeartbeat = false
        rig.radio.startFailures += BleFailure.Status(BleStatus.TOO_MANY_ADVERTISERS)
        started(rig, complete = false)
        advance(RetryPolicy.LADDER_MS[0])
        rig.radio.completeStart()
        runCurrent()
        assertEquals(5_000L, dropAndWait(rig, liveMs = BleSosBroadcaster.LADDER_RESET_LIVE_MS))
    }

    // ---- review R8: her stop yolunda `stopped` -----------------------------------------------------------

    private fun BRig.stoppedCount() = log.named("stopped").size
    private fun BRig.ac01StoppedCount() = logs.count { it.startsWith("AC01 stopped=") }

    @Test fun stopDuringStartLogsStoppedAtOnceWithoutCallback() = runTest {
        val rig = started(complete = false)
        rig.radio.stopCallsBack = true
        rig.broadcaster.stop()
        runCurrent()
        assertEquals(listOf(rig.radio.lastGen), rig.radio.stops)
        assertEquals(listOf("stop sid=${rig.active.sessionId} seq=0", "stopped sid=${rig.active.sessionId}"), rig.log.events.takeLast(2))
        assertEquals(1, rig.ac01StoppedCount())
        advance(BleSosBroadcaster.STOP_CONFIRM_MS * 3)
        assertEquals(1, rig.stoppedCount())
    }

    @Test fun stopOfLiveSetWithoutCallbackLogsStoppedAfterBoundedWait() = runTest {
        val rig = started()
        rig.broadcaster.stop()
        runCurrent()
        assertEquals(0, rig.stoppedCount())
        advance(BleSosBroadcaster.STOP_CONFIRM_MS - 1)
        assertEquals(0, rig.stoppedCount())
        advance(1)
        assertEquals(1, rig.stoppedCount())
        assertEquals(1, rig.ac01StoppedCount())
        assertTrue(rig.logs.any { it.contains("not confirmed by callback") })
        // Geç gelen geri çağrı ikinci bir kayıt yazmaz.
        rig.radio.completeStopped()
        runCurrent()
        assertEquals(1, rig.stoppedCount())
    }

    @Test fun stopCallbackBeforeTheBoundLogsOnceAndCancelsTheWait() = runTest {
        val rig = started()
        rig.radio.stopCallsBack = true
        rig.broadcaster.stop()
        runCurrent()
        assertEquals(1, rig.stoppedCount())
        advance(BleSosBroadcaster.STOP_CONFIRM_MS * 3)
        assertEquals(1, rig.stoppedCount())
        assertFalse(rig.logs.any { it.contains("not confirmed by callback") })
    }

    @Test fun stopDuringPhaseChangeLogsStoppedOnce() = runTest {
        val rig = started()
        rig.controller.echoHeartbeat = false
        advance(tenMin)
        rig.radio.completeEnabled(false)
        runCurrent()
        rig.broadcaster.stop()
        runCurrent()
        advance(BleSosBroadcaster.STOP_CONFIRM_MS)
        assertEquals(1, rig.stoppedCount())
        rig.radio.completeParams()
        rig.radio.completeStopped()
        runCurrent()
        assertEquals(1, rig.stoppedCount())
    }

    @Test fun everyStopGetsItsOwnStoppedRecordEvenWhenTheyOverlap() = runTest {
        val rig = started()
        val first = rig.active
        rig.broadcaster.stop()
        runCurrent()
        val second = first.copy(sessionId = first.sessionId + 1, startedAtEpochMs = first.startedAtEpochMs + 60_000L)
        rig.controller.active = second
        rig.broadcaster.start(second)
        runCurrent()
        rig.radio.completeStart()
        runCurrent()
        rig.broadcaster.stop()
        runCurrent()
        // Önceki onay beklenirken gelen ikinci stop öncekini hemen yazar.
        assertEquals(listOf("stopped sid=${first.sessionId}"), rig.log.named("stopped"))
        advance(BleSosBroadcaster.STOP_CONFIRM_MS)
        assertEquals(listOf("stopped sid=${first.sessionId}", "stopped sid=${second.sessionId}"), rig.log.named("stopped"))
    }

    // ---- review R12: kalp atışı etiketi yarışa bağlı değil ---------------------------------------------

    @Test fun profileUpdateRacingTheHeartbeatIsNotLabelledAsHeartbeat() = runTest {
        val rig = started()
        rig.controller.echoHeartbeat = false
        advance(hb)
        assertEquals(1, rig.controller.count(SosEvent.Heartbeat))
        // #4'te Heartbeat'ten önce kuyrukta bekleyen ProfileChanged önce işlenir: önce profil (seq 1), sonra
        // kalp atışının kendi güncellemesi (seq 2).
        update(rig, rig.active.copy(seq = 1))
        rig.radio.completeData()
        runCurrent()
        rig.broadcaster.heartbeatUpdate(rig.active.copy(seq = 2))
        runCurrent()
        rig.radio.completeData()
        runCurrent()
        assertEquals(
            listOf(
                "update sid=${rig.active.sessionId} seq=1 ph=LOW_LATENCY bat=80 air=true hb=false late=null",
                "update sid=${rig.active.sessionId} seq=2 ph=LOW_LATENCY bat=80 air=true hb=true late=0",
            ),
            rig.log.named("update"),
        )
    }

    @Test fun profileUpdateWhileOffAirIsNotARetryPoint() = runTest {
        val rig = started()
        rig.radio.completeData() // yok sayılır (işlem yok)
        rig.bt.emit(RadioState.OFF)
        runCurrent()
        rig.bt.state = RadioState.ON // ON yayını kaçtı
        update(rig, rig.active.copy(seq = 1))
        assertEquals(1, rig.radio.starts.size)
        // Kalp atışının güncellemesi K5 yeniden deneme noktasıdır ve radyoyu yeniden okur.
        advance(hb)
        assertEquals(2, rig.radio.starts.size)
    }

    // ---- review R11: evre değişimi ve diğer kenar durumlar ------------------------------------------------

    /** Live set için 10. dakikadaki evre değişimini [steps] adım ilerletir (0 = yalnızca kapatma istendi). */
    private fun TestScope.phaseChangeUpTo(rig: BRig, steps: Int) {
        advance(tenMin)
        if (steps >= 1) {
            rig.radio.completeEnabled(false)
            runCurrent()
        }
        if (steps >= 2) {
            rig.radio.completeParams()
            runCurrent()
        }
    }

    @Test fun stopDuringEachPhaseChangeStepStopsTheSameSetAndIgnoresLateCallbacks() = runTest {
        for (step in 0..2) {
            val rig = started()
            rig.controller.echoHeartbeat = false
            val gen = rig.radio.lastGen
            phaseChangeUpTo(rig, step)
            rig.broadcaster.stop()
            runCurrent()
            assertEquals("step $step", listOf(gen), rig.radio.stops)
            // Geç gelen adım geri çağrıları yeni bir işlem başlatmaz.
            val calls = rig.radio.calls.size
            rig.radio.completeEnabled(false)
            rig.radio.completeParams()
            rig.radio.completeEnabled(true)
            runCurrent()
            assertEquals("step $step", calls, rig.radio.calls.size)
            assertTrue(rig.log.named("phase").isEmpty())
            advance(BleSosBroadcaster.STOP_CONFIRM_MS)
            assertEquals("step $step", 1, rig.log.named("stopped").size)
        }
    }

    @Test fun watchdogFiresInEveryOpState() = runTest {
        val ops = listOf("enable:false", "params", "enable:true", "data")
        for (op in ops) {
            val rig = started()
            rig.controller.echoHeartbeat = false
            val gen = rig.radio.lastGen
            when (op) {
                "data" -> update(rig, rig.active.copy(seq = 1))
                else -> phaseChangeUpTo(rig, ops.indexOf(op))
            }
            advance(BleSosBroadcaster.OP_TIMEOUT_MS - 1)
            assertTrue(op, rig.controller.failures().isEmpty())
            advance(1)
            assertEquals(op, listOf(AdvertisingError.INTERNAL_ERROR), rig.controller.failures())
            assertEquals(op, listOf(gen), rig.radio.stops)
            assertTrue(op, rig.log.events.contains("error sid=${rig.active.sessionId} seq=${if (op == "data") 1 else 0} err=INTERNAL_ERROR op=watchdog"))
            // Geçici merdiven: 5 sn sonra yeni set, şimdiki evre ve son baytlarla.
            advance(RetryPolicy.LADDER_MS[0])
            assertEquals(op, 2, rig.radio.starts.size)
            assertEquals(op, if (op == "data") AdvPhase.LOW_LATENCY else AdvPhase.BALANCED, rig.radio.starts.last().params.phase)
        }
    }

    @Test fun phaseTimerDuringStartIsAppliedAfterSuccess() = runTest {
        // Geri yükleme: SOS 9 dk 58 sn önce başladı; evre zamanlayıcısı 2 sn sonra, set hâlâ başlarken dolar.
        val rig = BRig(this, wall = BRig.DEFAULT_ACTIVE.startedAtEpochMs + tenMin - 2_000L)
        rig.controller.echoHeartbeat = false
        started(rig, complete = false)
        val gen = rig.radio.lastGen
        assertEquals(AdvPhase.LOW_LATENCY, rig.radio.starts.single().params.phase)
        advance(2_000L)
        assertEquals(1, rig.radio.calls.size)
        rig.radio.completeStart()
        runCurrent()
        assertEquals(listOf("enable:$gen:false"), rig.enableCalls())
        rig.radio.completeEnabled(false)
        runCurrent()
        assertEquals(AdvPhase.BALANCED, rig.radio.paramsSets.single().phase)
    }

    @Test fun phaseTimerDuringDataOpRunsAfterTheDataOp() = runTest {
        val rig = started()
        rig.controller.echoHeartbeat = false
        val gen = rig.radio.lastGen
        advance(tenMin - 1_000L)
        update(rig, rig.active.copy(seq = 1))
        advance(1_000L)
        assertTrue(rig.enableCalls().isEmpty())
        rig.radio.completeData()
        runCurrent()
        assertEquals(listOf("enable:$gen:false"), rig.enableCalls())
    }

    @Test fun phaseChangeAlwaysKeepsHighTxPower() = runTest {
        val rig = started()
        rig.controller.echoHeartbeat = false
        fun completePhaseChange() {
            rig.radio.completeEnabled(false)
            runCurrent()
            rig.radio.completeParams()
            runCurrent()
            rig.radio.completeEnabled(true)
            runCurrent()
        }
        advance(tenMin)
        completePhaseChange()
        rig.battery.value = 25
        update(rig, rig.active.copy(seq = 1))
        completePhaseChange()
        assertEquals(listOf(AdvPhase.BALANCED, AdvPhase.LOW_POWER), rig.radio.paramsSets.map { it.phase })
        assertTrue(rig.radio.paramsSets.all { it.txPowerLevel == BleSosBroadcaster.TX_POWER_HIGH_DBM })
        assertTrue(rig.radio.starts.all { it.params.txPowerLevel == BleSosBroadcaster.TX_POWER_HIGH_DBM })
    }

    @Test fun syncFailureOfDisableTearsDownAndFollowsLadder() = runTest {
        val rig = started()
        rig.controller.echoHeartbeat = false
        val gen = rig.radio.lastGen
        rig.radio.setEnabledFailure = BleFailure.Other
        advance(tenMin)
        assertEquals(listOf(gen), rig.radio.stops)
        assertEquals(listOf(AdvertisingError.INTERNAL_ERROR), rig.controller.failures())
        rig.radio.setEnabledFailure = null
        advance(RetryPolicy.LADDER_MS[0])
        assertEquals(AdvPhase.BALANCED, rig.radio.starts.last().params.phase)
    }

    @Test fun btOffDuringPhaseChangeThenOnRecreatesWithCurrentPhase() = runTest {
        val rig = started()
        rig.controller.echoHeartbeat = false
        val gen = rig.radio.lastGen
        phaseChangeUpTo(rig, 1)
        rig.bt.emit(RadioState.OFF)
        runCurrent()
        assertEquals(listOf(gen), rig.radio.stops)
        assertEquals(listOf(AdvertisingError.BLUETOOTH_OFF), rig.controller.failures())
        rig.radio.completeParams() // eski kuşak: yok sayılır
        runCurrent()
        assertEquals(1, rig.radio.starts.size)
        rig.bt.emit(RadioState.ON)
        runCurrent()
        assertEquals(AdvPhase.BALANCED, rig.radio.starts.last().params.phase)
        assertArrayEquals(rig.radio.starts.first().data, rig.radio.starts.last().data)
    }

    /** Q2 (c): aynı SOS ama farklı (sid, seq) ile gelen start = güncelleme + "yayında olduğundan emin ol". */
    @Test fun ensureWithDifferentSeqIsUpdateNotNewSession() = runTest {
        val rig = started()
        val gen = rig.radio.lastGen
        rig.broadcaster.start(rig.active.copy(seq = 3))
        runCurrent()
        assertEquals(listOf("start:$gen:LOW_LATENCY:tx=1", "data:$gen"), rig.radio.calls)
        assertEquals(3, decode(rig.radio.dataSets.single().second).seqNum)
        assertEquals(1, rig.log.named("start").size)
        assertEquals(1, rig.bt.opened)
        rig.radio.completeData()
        runCurrent()
        assertEquals(1, rig.controller.count(SosEvent.AdvertisingStarted))
    }

    @Test fun ensureWithDifferentSeqWhileOffAirRetriesWithTheNewBytes() = runTest {
        val rig = BRig(this)
        rig.radio.startFailures.addLast(BleFailure.PermissionDenied)
        started(rig, complete = false)
        rig.broadcaster.start(rig.active.copy(seq = 4))
        runCurrent()
        assertEquals(2, rig.radio.starts.size)
        assertEquals(4, decode(rig.radio.starts.last().data).seqNum)
    }

    /** K2: mandal tek oturumda 31–35 %'de LOW_POWER'da kalır, 36 %'de bırakır. */
    @Test fun lowBatteryLatchHoldsBetween31And35Percent() = runTest {
        val rig = started()
        rig.controller.echoHeartbeat = false
        fun step(pct: Int, seq: Int) {
            rig.battery.value = pct
            update(rig, rig.active.copy(seq = seq))
            // Bekleyen evre değişimi ve veri işlemleri tamamlanır.
            repeat(4) {
                rig.radio.completeEnabled(false); runCurrent()
                rig.radio.completeParams(); runCurrent()
                rig.radio.completeEnabled(true); runCurrent()
                rig.radio.completeData(); runCurrent()
            }
        }
        step(25, 1)
        step(31, 2)
        step(35, 3)
        assertEquals(listOf("phase from=LOW_LATENCY ph=LOW_POWER bat=25"), rig.log.named("phase"))
        step(36, 4)
        assertEquals("phase from=LOW_POWER ph=LOW_LATENCY bat=36", rig.log.named("phase").last())
    }

    /** E5: mandal kalıcı değildir; geri yüklemede 33 % zaman evresidir, 25 % yine LOW_POWER. */
    @Test fun lowBatteryLatchIsNotCarriedAcrossARestore() = runTest {
        val restored = BRig(this, batteryPct = 33)
        started(restored, complete = false)
        assertEquals(AdvPhase.LOW_LATENCY, restored.radio.starts.single().params.phase)
        val low = BRig(this, batteryPct = 25)
        started(low, complete = false)
        assertEquals(AdvPhase.LOW_POWER, low.radio.starts.single().params.phase)
    }
}
