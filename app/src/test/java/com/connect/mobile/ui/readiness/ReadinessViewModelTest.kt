package com.connect.mobile.ui.readiness

import com.connect.mobile.readiness.HibernationFact
import com.connect.mobile.readiness.RadioState
import com.connect.mobile.readiness.ReadinessAction
import com.connect.mobile.readiness.ReadinessFacts
import com.connect.mobile.readiness.ReadinessItemId
import com.connect.mobile.readiness.ReadinessPermissions.ACCESS_FINE_LOCATION
import com.connect.mobile.readiness.ReadinessPermissions.BLUETOOTH_RUNTIME
import com.connect.mobile.readiness.ReadinessPermissions.BLUETOOTH_SCAN
import com.connect.mobile.readiness.ReadinessProbe
import com.connect.mobile.readiness.ReadinessStatus
import com.connect.mobile.readiness.ReadinessTestFacts.radio
import com.connect.mobile.readiness.ReadinessTestFacts.ready
import com.connect.mobile.readiness.ReadinessTestFacts.without
import com.connect.mobile.readiness.SettingsTarget
import com.connect.mobile.sos.SosController
import com.connect.mobile.sos.SosEvent
import com.connect.mobile.sos.SosState
import com.connect.mobile.sos.TriggerSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** OSP-86 (#3): hazırlık ViewModel'i (sahte probe + olay kaydeden sahte SosController). */
@OptIn(ExperimentalCoroutinesApi::class)
class ReadinessViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private class FakeProbe(var facts: ReadinessFacts) : ReadinessProbe {
        var snapshots = 0
        var hibernation = CompletableDeferred<HibernationFact>()
        override fun snapshot(): ReadinessFacts {
            snapshots++
            return facts.copy(hibernation = HibernationFact.NOT_READ)
        }
        override suspend fun unusedAppRestrictions(): HibernationFact = hibernation.await()
    }

    private class RecordingSosController : SosController {
        val events = mutableListOf<SosEvent>()
        override val state = MutableStateFlow<SosState>(SosState.Off)
        override fun send(event: SosEvent) {
            events += event
        }
    }

    private val sos = RecordingSosController()

    private fun vm(probe: FakeProbe) = ReadinessViewModel(probe = probe, sosController = sos)

    private fun ReadinessViewModel.item(id: ReadinessItemId) = state.value.report.item(id)

    @Test fun startIsRefusedWhenBluetoothPermissionIsMissing() = runTest(dispatcher) {
        val vm = vm(FakeProbe(ready(34).without(BLUETOOTH_SCAN)))
        assertFalse(vm.startStandby())
        assertTrue(sos.events.isEmpty())
        assertEquals(setOf(ReadinessItemId.BLUETOOTH_PERMISSIONS), vm.state.value.blockedBy)
        assertFalse(vm.state.value.canStartStandby)
    }

    @Test fun startSendsExactlyOneStartStandbyWhenReady() = runTest(dispatcher) {
        val vm = vm(FakeProbe(ready(34)))
        assertTrue(vm.state.value.canStartStandby)
        assertTrue(vm.startStandby())
        assertEquals(listOf<SosEvent>(SosEvent.StartStandby), sos.events)
        assertNull(vm.state.value.blockedBy)
    }

    @Test fun startUsesAFreshSnapshot() = runTest(dispatcher) {
        val probe = FakeProbe(ready(34))
        val vm = vm(probe)
        probe.facts = probe.facts.radio(RadioState.OFF)
        assertFalse(vm.startStandby())
        assertEquals(setOf(ReadinessItemId.BLUETOOTH_RADIO), vm.state.value.blockedBy)
    }

    @Test fun stopSendsStopStandby() = runTest(dispatcher) {
        sos.state.value = SosState.Standby
        vm(FakeProbe(ready(34))).stopStandby()
        assertEquals(listOf<SosEvent>(SosEvent.StopStandby), sos.events)
    }

    @Test fun stopDoesNothingOutsideStandby() = runTest(dispatcher) {
        val vm = vm(FakeProbe(ready(34)))
        for (state in listOf(
            SosState.Off,
            SosState.Countdown(TriggerSource.SHAKE, 1_000),
            SosState.SosActive(sessionId = 1, seq = 0, startedAtEpochMs = 0),
        )) {
            sos.state.value = state
            vm.stopStandby()
        }
        // Geri sayım aynı karede başladıysa "Nöbeti durdur" onu sessizce iptal etmemeli.
        assertTrue(sos.events.isEmpty())
    }

    @Test fun permanentlyDeniedBluetoothSwitchesToAppDetails() = runTest(dispatcher) {
        val vm = vm(FakeProbe(ready(34).without(*BLUETOOTH_RUNTIME.toTypedArray())))
        assertEquals(ReadinessAction.RequestPermissions(BLUETOOTH_RUNTIME), vm.item(ReadinessItemId.BLUETOOTH_PERMISSIONS).action)
        // Rationale true: yeniden sorulabilir, istek eylemi kalır.
        vm.onPermissionsResult(denied = BLUETOOTH_RUNTIME.toSet(), permanentlyDenied = emptySet())
        assertEquals(ReadinessAction.RequestPermissions(BLUETOOTH_RUNTIME), vm.item(ReadinessItemId.BLUETOOTH_PERMISSIONS).action)
        vm.onPermissionsResult(denied = BLUETOOTH_RUNTIME.toSet(), permanentlyDenied = BLUETOOTH_RUNTIME.toSet())
        assertEquals(
            ReadinessAction.OpenSettings(SettingsTarget.APP_DETAILS),
            vm.item(ReadinessItemId.BLUETOOTH_PERMISSIONS).action,
        )
    }

    @Test fun grantedPermissionLeavesThePermanentlyDeniedSet() = runTest(dispatcher) {
        val probe = FakeProbe(ready(34).without(*BLUETOOTH_RUNTIME.toTypedArray()))
        val vm = vm(probe)
        vm.onPermissionsResult(denied = BLUETOOTH_RUNTIME.toSet(), permanentlyDenied = BLUETOOTH_RUNTIME.toSet())
        // Kullanıcı uygulama ayarlarından verdi, sonra yeniden geri aldı: tekrar diyalogla istenir.
        probe.facts = ready(34)
        vm.refresh()
        probe.facts = ready(34).without(*BLUETOOTH_RUNTIME.toTypedArray())
        vm.refresh()
        assertEquals(ReadinessAction.RequestPermissions(BLUETOOTH_RUNTIME), vm.item(ReadinessItemId.BLUETOOTH_PERMISSIONS).action)
    }

    @Test fun permanentlyDeniedLocationOnApi30SwitchesToAppDetails() = runTest(dispatcher) {
        val vm = vm(FakeProbe(ready(30).without(ACCESS_FINE_LOCATION)))
        assertEquals(ReadinessAction.RequestPermissions(listOf(ACCESS_FINE_LOCATION)), vm.item(ReadinessItemId.LOCATION).action)
        vm.onPermissionsResult(denied = setOf(ACCESS_FINE_LOCATION), permanentlyDenied = setOf(ACCESS_FINE_LOCATION))
        assertEquals(ReadinessAction.OpenSettings(SettingsTarget.APP_DETAILS), vm.item(ReadinessItemId.LOCATION).action)
    }

    @Test fun missingLocationOnApi30DoesNotBlockStart() = runTest(dispatcher) {
        val vm = vm(FakeProbe(ready(30).without(ACCESS_FINE_LOCATION)))
        assertEquals(ReadinessStatus.MISSING, vm.item(ReadinessItemId.LOCATION).status)
        assertTrue(vm.startStandby())
        assertEquals(listOf<SosEvent>(SosEvent.StartStandby), sos.events)
    }

    @Test fun lateHibernationResultUpdatesTheReport() = runTest(dispatcher) {
        val probe = FakeProbe(ready(34))
        val vm = vm(probe)
        vm.refresh()
        runCurrent()
        assertEquals(ReadinessStatus.UNKNOWN, vm.item(ReadinessItemId.APP_HIBERNATION).status)
        probe.hibernation.complete(HibernationFact.API_31)
        runCurrent()
        assertEquals(ReadinessStatus.MISSING, vm.item(ReadinessItemId.APP_HIBERNATION).status)
        // Sonraki yenilemede son değer hemen kullanılır (yeniden okuma beklenmeden).
        probe.hibernation = CompletableDeferred()
        vm.refresh()
        assertEquals(ReadinessStatus.MISSING, vm.item(ReadinessItemId.APP_HIBERNATION).status)
        probe.hibernation.complete(HibernationFact.DISABLED)
        runCurrent()
        assertEquals(ReadinessStatus.READY, vm.item(ReadinessItemId.APP_HIBERNATION).status)
    }

    @Test fun hangingHibernationReadIsAbandonedAfterTheTimeoutAndKeepsTheLastValue() = runTest(dispatcher) {
        val probe = FakeProbe(ready(34))
        val vm = vm(probe)
        vm.refresh()
        probe.hibernation.complete(HibernationFact.API_31)
        runCurrent()
        assertEquals(ReadinessStatus.MISSING, vm.item(ReadinessItemId.APP_HIBERNATION).status)

        val hanging = CompletableDeferred<HibernationFact>()
        probe.hibernation = hanging
        vm.refresh()
        advanceTimeBy(ReadinessViewModel.HIBERNATION_TIMEOUT_MS + 1)
        // Zaman aşımı: son bilinen değer korunur (ERROR/UNKNOWN'a düşmez).
        assertEquals(ReadinessStatus.MISSING, vm.item(ReadinessItemId.APP_HIBERNATION).status)
        // Bırakılan okuma sonradan gelse de raporu değiştirmez.
        hanging.complete(HibernationFact.DISABLED)
        advanceUntilIdle()
        assertEquals(ReadinessStatus.MISSING, vm.item(ReadinessItemId.APP_HIBERNATION).status)
    }

    @Test fun slowHibernationReadJustBeforeTheTimeoutStillCounts() = runTest(dispatcher) {
        val probe = FakeProbe(ready(34))
        val vm = vm(probe)
        vm.refresh()
        advanceTimeBy(ReadinessViewModel.HIBERNATION_TIMEOUT_MS - 1)
        probe.hibernation.complete(HibernationFact.DISABLED)
        runCurrent()
        assertEquals(ReadinessStatus.READY, vm.item(ReadinessItemId.APP_HIBERNATION).status)
    }

    @Test fun refreshReadsTheProbeEveryTime() = runTest(dispatcher) {
        val probe = FakeProbe(ready(34).radio(RadioState.OFF))
        val vm = vm(probe)
        val before = probe.snapshots
        assertEquals(ReadinessStatus.MISSING, vm.item(ReadinessItemId.BLUETOOTH_RADIO).status)
        probe.facts = ready(34)
        vm.refresh()
        vm.refresh()
        assertEquals(before + 2, probe.snapshots)
        assertEquals(ReadinessStatus.READY, vm.item(ReadinessItemId.BLUETOOTH_RADIO).status)
        assertTrue(vm.state.value.canStartStandby)
    }

    @Test fun blockedBannerFollowsFixesAndClears() = runTest(dispatcher) {
        val probe = FakeProbe(ready(34).radio(RadioState.OFF).copy(notificationsEnabled = false))
        val vm = vm(probe)
        assertFalse(vm.startStandby())
        assertEquals(setOf(ReadinessItemId.BLUETOOTH_RADIO, ReadinessItemId.NOTIFICATIONS), vm.state.value.blockedBy)
        probe.facts = probe.facts.radio(RadioState.ON)
        vm.refresh()
        assertEquals(setOf(ReadinessItemId.NOTIFICATIONS), vm.state.value.blockedBy)
        probe.facts = probe.facts.copy(notificationsEnabled = true)
        vm.refresh()
        assertNull(vm.state.value.blockedBy)

        probe.facts = probe.facts.radio(RadioState.OFF)
        assertFalse(vm.startStandby())
        vm.clearBlocked()
        assertNull(vm.state.value.blockedBy)
        vm.refresh()
        assertNull(vm.state.value.blockedBy)
    }
}
