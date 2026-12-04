package com.connect.mobile.ui.rescuer.victims

import com.connect.mobile.data.db.entity.SyncStatus
import com.connect.mobile.data.victims.DiscoveredVictim
import com.connect.mobile.data.victims.FieldNote
import com.connect.mobile.data.victims.VictimRepository
import com.connect.mobile.protocol.ActivityState
import com.connect.mobile.protocol.HealthInfo
import com.connect.mobile.protocol.SosPacket
import com.connect.mobile.rescuer.victims.VictimListRules
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** OSP-93: liste ve detay ViewModel'lerinin türetilmiş durumu ve not ekleme. Depo bellek içi sahtedir. */
@OptIn(ExperimentalCoroutinesApi::class)
class VictimViewModelsTest {

    @After fun tearDown() = Dispatchers.resetMain()

    private class FakeVictimRepository : VictimRepository {
        val victims = MutableStateFlow<List<DiscoveredVictim>>(emptyList())
        val notes = MutableStateFlow<List<FieldNote>>(emptyList())
        val added = mutableListOf<Pair<Long, String>>()

        override suspend fun recordCapture(packet: SosPacket, rssi: Int, rawPayload: ByteArray, observedAtMs: Long) = Unit

        override suspend fun addFieldNote(sessionId: Long, text: String): String {
            added += sessionId to text
            return "note-${added.size}"
        }

        override suspend fun purgeExpiredRecords(cutoffEpochMs: Long): Int = 0

        override fun observeVictims(): Flow<List<DiscoveredVictim>> = victims

        override fun observeVictim(sessionId: Long): Flow<DiscoveredVictim?> =
            victims.map { list -> list.firstOrNull { it.sessionId == sessionId } }

        override fun observeFieldNotes(sessionId: Long): Flow<List<FieldNote>> =
            notes.map { list -> list.filter { it.sessionId == sessionId } }
    }

    private fun victim(id: Long, lastSeen: Long, health: HealthInfo = HealthInfo(), sosMin: Int = 0) = DiscoveredVictim(
        sessionId = id,
        lastSeqNum = 0,
        seqFirstSeenAtMs = 0L,
        firstSeenAtMs = 0L,
        lastSeenAtMs = lastSeen,
        headcount = 2,
        batteryPct = 40,
        sosDurationMin = sosMin,
        baroPressureHpa = null,
        activityState = ActivityState.INCONCLUSIVE,
        health = health,
        lastRssi = -70,
        lastHopCount = 0,
        syncStatus = SyncStatus.PENDING,
    )

    private fun TestScope.setUpMain() {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
    }

    @Test fun listBecomesLoadedOnceTheRepositoryEmits() = runTest {
        setUpMain()
        val repo = FakeVictimRepository()
        val vm = VictimListViewModel(repo, nowMs = { 0L }, ticks = flowOf(0L))
        backgroundScope.launch { vm.state.collect {} }
        runCurrent()
        assertTrue(vm.state.value.loaded)
        assertTrue(vm.state.value.items.isEmpty())
    }

    @Test fun listSortsByLastSeenAndComputesCardFields() = runTest {
        setUpMain()
        val repo = FakeVictimRepository()
        repo.victims.value = listOf(victim(1, lastSeen = 100), victim(2, lastSeen = 300))
        val now = 300L + VictimListRules.SIGNAL_LOST_MS
        val vm = VictimListViewModel(repo, nowMs = { now }, ticks = flowOf(now))
        backgroundScope.launch { vm.state.collect {} }
        runCurrent()

        val items = vm.state.value.items
        assertEquals(listOf(2L, 1L), items.map { it.sessionId })
        assertTrue(items.all { it.signalLost })
        assertFalse(items.first().relayed)
    }

    @Test fun relayedAndDirectComeFromHopCount() = runTest {
        setUpMain()
        val repo = FakeVictimRepository()
        repo.victims.value = listOf(victim(1, lastSeen = 0).copy(lastHopCount = 2))
        val vm = VictimListViewModel(repo, nowMs = { 0L }, ticks = flowOf(0L))
        backgroundScope.launch { vm.state.collect {} }
        runCurrent()
        assertTrue(vm.state.value.items.single().relayed)
    }

    @Test fun detailExposesHealthAndNotesAndNullWhenDeleted() = runTest {
        setUpMain()
        val repo = FakeVictimRepository()
        val health = HealthInfo(allergies = setOf(com.connect.mobile.protocol.Allergy.LATEX))
        repo.victims.value = listOf(victim(7, lastSeen = 0, health = health))
        val vm = VictimDetailViewModel(sessionId = 7L, repository = repo, nowMs = { 0L }, ticks = flowOf(0L))
        backgroundScope.launch { vm.state.collect {} }
        runCurrent()

        val detail = vm.state.value
        assertEquals(health, detail?.health)

        repo.victims.value = emptyList()
        runCurrent()
        assertNull(vm.state.value)
    }

    @Test fun validNoteIsPersistedForTheVictim() = runTest {
        setUpMain()
        val repo = FakeVictimRepository()
        val vm = VictimDetailViewModel(sessionId = 9L, repository = repo, nowMs = { 0L }, ticks = flowOf(0L))
        assertTrue(vm.addNote("  ekip yolda  "))
        runCurrent()
        assertEquals(listOf(9L to "ekip yolda"), repo.added)
    }

    @Test fun blankOrOversizedNoteIsRejectedAndNothingIsWritten() = runTest {
        setUpMain()
        val repo = FakeVictimRepository()
        val vm = VictimDetailViewModel(sessionId = 9L, repository = repo, nowMs = { 0L }, ticks = flowOf(0L))
        assertFalse(vm.addNote("   "))
        assertFalse(vm.addNote("a".repeat(VictimListRules.NOTE_MAX_CHARS + 1)))
        runCurrent()
        assertTrue(repo.added.isEmpty())
    }

    @Test fun listNeverSortsByMedicalFields() = runTest {
        setUpMain()
        val repo = FakeVictimRepository()
        // Aynı son görülme; tıbbi alan farklı. Sıralama yalnızca oturum kimliğine düşer (K5).
        val withAllergy = victim(5, lastSeen = 50, health = HealthInfo(allergies = setOf(com.connect.mobile.protocol.Allergy.NSAID)))
        val plain = victim(3, lastSeen = 50)
        repo.victims.value = listOf(withAllergy, plain)
        val vm = VictimListViewModel(repo, nowMs = { 0L }, ticks = flowOf(0L))
        backgroundScope.launch { vm.state.collect {} }
        runCurrent()
        assertEquals(listOf(3L, 5L), vm.state.value.items.map { it.sessionId })
        assertEquals(ActivityState.INCONCLUSIVE, vm.state.value.items.first().activity)
        assertTrue(vm.state.value.items.first().shortId.isNotBlank())
    }
}
