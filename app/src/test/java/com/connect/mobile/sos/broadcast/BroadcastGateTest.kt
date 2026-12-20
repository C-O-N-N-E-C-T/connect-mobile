package com.connect.mobile.sos.broadcast

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** OSP-103 (K4): yeni SOS'tan önceki aktarıcı kapısı. Kapı ne yaparsa yapsın SOS yayına çıkar. */
@OptIn(ExperimentalCoroutinesApi::class)
class BroadcastGateTest {

    @Test fun newSosWaitsForTheGateWithTheWakeLockHeld() = runTest {
        val rig = BRig(this, beforeSession = { delay(1_500) })
        rig.broadcaster.start(rig.active)
        advanceTimeBy(1_499)
        runCurrent()
        assertEquals(0, rig.radio.starts.size)
        assertTrue("kapı beklenirken CPU uyumamalı", rig.wake.held)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(1, rig.radio.starts.size)
    }

    @Test fun gateThatNeverReturnsDelaysTheSosAtMostThreeSeconds() = runTest {
        val rig = BRig(this, beforeSession = { awaitCancellation() })
        rig.broadcaster.start(rig.active)
        advanceTimeBy(BleSosBroadcaster.GATE_TIMEOUT_MS - 1)
        runCurrent()
        assertEquals(0, rig.radio.starts.size)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(1, rig.radio.starts.size)
    }

    @Test fun failingGateDoesNotStopTheSos() = runTest {
        val gates: List<suspend () -> Unit> = listOf(
            { throw IllegalStateException("relay broken") },
            { throw CancellationException("relay scope cancelled") },
            { withTimeout(10) { awaitCancellation() } },
        )
        for (gate in gates) {
            val rig = BRig(this, beforeSession = gate)
            rig.broadcaster.start(rig.active)
            advanceTimeBy(10)
            runCurrent()
            assertEquals(1, rig.radio.starts.size)
        }
    }

    @Test fun onlyANewSosPassesTheGate() = runTest {
        var passes = 0
        val rig = BRig(this, beforeSession = { passes++ })
        rig.broadcaster.start(rig.active)
        runCurrent()
        rig.radio.completeStart()
        rig.broadcaster.start(rig.active) // aynı SOS: "yayında olduğundan emin ol"
        rig.broadcaster.update(rig.active.copy(seq = 1))
        runCurrent()
        assertEquals(1, passes)

        rig.broadcaster.start(rig.active.copy(sessionId = 7L, startedAtEpochMs = rig.active.startedAtEpochMs + 1))
        runCurrent()
        assertEquals(2, passes)
    }
}
