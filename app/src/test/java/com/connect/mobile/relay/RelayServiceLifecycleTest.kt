package com.connect.mobile.relay

import com.connect.mobile.relay.RelayServiceAction.ASK_CONTROLLER
import com.connect.mobile.relay.RelayServiceAction.FOREGROUND_THEN_RUN
import com.connect.mobile.relay.RelayServiceAction.FOREGROUND_THEN_STOP
import com.connect.mobile.relay.RelayServiceAction.STOP_QUIETLY
import com.connect.mobile.relay.RelayServiceCommand.START
import com.connect.mobile.relay.RelayServiceCommand.STICKY_RESTART
import com.connect.mobile.relay.RelayServiceCommand.STOP
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * OSP-102 bağımsız inceleme R1/R2/R3/R5: başlatıcı + servis yaşam döngüsü kararları, sanal zamanda. Android
 * çağrıları (startForegroundService / stopService) sayaçlı lambdalardır; servis örneği [Instance] ile taklit edilir
 * (kendi kapsamı + onCreate/onStartCommand/onDestroy, RelayService'in yaptığı gibi).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RelayServiceLifecycleTest {

    private fun TestScope.advance(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    private fun packet() = distinctivePacket().bytes()

    /** RelayService örneği taklidi. */
    private class Instance(private val rig: RunnerRig, parent: CoroutineScope) {
        private val lifecycle = rig.runner.serviceLifecycle
        val scope = CoroutineScope(parent.coroutineContext + Job(parent.coroutineContext[Job]))
        val id = lifecycle.onCreate()
        var attached = false

        fun command(c: RelayServiceCommand, granted: Boolean = true, sdk: Int = 37): RelayServiceAction {
            val action = lifecycle.onStartCommand(c, granted, sdk)
            if (action == FOREGROUND_THEN_RUN) attached = rig.runner.attach(scope)
            return action
        }

        fun destroy() {
            scope.cancel()
            lifecycle.onDestroy(id)
        }
    }

    private class Android {
        var foregroundStarts = 0
        var stopServices = 0
        val start: () -> Unit = { foregroundStarts++ }
        val stop: () -> Unit = { stopServices++ }
    }

    @Test fun normalStartAndStopCallStopService() = runTest {
        val rig = RunnerRig(this)
        val android = Android()
        val lifecycle = rig.runner.serviceLifecycle
        assertTrue(lifecycle.requestStart(android.start))
        val service = Instance(rig, backgroundScope)
        assertEquals(FOREGROUND_THEN_RUN, service.command(START))
        runCurrent()
        assertTrue(rig.runner.running.value)

        lifecycle.requestStop(android.stop)

        assertEquals(1, android.stopServices)
        assertFalse(rig.runner.running.value)
    }

    /** R1: başlatma beklerken (onStartCommand gelmeden) stopService çağrılmaz; servis startForeground'dan sonra durur. */
    @Test fun reviewR1_stopWhileStartIsPendingDoesNotCallStopService() = runTest {
        val rig = RunnerRig(this)
        val android = Android()
        val lifecycle = rig.runner.serviceLifecycle
        assertTrue(lifecycle.requestStart(android.start))

        lifecycle.requestStop(android.stop)
        assertEquals("startForeground'dan önce stopService = çökme", 0, android.stopServices)

        val service = Instance(rig, backgroundScope)
        assertEquals(FOREGROUND_THEN_STOP, service.command(START))
        assertEquals(0, rig.enginesMade)
    }

    /** R2 (a): stop, hemen ardından start; eski örneğin geç onDestroy'u yeni başlatmayı silmez. */
    @Test fun reviewR2_lateOnDestroyOfTheOldInstanceDoesNotCancelANewStart() = runTest {
        val rig = RunnerRig(this)
        val android = Android()
        val lifecycle = rig.runner.serviceLifecycle
        lifecycle.requestStart(android.start)
        val old = Instance(rig, backgroundScope)
        old.command(START)
        runCurrent()

        lifecycle.requestStop(android.stop)
        assertEquals(1, android.stopServices)
        assertTrue(lifecycle.requestStart(android.start))
        old.destroy() // stopService'in onDestroy'u yeni başlatmadan SONRA çalışır
        val fresh = Instance(rig, backgroundScope)

        assertEquals(FOREGROUND_THEN_RUN, fresh.command(START))
        runCurrent()
        assertTrue(fresh.attached)
        assertTrue(rig.runner.isWanted())
        assertTrue(rig.runner.running.value)
        assertEquals(2, rig.scanner.starts)
    }

    /** R2 (b): durdurma onStopped'ı beklerken gelen başlatma; durdurmanın sondaki stopService'i onu öldürmez. */
    @Test fun reviewR2_startDuringTheStopConfirmWaitKeepsTheService() = runTest {
        val rig = RunnerRig(this, stopCallsBack = false) // onStopped hiç gelmez: stop 2 sn bekler
        val android = Android()
        val lifecycle = rig.runner.serviceLifecycle
        lifecycle.requestStart(android.start)
        val service = Instance(rig, backgroundScope)
        service.command(START)
        runCurrent()
        rig.scanner.emit(packet())
        advance(1_000) // yayın penceresinde, set canlı

        val stopping = launch { lifecycle.requestStop(android.stop) }
        runCurrent()
        assertFalse(stopping.isCompleted)
        assertTrue(lifecycle.requestStart(android.start))
        assertEquals(FOREGROUND_THEN_RUN, service.command(START))
        advance(RelayRunner.STOP_CONFIRM_MS)

        assertTrue(stopping.isCompleted)
        assertEquals(0, android.stopServices)
        assertTrue(rig.runner.isWanted())
        assertTrue(rig.runner.running.value)
    }

    /** R3: reddedilen tekrar başlatma çalışan motoru durdurmaz; hiçbir şey çalışmıyorsa want geri alınır. */
    @Test fun reviewR3_refusedRepeatStartNeverCancelsARunningEngine() = runTest {
        val rig = RunnerRig(this)
        val lifecycle = rig.runner.serviceLifecycle
        lifecycle.requestStart {}
        Instance(rig, backgroundScope).command(START)
        runCurrent()

        assertFalse(lifecycle.requestStart { throw IllegalStateException("background FGS start not allowed") })
        assertFalse(lifecycle.requestStart { throw SecurityException("denied") })
        runCurrent()

        assertTrue(rig.runner.isWanted())
        assertTrue(rig.runner.running.value)
        assertEquals(0, rig.scanner.stops)
    }

    @Test fun reviewR3_refusedFirstStartWithdrawsOnlyItsOwnWant() = runTest {
        val rig = RunnerRig(this)
        val android = Android()
        val lifecycle = rig.runner.serviceLifecycle

        assertFalse(lifecycle.requestStart { throw IllegalStateException("background FGS start not allowed") })

        assertFalse(rig.runner.isWanted())
        // Bekleyen başlatma sayılmadı: sonraki durdurma stopService'i yine çağırır.
        lifecycle.requestStop(android.stop)
        assertEquals(1, android.stopServices)
    }

    /** R5: yapışkan yeniden başlatmada istenmiyorsa startForeground yok, denetleyiciye sorulur (OSP-103); START'ta sözleşme gereği var. */
    @Test fun reviewR5_foregroundOnlyWhenTheStartContractRequiresIt() = runTest {
        val rig = RunnerRig(this)
        val service = Instance(rig, backgroundScope)

        assertEquals(ASK_CONTROLLER, service.command(STICKY_RESTART))
        assertEquals(FOREGROUND_THEN_STOP, service.command(START))
        assertEquals(STOP_QUIETLY, service.command(STOP))
        // İzin yok: 34 altında START'ta önce startForeground, 34+'da hiç (SecurityException).
        rig.runner.want()
        assertEquals(FOREGROUND_THEN_STOP, service.command(START, granted = false, sdk = 33))
        rig.runner.want()
        assertEquals(STOP_QUIETLY, service.command(START, granted = false, sdk = 34))
        rig.runner.want()
        assertEquals(STOP_QUIETLY, service.command(STICKY_RESTART, granted = false, sdk = 33))
        assertFalse(rig.runner.isWanted())
        assertEquals(0, rig.enginesMade)
    }

    /** OSP-103: denetleyici onaylayınca servis motoru bağlar; arada durdurma geldiyse bağlayamaz (K4). */
    @Test fun adoptedStickyRestartAttachesUnlessStoppedInBetween() = runTest {
        val rig = RunnerRig(this)
        val android = Android()
        val service = Instance(rig, backgroundScope)
        assertEquals(ASK_CONTROLLER, service.command(STICKY_RESTART))
        assertFalse("sorulmadan bağlanamaz", rig.runner.attach(service.scope))

        rig.runner.want() // AndroidRelayServiceLauncher.adoptRestartedService
        rig.runner.serviceLifecycle.requestStop(android.stop) // kendi SOS'u araya girdi
        assertFalse(rig.runner.attach(service.scope))
        assertEquals(1, android.stopServices)
        assertEquals(0, rig.enginesMade)

        rig.runner.want()
        assertTrue(rig.runner.attach(service.scope))
        runCurrent()
        assertTrue(rig.runner.running.value)
    }

    @Test fun actionStopClearsWantAndCancelsTheEngine() = runTest {
        val rig = RunnerRig(this)
        val lifecycle = rig.runner.serviceLifecycle
        lifecycle.requestStart {}
        val service = Instance(rig, backgroundScope)
        service.command(START)
        runCurrent()

        assertEquals(STOP_QUIETLY, service.command(STOP))
        runCurrent()

        assertFalse(rig.runner.isWanted())
        assertFalse(rig.runner.running.value)
        assertEquals(1, rig.scanner.stops)
    }
}
