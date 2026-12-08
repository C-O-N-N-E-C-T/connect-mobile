package com.connect.mobile.victim.profile

import com.connect.mobile.protocol.BloodType
import com.connect.mobile.sos.SosController
import com.connect.mobile.sos.SosEvent
import com.connect.mobile.sos.SosState
import java.io.IOException
import java.security.GeneralSecurityException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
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

/** OSP-91: profil ViewModel'i. Depo ve SOS kontrolcüsü bellek içi sahtelerle test edilir. */
@OptIn(ExperimentalCoroutinesApi::class)
class VictimProfileViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private class FakeProfileStore(var stored: VictimProfile? = null) : VictimProfileStore {
        override suspend fun read(): VictimProfile? = stored
        override suspend fun write(profile: VictimProfile) {
            stored = profile
        }
        override suspend fun clear() {
            stored = null
        }
    }

    private class RecordingSos(initial: SosState = SosState.Off) : SosController {
        private val _state = MutableStateFlow(initial)
        override val state: StateFlow<SosState> = _state
        val events = mutableListOf<SosEvent>()
        override fun send(event: SosEvent) {
            events += event
        }
        fun set(state: SosState) {
            _state.value = state
        }
    }

    private val active = SosState.SosActive(sessionId = 3, seq = 0, startedAtEpochMs = 0)

    @Test fun defaultsAreLoadedWhenNothingStored() = runTest(dispatcher) {
        val vm = VictimProfileViewModel(FakeProfileStore(), RecordingSos())
        advanceUntilIdle()
        assertEquals(VictimProfile.DEFAULT, vm.profile.value)
        assertFalse(vm.profile.value.share.anyEnabled)
    }

    @Test fun consentStartsOffAndChangesArePersisted() = runTest(dispatcher) {
        val store = FakeProfileStore()
        val vm = VictimProfileViewModel(store, RecordingSos())
        advanceUntilIdle()
        vm.setShare(ShareField.BLOOD_TYPE, true)
        vm.setBloodType(BloodType.A_POS)
        advanceUntilIdle()
        assertTrue(vm.profile.value.share.bloodType)
        assertEquals(BloodType.A_POS, store.stored?.bloodType)
    }

    @Test fun invalidHeadcountIsRejected() = runTest(dispatcher) {
        val vm = VictimProfileViewModel(FakeProfileStore(), RecordingSos())
        advanceUntilIdle()
        vm.setHeadcount(0)
        vm.setHeadcount(256)
        assertEquals(1, vm.profile.value.headcount)
        vm.setHeadcount(12)
        assertEquals(12, vm.profile.value.headcount)
    }

    @Test fun changesDuringActiveSosNotifyControllerWithProfileChanged() = runTest(dispatcher) {
        val sos = RecordingSos(active)
        val vm = VictimProfileViewModel(FakeProfileStore(), sos)
        advanceUntilIdle()
        vm.setShare(ShareField.GENDER, true)
        runCurrent()
        assertEquals(listOf<SosEvent>(SosEvent.ProfileChanged), sos.events)
    }

    @Test fun changesWhenNoSosDoNotNotifyController() = runTest(dispatcher) {
        val sos = RecordingSos(SosState.Off)
        val vm = VictimProfileViewModel(FakeProfileStore(), sos)
        advanceUntilIdle()
        vm.setShare(ShareField.GENDER, true)
        runCurrent()
        assertTrue(sos.events.isEmpty())
    }

    /**
     * OSP-88 yayıncısı her yeni seq için profili o anda depodan okur. Bu yüzden ProfileChanged, depoya yazma
     * bittikten SONRA gönderilmeli; aksi halde yeni paket eski (ör. geri çekilmiş) veriyle donar.
     */
    @Test fun profileChangedIsSentOnlyAfterTheWriteCompletes() = runTest(dispatcher) {
        // Kişi sayısı 2: silme (→ 1 kişi) yayın içeriğini değiştirir, bu yüzden bildirim üretir.
        val store = FakeProfileStore(
            VictimProfile(headcount = 2, bloodType = BloodType.A_POS, share = ShareSettings(bloodType = true)),
        )
        val storedAtNotify = mutableListOf<VictimProfile?>()
        val sos = object : SosController {
            override val state: StateFlow<SosState> = MutableStateFlow(active)
            override fun send(event: SosEvent) {
                storedAtNotify += store.stored
            }
        }
        val vm = VictimProfileViewModel(store, sos)
        advanceUntilIdle()

        vm.withdrawConsents()
        advanceUntilIdle()
        vm.deleteProfile()
        advanceUntilIdle()

        assertEquals(2, storedAtNotify.size)
        assertFalse("geri çekme bildirimi geldiğinde rıza depoda kapalı olmalı", storedAtNotify[0]!!.share.anyEnabled)
        assertNull("silme bildirimi geldiğinde depo boş olmalı", storedAtNotify[1])
    }

    @Test fun withdrawConsentsClearsValuesStoresAndNotifiesDuringSos() = runTest(dispatcher) {
        val store = FakeProfileStore()
        val sos = RecordingSos(active)
        val vm = VictimProfileViewModel(store, sos)
        advanceUntilIdle()
        vm.setShare(ShareField.BLOOD_TYPE, true)
        vm.setBloodType(BloodType.O_POS)
        advanceUntilIdle()
        vm.withdrawConsents()
        advanceUntilIdle()
        assertFalse(vm.profile.value.share.anyEnabled)
        assertNull(vm.profile.value.bloodType)
        assertNull(store.stored?.bloodType)
        assertFalse(store.stored!!.share.anyEnabled)
        assertTrue(sos.events.last() == SosEvent.ProfileChanged)
    }

    /** Acil durum kişisi yayına girmez: SOS sırasında yazmak seq artırmamalı (gereksiz paket güncellemesi). */
    @Test fun emergencyContactEditsDuringSosDoNotNotify() = runTest(dispatcher) {
        val sos = RecordingSos(active)
        val store = FakeProfileStore()
        val vm = VictimProfileViewModel(store, sos)
        advanceUntilIdle()

        vm.setEmergencyContact("A")
        vm.setEmergencyContact("Ay")
        vm.setEmergencyContact("Ayse")
        advanceUntilIdle()

        assertTrue(sos.events.isEmpty())
        assertEquals("Ayse", store.stored?.emergencyContact)
    }

    /** Profil diskten okunmadan gelen dokunuş, kayıtlı profili boş profille ezmemeli. */
    @Test fun editsBeforeTheStoredProfileIsLoadedAreIgnored() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        val saved = VictimProfile(headcount = 6, bloodType = BloodType.B_POS, share = ShareSettings(bloodType = true))
        var writes = 0
        var stored: VictimProfile? = saved
        val store = object : VictimProfileStore {
            override suspend fun read(): VictimProfile? {
                gate.await()
                return stored
            }
            override suspend fun write(profile: VictimProfile) {
                writes++
                stored = profile
            }
            override suspend fun clear() {
                writes++
                stored = null
            }
        }
        val vm = VictimProfileViewModel(store, RecordingSos())
        runCurrent()

        vm.setHeadcount(2)
        vm.deleteProfile()
        runCurrent()
        assertEquals(0, writes)

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(saved, vm.profile.value)
        assertEquals(saved, stored)
    }

    /** Şifreleme anahtarı ya da disk hatası uygulamayı çökertmez; hata durumu açılır, bildirim gitmez. */
    @Test fun writeFailureDoesNotCrashAndDoesNotNotify() = runTest(dispatcher) {
        val sos = RecordingSos(active)
        val store = object : VictimProfileStore {
            override suspend fun read(): VictimProfile? = null
            override suspend fun write(profile: VictimProfile) = throw GeneralSecurityException("keystore busy")
            override suspend fun clear() = throw IOException("disk")
        }
        val vm = VictimProfileViewModel(store, sos)
        advanceUntilIdle()

        vm.setShare(ShareField.BLOOD_TYPE, true)
        advanceUntilIdle()

        assertTrue(vm.storageError.value)
        assertTrue(sos.events.isEmpty())
    }

    /** Okunamayan kayıt üzerine yazılmaz: düzenleme, geri çekme ve silme hiçbir şey yazmaz. */
    @Test fun readFailureBlocksEditsSoTheRecordIsNotOverwritten() = runTest(dispatcher) {
        var writes = 0
        val store = object : VictimProfileStore {
            override suspend fun read(): VictimProfile? = throw GeneralSecurityException("key invalidated")
            override suspend fun write(profile: VictimProfile) {
                writes++
            }
            override suspend fun clear() {
                writes++
            }
        }
        val vm = VictimProfileViewModel(store, RecordingSos())
        advanceUntilIdle()
        assertTrue(vm.storageError.value)
        assertFalse(vm.loaded.value)

        vm.setHeadcount(4)
        vm.withdrawConsents()
        vm.deleteProfile()
        advanceUntilIdle()
        assertEquals(0, writes)
    }

    @Test fun deleteProfileClearsStoreAndResetsToDefaults() = runTest(dispatcher) {
        val store = FakeProfileStore(VictimProfile(headcount = 7, bloodType = BloodType.AB_NEG))
        val vm = VictimProfileViewModel(store, RecordingSos())
        advanceUntilIdle()
        vm.deleteProfile()
        advanceUntilIdle()
        assertEquals(VictimProfile.DEFAULT, vm.profile.value)
        assertNull(store.stored)
    }
}
