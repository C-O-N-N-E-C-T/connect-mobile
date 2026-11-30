package com.connect.mobile.ui.sos

import com.connect.mobile.auth.grant.SchedulerMonotonicClock
import com.connect.mobile.sos.FakeSosController
import com.connect.mobile.sos.SosDefaults
import com.connect.mobile.sos.SosEvent
import com.connect.mobile.sos.SosState
import com.connect.mobile.sos.TriggerSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * OSP-92 (#7): SOS ViewModel'in düğmeleri doğru olaylara çevirdiği ve durumu aynen yansıttığı (FakeSosController ile).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SosViewModelTest {
    private val wallNow = 1_764_400_000_000L

    private fun TestScope.fixture(): Pair<FakeSosController, SosViewModel> {
        val clock = SchedulerMonotonicClock(testScheduler)
        val controller = FakeSosController(
            scope = backgroundScope,
            monotonicClock = clock,
            wallClock = { wallNow },
            random = Random(7),
        )
        return controller to SosViewModel(controller = controller, monotonicClock = clock, wallClock = { wallNow })
    }

    @Test fun manualSosActivatesFromOffEvenWithoutStandby() = runTest {
        val (_, vm) = fixture()
        assertEquals(SosState.Off, vm.state.value)
        vm.manualSos()
        assertTrue(vm.state.value is SosState.SosActive)
    }

    @Test fun imOkDuringCountdownReturnsToStandby() = runTest {
        val (controller, vm) = fixture()
        controller.send(SosEvent.StartStandby)
        controller.send(SosEvent.Trigger(TriggerSource.SHAKE))
        assertTrue(vm.state.value is SosState.Countdown)
        vm.imOk()
        assertEquals(SosState.Standby, vm.state.value)
    }

    @Test fun needHelpDuringCountdownActivates() = runTest {
        val (controller, vm) = fixture()
        controller.send(SosEvent.StartStandby)
        controller.send(SosEvent.Trigger(TriggerSource.NOTIFICATION))
        vm.needHelp()
        assertTrue(vm.state.value is SosState.SosActive)
    }

    @Test fun stopSosFromActiveReturnsOffWhenStandbyWasNotEnabled() = runTest {
        val (_, vm) = fixture()
        vm.manualSos()
        vm.stopSos()
        assertEquals(SosState.Off, vm.state.value)
    }

    @Test fun stopSosFromActiveReturnsStandbyWhenStandbyWasEnabled() = runTest {
        val (controller, vm) = fixture()
        controller.send(SosEvent.StartStandby)
        vm.manualSos()
        vm.stopSos()
        assertEquals(SosState.Standby, vm.state.value)
    }

    @Test fun countdownRemainingFollowsTheMonotonicClock() = runTest {
        val (controller, vm) = fixture()
        controller.send(SosEvent.StartStandby)
        controller.send(SosEvent.Trigger(TriggerSource.SHAKE))
        val countdown = vm.state.value as SosState.Countdown

        assertEquals(
            SosDefaults.COUNTDOWN_DEFAULT_MS,
            countdownRemainingMs(countdown.deadlineElapsedMs, vm.elapsedRealtimeNow()),
        )
        advanceTimeBy(10_000L)
        assertEquals(
            SosDefaults.COUNTDOWN_DEFAULT_MS - 10_000L,
            countdownRemainingMs(countdown.deadlineElapsedMs, vm.elapsedRealtimeNow()),
        )
    }

    @Test fun activeElapsedUsesTheStoredStartTime() = runTest {
        val (_, vm) = fixture()
        vm.manualSos()
        val active = vm.state.value as SosState.SosActive
        assertEquals(wallNow, active.startedAtEpochMs)
        assertEquals(0L, elapsedSinceMs(active.startedAtEpochMs, vm.wallNow()))
    }
}
