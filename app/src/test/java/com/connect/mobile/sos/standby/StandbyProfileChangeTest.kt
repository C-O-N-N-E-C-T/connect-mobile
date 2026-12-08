package com.connect.mobile.sos.standby

import com.connect.mobile.sos.SosEvent
import com.connect.mobile.sos.SosState
import com.connect.mobile.sos.TriggerSource
import com.connect.mobile.victim.profile.ShareSettings
import com.connect.mobile.victim.profile.VictimProfile
import com.connect.mobile.victim.profile.VictimProfileStore
import com.connect.mobile.victim.profile.VictimProfileViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * OSP-91 ↔ OSP-87: profil değişiklikleri gerçek denetleyiciye ([StandbySosController]) ProfileChanged olarak ulaşır.
 * Aktif SOS'ta seq artar ve kalıcı yazılır; SOS dışında ve geri sayımda durum değişmez. Geri çekme ve silme
 * (ViewModel üzerinden) aynı yolu kullanır. Sanal zaman kullanır; cihaz gerektirmez.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StandbyProfileChangeTest {

    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.step(rig: Rig, e: SosEvent) {
        rig.controller.send(e)
        runCurrent()
    }

    /** Bekleme → manuel SOS: denetleyici doğrudan aktif SOS durumunda (seq = 0). */
    private fun TestScope.activeRig(): Rig {
        val rig = Rig(this)
        step(rig, SosEvent.StartStandby)
        step(rig, SosEvent.ManualSos)
        return rig
    }

    private fun seqOf(rig: Rig): Int = (rig.controller.state.value as SosState.SosActive).seq

    @Test fun profileChangeDuringActiveSosIncrementsSeqAndPersists() = runTest {
        val rig = activeRig()
        assertEquals(0, seqOf(rig))
        step(rig, SosEvent.ProfileChanged)
        assertEquals(1, seqOf(rig))
        step(rig, SosEvent.ProfileChanged)
        assertEquals(2, seqOf(rig))
        assertEquals(2, rig.store.writes.last().seq)
    }

    @Test fun profileChangeOutsideSosIsIgnored() = runTest {
        val rig = Rig(this)
        step(rig, SosEvent.StartStandby)
        val writesBefore = rig.store.writes.size
        step(rig, SosEvent.ProfileChanged)
        assertTrue(rig.controller.state.value is SosState.Standby)
        assertEquals(writesBefore, rig.store.writes.size)
    }

    @Test fun profileChangeDuringCountdownDoesNotChangeTheCountdown() = runTest {
        val rig = Rig(this)
        step(rig, SosEvent.StartStandby)
        step(rig, SosEvent.Trigger(TriggerSource.SHAKE))
        val before = rig.controller.state.value
        step(rig, SosEvent.ProfileChanged)
        assertEquals(before, rig.controller.state.value)
    }

    @Test fun withdrawAndDeleteFromViewModelNotifyTheRealController() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val rig = activeRig()
        val store = FakeProfileStore(VictimProfile(headcount = 3, share = ShareSettings(chronic = true)))
        val vm = VictimProfileViewModel(store = store, sos = rig.controller)
        runCurrent()

        vm.withdrawConsents()
        runCurrent()
        assertEquals(1, seqOf(rig))
        assertFalse(vm.profile.value.share.anyEnabled)
        assertEquals(3, vm.profile.value.headcount)

        vm.deleteProfile()
        runCurrent()
        assertEquals(2, seqOf(rig))
        assertNull(store.stored)
    }

    private class FakeProfileStore(var stored: VictimProfile? = null) : VictimProfileStore {
        override suspend fun read(): VictimProfile? = stored
        override suspend fun write(profile: VictimProfile) {
            stored = profile
        }
        override suspend fun clear() {
            stored = null
        }
    }
}
