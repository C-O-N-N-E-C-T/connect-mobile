package com.connect.mobile.ui

import com.connect.mobile.mode.AppMode
import com.connect.mobile.mode.AppModeStore
import com.connect.mobile.sos.SosState
import com.connect.mobile.sos.TriggerSource
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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
import java.io.IOException

/** OSP-84 (#1): mod seçimi kuralları (kalıcılık, SOS'ta Afetzede'ye zorlama, hata toleransı). */
@OptIn(ExperimentalCoroutinesApi::class)
class AppModeViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val sos = MutableStateFlow<SosState>(SosState.Off)

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    /** Bellek içi depo; okuma/yazma hatası ve geciken okuma taklit edilebilir. */
    private class FakeStore(var stored: AppMode? = null) : AppModeStore {
        var failRead = false
        var failWrite = false
        var readGate: CompletableDeferred<Unit>? = null
        var writeGate: CompletableDeferred<Unit>? = null
        val writes = mutableListOf<AppMode?>()

        /** Başarılı ya da başarısız tüm yazma/silme denemeleri. */
        var writeAttempts = 0

        override suspend fun read(): AppMode? {
            readGate?.await()
            if (failRead) throw IOException("okunamadı")
            return stored
        }

        override suspend fun write(mode: AppMode) {
            writeAttempts++
            writeGate?.await()
            if (failWrite) throw IOException("yazılamadı")
            stored = mode
            writes += mode
        }

        override suspend fun clear() {
            writeAttempts++
            writeGate?.await()
            if (failWrite) throw IOException("yazılamadı")
            stored = null
            writes += null
        }
    }

    private fun TestScope.newVm(store: AppModeStore): AppModeViewModel {
        val vm = AppModeViewModel(store, sos)
        runCurrent()
        return vm
    }

    @Test fun noStoredModeShowsChooser() = runTest(dispatcher) {
        assertEquals(RootUiState.ChooseMode, newVm(FakeStore()).state.value)
    }

    @Test fun loadingUntilStoreAnswers() = runTest(dispatcher) {
        val store = FakeStore(AppMode.RESCUER).apply { readGate = CompletableDeferred() }
        val vm = newVm(store)
        assertEquals(RootUiState.Loading, vm.state.value)
        vm.selectMode(AppMode.VICTIM) // Loading'de seçim yok sayılır
        store.readGate!!.complete(Unit)
        runCurrent()
        // OSP-102: açılışta kayıtlı mod kullanılmaz, mod seçimi gösterilir.
        assertEquals(RootUiState.ChooseMode, vm.state.value)
    }

    // OSP-102: açılışta kayıtlı mod otomatik açılmaz; uygulama mod seçimiyle başlar.
    @Test fun storedModeDoesNotSkipTheChooserAtLaunch() = runTest(dispatcher) {
        assertEquals(RootUiState.ChooseMode, newVm(FakeStore(AppMode.RESCUER)).state.value)
        assertEquals(RootUiState.ChooseMode, newVm(FakeStore(AppMode.VICTIM)).state.value)
    }

    @Test fun selectingPersistsTheMode() = runTest(dispatcher) {
        val store = FakeStore()
        val vm = newVm(store)
        vm.selectMode(AppMode.RESCUER)
        assertEquals(RootUiState.InMode(AppMode.RESCUER), vm.state.value)
        advanceUntilIdle()
        assertEquals(AppMode.RESCUER, store.stored)
        vm.selectMode(AppMode.VICTIM) // modu değiştirmeden ikinci seçim yok sayılır
        assertEquals(RootUiState.InMode(AppMode.RESCUER), vm.state.value)
    }

    @Test fun activeSosAtLaunchForcesVictimMode() = runTest(dispatcher) {
        sos.value = SosState.SosActive(sessionId = 7, seq = 0, startedAtEpochMs = 0)
        val store = FakeStore(AppMode.RESCUER)
        val vm = newVm(store)
        assertEquals(RootUiState.InMode(AppMode.VICTIM), vm.state.value)
        advanceUntilIdle()
        assertEquals(AppMode.VICTIM, store.stored)
    }

    @Test fun readFailureFallsBackToChooserAndVictimStaysReachable() = runTest(dispatcher) {
        val vm = newVm(FakeStore(AppMode.RESCUER).apply { failRead = true })
        assertEquals(RootUiState.ChooseMode, vm.state.value)
        vm.selectMode(AppMode.VICTIM)
        assertEquals(RootUiState.InMode(AppMode.VICTIM), vm.state.value)
    }

    @Test fun readFailureWithActiveSosStillShowsVictim() = runTest(dispatcher) {
        sos.value = SosState.Standby
        val vm = newVm(FakeStore().apply { failRead = true })
        assertEquals(RootUiState.InMode(AppMode.VICTIM), vm.state.value)
    }

    @Test fun writeFailureStillSwitchesInMemory() = runTest(dispatcher) {
        val store = FakeStore().apply { failWrite = true }
        val vm = newVm(store)
        vm.selectMode(AppMode.VICTIM)
        advanceUntilIdle()
        // Yazma denendi ve başarısız oldu: kalıcı değer yok, ama geçiş bellekte yapıldı.
        assertEquals(1, store.writeAttempts)
        assertNull(store.stored)
        assertTrue(store.writes.isEmpty())
        assertEquals(RootUiState.InMode(AppMode.VICTIM), vm.state.value)
    }

    @Test fun clearFailureStillReturnsToChooserInMemory() = runTest(dispatcher) {
        val store = FakeStore()
        val vm = newVm(store)
        runCurrent()
        vm.selectMode(AppMode.RESCUER) // seçim yazılır (1. yazma)
        advanceUntilIdle()
        store.failWrite = true
        assertTrue(vm.changeMode())
        advanceUntilIdle()
        // Silme denendi ama başarısız: eski kayıt diskte kalır, ekran yine seçim ekranına döner.
        assertEquals(2, store.writeAttempts)
        assertEquals(AppMode.RESCUER, store.stored)
        assertEquals(RootUiState.ChooseMode, vm.state.value)
    }

    @Test fun sosRestoredWhileInRescuerModeSwitchesToVictim() = runTest(dispatcher) {
        // #4 servisi durumu asenkron geri yüklerse: önce Off ile kayıtlı Kurtarıcı modu açılır, ardından
        // SosActive gelir. Aktif SOS gizli kalmamalı.
        val store = FakeStore(AppMode.RESCUER)
        val vm = newVm(store)
        assertEquals(RootUiState.ChooseMode, vm.state.value)
        sos.value = SosState.SosActive(sessionId = 5, seq = 3, startedAtEpochMs = 0)
        runCurrent()
        assertEquals(RootUiState.InMode(AppMode.VICTIM), vm.state.value)
        advanceUntilIdle()
        assertEquals(AppMode.VICTIM, store.stored)
    }

    @Test fun pendingWriteSurvivesViewModelClear() = runTest(dispatcher) {
        val store = FakeStore().apply { writeGate = CompletableDeferred() }
        val owner = ViewModelStore()
        val vm = ViewModelProvider.create(
            owner,
            viewModelFactory { initializer { AppModeViewModel(store, sos) } },
        )[AppModeViewModel::class]
        runCurrent()
        vm.selectMode(AppMode.RESCUER)
        runCurrent() // yazma başladı ve kapıda bekliyor
        assertEquals(1, store.writeAttempts)
        owner.clear() // Activity kapandı: viewModelScope iptal edildi
        store.writeGate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(AppMode.RESCUER, store.stored)
    }

    @Test fun writeQueuedBeforeClearStillRuns() = runTest(dispatcher) {
        val store = FakeStore()
        val owner = ViewModelStore()
        val vm = ViewModelProvider.create(
            owner,
            viewModelFactory { initializer { AppModeViewModel(store, sos) } },
        )[AppModeViewModel::class]
        runCurrent()
        vm.selectMode(AppMode.RESCUER)
        advanceUntilIdle()
        vm.changeMode()
        owner.clear() // yazma işi daha gövdesine girmeden kapsam iptal edildi
        advanceUntilIdle()
        assertNull(store.stored)
        assertEquals(listOf<AppMode?>(AppMode.RESCUER, null), store.writes)
    }

    @Test fun victimCanLeaveOnlyWhenSosIsOff() = runTest(dispatcher) {
        val store = FakeStore(AppMode.VICTIM)
        val vm = newVm(store)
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
        advanceUntilIdle()
        assertNull(store.stored) // kayıt silindi: sonraki açılış seçim ekranıyla başlar
    }

    @Test fun rescuerCanReturnToChooser() = runTest(dispatcher) {
        val store = FakeStore()
        val vm = newVm(store)
        runCurrent()
        vm.selectMode(AppMode.RESCUER)
        advanceUntilIdle()
        assertTrue(vm.changeMode())
        assertEquals(RootUiState.ChooseMode, vm.state.value)
        assertFalse(vm.changeMode()) // seçim ekranındayken etkisiz
        advanceUntilIdle()
        assertNull(store.stored)
    }

    @Test fun sosStartingOnChooserSwitchesToVictim() = runTest(dispatcher) {
        val store = FakeStore()
        val vm = newVm(store)
        sos.value = SosState.SosActive(sessionId = 9, seq = 0, startedAtEpochMs = 0)
        runCurrent()
        assertEquals(RootUiState.InMode(AppMode.VICTIM), vm.state.value)
        advanceUntilIdle()
        assertEquals(AppMode.VICTIM, store.stored)
    }

    @Test fun quickSelectThenChangeIsPersistedInOrder() = runTest(dispatcher) {
        val store = FakeStore()
        val vm = newVm(store)
        vm.selectMode(AppMode.RESCUER)
        vm.changeMode()
        vm.selectMode(AppMode.VICTIM)
        advanceUntilIdle()
        assertEquals(listOf(AppMode.RESCUER, null, AppMode.VICTIM), store.writes)
        assertEquals(AppMode.VICTIM, store.stored)
    }
}
