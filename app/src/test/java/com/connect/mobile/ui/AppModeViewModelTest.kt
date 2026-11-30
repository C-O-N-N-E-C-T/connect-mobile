package com.connect.mobile.ui

import com.connect.mobile.mode.AppMode
import com.connect.mobile.sos.SosState
import com.connect.mobile.sos.TriggerSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** OSP-108: mod seçimi kuralları. Mod kalıcı değildir; SOS aktifken Afetzede'ye zorlanır. */
@OptIn(ExperimentalCoroutinesApi::class)
class AppModeViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val sos = MutableStateFlow<SosState>(SosState.Off)

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.newVm(): AppModeViewModel {
        val vm = AppModeViewModel(sos)
        runCurrent()
        return vm
    }

    @Test fun launchAlwaysShowsTheChooserWhenNoSos() = runTest(dispatcher) {
        assertEquals(RootUiState.ChooseMode, newVm().state.value)
    }

    @Test fun activeSosAtLaunchForcesVictimMode() = runTest(dispatcher) {
        sos.value = SosState.SosActive(sessionId = 7, seq = 0, startedAtEpochMs = 0)
        assertEquals(RootUiState.InMode(AppMode.VICTIM), newVm().state.value)
    }

    @Test fun selectingAModeEntersIt() = runTest(dispatcher) {
        val vm = newVm()
        vm.selectMode(AppMode.RESCUER)
        assertEquals(RootUiState.InMode(AppMode.RESCUER), vm.state.value)
    }

    @Test fun selectingOutsideTheChooserIsIgnored() = runTest(dispatcher) {
        val vm = newVm()
        vm.selectMode(AppMode.RESCUER)
        vm.selectMode(AppMode.VICTIM)
        assertEquals(RootUiState.InMode(AppMode.RESCUER), vm.state.value)
    }

    @Test fun victimCanLeaveOnlyWhenSosIsOff() = runTest(dispatcher) {
        val vm = newVm()
        vm.selectMode(AppMode.VICTIM)
        for (blocking in listOf(
            SosState.Standby,
            SosState.Countdown(TriggerSource.SHAKE, 1_000),
            SosState.SosActive(sessionId = 1, seq = 0, startedAtEpochMs = 0),
        )) {
            sos.value = blocking
            runCurrent()
            assertFalse(vm.changeMode())
            assertEquals(RootUiState.InMode(AppMode.VICTIM), vm.state.value)
        }
        sos.value = SosState.Off
        runCurrent()
        assertTrue(vm.changeMode())
        assertEquals(RootUiState.ChooseMode, vm.state.value)
    }

    @Test fun rescuerCanReturnToChooser() = runTest(dispatcher) {
        val vm = newVm()
        vm.selectMode(AppMode.RESCUER)
        assertTrue(vm.changeMode())
        assertEquals(RootUiState.ChooseMode, vm.state.value)
        assertFalse(vm.changeMode()) // seçim ekranındayken etkisiz
    }

    @Test fun sosStartingOnChooserSwitchesToVictim() = runTest(dispatcher) {
        val vm = newVm()
        sos.value = SosState.SosActive(sessionId = 9, seq = 0, startedAtEpochMs = 0)
        runCurrent()
        assertEquals(RootUiState.InMode(AppMode.VICTIM), vm.state.value)
    }

    @Test fun sosRestoredWhileInRescuerModeSwitchesToVictim() = runTest(dispatcher) {
        // #4 servisi durumu asenkron geri yüklerse aktif SOS gizli kalmamalı.
        val vm = newVm()
        vm.selectMode(AppMode.RESCUER)
        sos.value = SosState.SosActive(sessionId = 5, seq = 3, startedAtEpochMs = 0)
        runCurrent()
        assertEquals(RootUiState.InMode(AppMode.VICTIM), vm.state.value)
    }
}
