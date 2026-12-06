package com.connect.mobile.sos.broadcast

import com.connect.mobile.readiness.RadioState
import com.connect.mobile.sos.AdvertisingError
import com.connect.mobile.sos.SosEvent
import com.connect.mobile.sos.SosState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * OSP-88 review R1 (b): yayıncının WakeLock'u yalnızca bir işlem sürerken tutulur (oturum başlangıcı,
 * kurtarma başlatması, K1 evre değişiminin üç adımı, veri güncellemesi, her yeniden deneme); işlem bitince,
 * başarısız olunca, eskiyince ya da stop'ta bırakılır; her alış en çok 10 sn'dir.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BroadcastWakeLockTest {
    private val tenMin = IntervalPolicy.FIRST_PHASE_MS

    private fun TestScope.advance(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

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

    /** Her testin sonunda: her alış ≤ 10 sn ve hiçbir tutma aralığı 10 sn'yi aşmadı. */
    private fun BRig.assertBounded() {
        assertTrue(wake.timeouts.isNotEmpty())
        assertTrue("timeouts=${wake.timeouts}", wake.timeouts.all { it in 1..BroadcastWakeLock.MAX_TIMEOUT_MS })
        assertTrue("longest=${wake.longestHoldMs}", wake.longestHoldMs <= BroadcastWakeLock.MAX_TIMEOUT_MS)
    }

    @Test fun heldWhileStartIsInFlightAndReleasedOnSuccess() = runTest {
        val rig = started(complete = false)
        assertTrue(rig.wake.held)
        rig.radio.completeStart()
        runCurrent()
        assertFalse(rig.wake.held)
        rig.assertBounded()
    }

    @Test fun heldWhileInputsAreReadBeforeTheStartCall() = runTest {
        val rig = BRig(this)
        rig.inputs.delayMs = 500
        rig.broadcaster.start(rig.active)
        runCurrent()
        assertTrue(rig.radio.starts.isEmpty())
        assertTrue(rig.wake.held)
        advance(500)
        assertEquals(1, rig.radio.starts.size)
        assertTrue(rig.wake.held)
        rig.radio.completeStart()
        runCurrent()
        assertFalse(rig.wake.held)
        rig.assertBounded()
    }

    @Test fun notHeldBetweenOperations() = runTest {
        val rig = started()
        assertFalse(rig.wake.held)
        // Kalp atışı beklenirken (5 dk) kilit yok; zamanlayıcı kilit almaz.
        advance(BleSosBroadcaster.HEARTBEAT_MS - 1)
        assertFalse(rig.wake.held)
        rig.assertBounded()
    }

    @Test fun releasedWhenStartFailsSynchronouslyAndHeldAgainForTheRetry() = runTest {
        val rig = BRig(this)
        rig.radio.startFailures += BleFailure.Status(BleStatus.TOO_MANY_ADVERTISERS)
        started(rig, complete = false)
        assertFalse(rig.wake.held)
        advance(RetryPolicy.LADDER_MS[0])
        assertEquals(2, rig.radio.starts.size)
        assertTrue(rig.wake.held)
        rig.radio.completeStart()
        runCurrent()
        assertFalse(rig.wake.held)
        rig.assertBounded()
    }

    @Test fun releasedWhenStartCallbackFails() = runTest {
        val rig = started(complete = false)
        rig.radio.completeStart(status = BleStatus.INTERNAL_ERROR)
        runCurrent()
        assertFalse(rig.wake.held)
        rig.assertBounded()
    }

    @Test fun releasedByWatchdogWhenNoCallbackArrives() = runTest {
        val rig = started(complete = false)
        advance(BleSosBroadcaster.OP_TIMEOUT_MS - 1)
        assertTrue(rig.wake.held)
        advance(1)
        assertFalse(rig.wake.held)
        assertEquals(AdvertisingError.INTERNAL_ERROR, rig.controller.failures().last())
        rig.assertBounded()
    }

    @Test fun heldAcrossEachStepOfThePhaseChange() = runTest {
        val rig = started()
        rig.controller.echoHeartbeat = false
        advance(tenMin)
        assertTrue(rig.wake.held)
        // Her adım kilidi yeniden alır (süre yenilenir): kapat → parametre → aç.
        var acquired = rig.wake.timeouts.size
        rig.radio.completeEnabled(false)
        runCurrent()
        assertTrue(rig.wake.held)
        assertEquals(acquired + 1, rig.wake.timeouts.size)
        acquired = rig.wake.timeouts.size
        rig.radio.completeParams()
        runCurrent()
        assertTrue(rig.wake.held)
        assertEquals(acquired + 1, rig.wake.timeouts.size)
        rig.radio.completeEnabled(true)
        runCurrent()
        assertFalse(rig.wake.held)
        rig.assertBounded()
    }

    @Test fun heldDuringDataUpdateAndReleasedOnCallback() = runTest {
        val rig = started()
        update(rig, rig.active.copy(seq = 1))
        assertTrue(rig.wake.held)
        rig.radio.completeData()
        runCurrent()
        assertFalse(rig.wake.held)
        rig.assertBounded()
    }

    @Test fun releasedWhenDataUpdateFails() = runTest {
        val rig = started()
        update(rig, rig.active.copy(seq = 1))
        rig.radio.completeData(status = BleStatus.INTERNAL_ERROR)
        runCurrent()
        assertFalse(rig.wake.held)
        rig.assertBounded()
    }

    @Test fun releasedOnStopDuringStart() = runTest {
        val rig = started(complete = false)
        rig.broadcaster.stop()
        runCurrent()
        assertFalse(rig.wake.held)
        // Durdurulmuş kuşağın geç başarısı (eski) kilidi yeniden tutmaz.
        rig.radio.completeStart()
        runCurrent()
        assertFalse(rig.wake.held)
        rig.assertBounded()
    }

    @Test fun releasedOnStopDuringPhaseChange() = runTest {
        val rig = started()
        rig.controller.echoHeartbeat = false
        advance(tenMin)
        rig.radio.completeEnabled(false)
        runCurrent()
        assertTrue(rig.wake.held)
        rig.broadcaster.stop()
        runCurrent()
        assertFalse(rig.wake.held)
        rig.radio.completeParams()
        runCurrent()
        assertFalse(rig.wake.held)
        rig.assertBounded()
    }

    @Test fun releasedOnBluetoothOffDuringOp() = runTest {
        val rig = started()
        update(rig, rig.active.copy(seq = 1))
        assertTrue(rig.wake.held)
        rig.bt.emit(RadioState.OFF)
        runCurrent()
        assertFalse(rig.wake.held)
        assertEquals(AdvertisingError.BLUETOOTH_OFF, rig.controller.failures().last())
        rig.assertBounded()
    }

    @Test fun heldForRecoveryStartAfterBluetoothOn() = runTest {
        val rig = started()
        rig.bt.emit(RadioState.OFF)
        runCurrent()
        assertFalse(rig.wake.held)
        rig.bt.emit(RadioState.ON)
        runCurrent()
        assertTrue(rig.wake.held)
        rig.radio.completeStart()
        runCurrent()
        assertFalse(rig.wake.held)
        assertEquals(2, rig.controller.count(SosEvent.AdvertisingStarted))
        rig.assertBounded()
    }

    @Test fun acquireFailureNeverStopsBroadcasting() = runTest {
        val rig = BRig(this)
        val throwing = object : BroadcastWakeLock {
            override fun acquire(timeoutMs: Long) = throw IllegalStateException("no power manager")
            override fun release() = throw IllegalStateException("no power manager")
        }
        val b = BleSosBroadcaster(
            scope = backgroundScope,
            radio = rig.radio,
            btState = rig.bt,
            battery = rig.battery,
            inputs = rig.inputs,
            broadcastLog = rig.log,
            clock = rig.clock,
            wallClock = { rig.wall },
            log = com.connect.mobile.util.AppLogger { },
            wakeLock = throwing,
        )
        val events = mutableListOf<SosEvent>()
        b.attach { events += it }
        b.start(rig.active)
        runCurrent()
        rig.radio.completeStart()
        runCurrent()
        assertEquals(listOf<SosEvent>(SosEvent.AdvertisingStarted), events)
    }
}
