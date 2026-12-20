package com.connect.mobile.relay

import com.connect.mobile.sos.SosState
import com.connect.mobile.sos.broadcast.BRig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * OSP-103 (K4, AC-S6-4.4): geri sayımsız manuel SOS, AppContainer'daki bağlantıyla: GERÇEK denetleyici, motor
 * ([RelayRunner]) ve kurban yayıncısı (BleSosBroadcaster); yalnızca radyo, servis ve depo sahtedir.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RelayOwnSosOrderTest {

    /** AndroidRelayServiceLauncher + RelayService: aynı yaşam döngüsü kararları, Android çağrıları olmadan. */
    private class ServiceLauncher(private val runner: RelayRunner, private val serviceScope: CoroutineScope) : RelayServiceLauncher {
        override fun start(): Boolean = runner.serviceLifecycle.requestStart {}.also {
            runner.serviceLifecycle.onStartCommand(RelayServiceCommand.START, bluetoothGranted = true, sdk = 37)
            runner.attach(serviceScope)
        }

        override fun adoptRestartedService() = runner.want()
        override suspend fun stop() = runner.serviceLifecycle.requestStop {}
    }

    private class Wired(scope: TestScope, stopCallsBack: Boolean) {
        val relay = RunnerRig(scope, stopCallsBack)
        val sos = MutableStateFlow<SosState>(SosState.Standby)
        val controller = DefaultRelayController(
            scope.backgroundScope,
            FakeConsentStore(consent = true, enabled = true),
            FakeEnvironment(),
            sos,
            ServiceLauncher(relay.runner, scope.backgroundScope),
            relay.runner.activeRun,
            RelayLog.NONE,
        )
        val victim = BRig(scope, beforeSession = { controller.yieldToOwnSos() }).apply { radio.now = { scope.currentTime } }

        /** StandbySosController gibi: önce durum, hemen ardından yayıncı. */
        fun manualSos() {
            sos.value = victim.active
            victim.broadcaster.start(victim.active)
        }
    }

    private fun TestScope.relaying(stopCallsBack: Boolean): Wired {
        val sys = Wired(this, stopCallsBack)
        runCurrent()
        sys.relay.scanner.emit(distinctivePacket().bytes())
        advanceTimeBy(1_000) // yayın penceresinde, aktarıcının seti canlı
        runCurrent()
        assertTrue(sys.controller.state.value is RelayState.Active)
        assertEquals(1, sys.relay.advertiser.starts.size)
        return sys
    }

    @Test fun relayLeavesTheAirBeforeTheVictimSetStarts() = runTest {
        val sys = relaying(stopCallsBack = true)
        val t0 = currentTime
        sys.manualSos()
        runCurrent()
        assertEquals(t0, sys.victim.radio.startTimes.single().second)
        assertEquals(1, sys.relay.advertiser.stops.size)
        assertEquals(1, sys.relay.scanner.stops)
        assertFalse(sys.relay.runner.running.value)
        assertEquals(RelayState.Suspended(SuspendReason.OWN_SOS, 50), sys.controller.state.value)
    }

    /** onStopped hiç gelmez: aktarıcı en çok 2 sn bekler, kurbanın yayını hemen sonra başlar. */
    @Test fun unconfirmedRelayStopDelaysTheVictimByTwoSecondsOnly() = runTest {
        val sys = relaying(stopCallsBack = false)
        val t0 = currentTime
        sys.manualSos()
        advanceTimeBy(RelayRunner.STOP_CONFIRM_MS - 1)
        runCurrent()
        assertEquals(1, sys.relay.advertiser.stops.size)
        assertEquals(0, sys.victim.radio.starts.size)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(t0 + RelayRunner.STOP_CONFIRM_MS, sys.victim.radio.startTimes.single().second)
    }
}
