package com.connect.mobile.ui.rescuer.victims

import com.connect.mobile.data.db.entity.SyncStatus
import com.connect.mobile.data.victims.DiscoveredVictim
import com.connect.mobile.data.victims.FieldNote
import com.connect.mobile.data.victims.VictimRepository
import com.connect.mobile.protocol.ActivityState
import com.connect.mobile.protocol.Allergy
import com.connect.mobile.protocol.HealthInfo
import com.connect.mobile.protocol.SosPacket
import com.connect.mobile.rescuer.victims.VictimListRules
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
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
import org.junit.Test

/** OSP-93: liste ve detay ViewModel'lerinin durumu, hareketli saat, hata/yeniden deneme ve not kaydı. */
@OptIn(ExperimentalCoroutinesApi::class)
class VictimViewModelsTest {

    @After fun tearDown() = Dispatchers.resetMain()

    private class FakeVictimRepository : VictimRepository {
        val victims = MutableStateFlow<List<DiscoveredVictim>>(emptyList())
        val notes = MutableStateFlow<List<FieldNote>>(emptyList())
        val added = mutableListOf<Pair<Long, String>>()
        /** true ise DB okuma akışı hata verir (Keystore/bozuk DB simülasyonu). */
        var failReads = false
        /** true ise not yazma hata verir. */
        var failWrites = false

        override suspend fun recordCapture(packet: SosPacket, rssi: Int, rawPayload: ByteArray, observedAtMs: Long) = Unit

        override suspend fun addFieldNote(sessionId: Long, text: String): String {
            if (failWrites) throw IllegalStateException("disk full")
            added += sessionId to text
            return "note-${added.size}"
        }

        override suspend fun purgeExpiredRecords(cutoffEpochMs: Long): Int = 0

        override fun observeVictims(): Flow<List<DiscoveredVictim>> = flow {
            if (failReads) throw IllegalStateException("db unavailable")
            emitAll(victims)
        }

        override fun observeVictim(sessionId: Long): Flow<DiscoveredVictim?> =
            victims.map { list -> list.firstOrNull { it.sessionId == sessionId } }

        override fun observeFieldNotes(sessionId: Long): Flow<List<FieldNote>> =
            notes.map { list -> list.filter { it.sessionId == sessionId } }
    }

    private fun victim(id: Long, lastSeen: Long, firstSeq: Long = lastSeen, sosMin: Int = 0, health: HealthInfo = HealthInfo()) =
        DiscoveredVictim(
            sessionId = id,
            lastSeqNum = 0,
            seqFirstSeenAtMs = firstSeq,
            firstSeenAtMs = firstSeq,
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
        val vm = VictimListViewModel(FakeVictimRepository(), nowMs = { 0L }, ticks = flowOf(0L))
        backgroundScope.launch { vm.state.collect {} }
        runCurrent()
        assertTrue(vm.state.value.loaded)
        assertFalse(vm.state.value.error)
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

    @Test fun movingTickIncreasesDurationAndSwitchesSignalLostOn() = runTest {
        setUpMain()
        val repo = FakeVictimRepository()
        val start = 1_000_000L
        // Kayıtlı süre 0, ilk görülme = start, son paket = start: başlangıçta sinyal var.
        repo.victims.value = listOf(victim(7, lastSeen = start, firstSeq = start, sosMin = 0))
        val ticks = MutableStateFlow(start)
        val vm = VictimListViewModel(repo, nowMs = { start }, ticks = ticks)
        backgroundScope.launch { vm.state.collect {} }
        runCurrent()
        assertEquals(0L, vm.state.value.items.single().liveDurationMin)
        assertFalse(vm.state.value.items.single().signalLost)

        // 3 dakika sonra: süre artar, sinyal hâlâ var.
        ticks.value = start + 3 * 60_000L
        runCurrent()
        assertEquals(3L, vm.state.value.items.single().liveDurationMin)
        assertFalse(vm.state.value.items.single().signalLost)

        // 5 dakika paket yoksa: sinyal kaybı açılır.
        ticks.value = start + VictimListRules.SIGNAL_LOST_MS
        runCurrent()
        assertTrue(vm.state.value.items.single().signalLost)
    }

    @Test fun readFailureSetsErrorStateAndRetryRecovers() = runTest {
        setUpMain()
        val repo = FakeVictimRepository()
        repo.failReads = true
        val vm = VictimListViewModel(repo, nowMs = { 0L }, ticks = flowOf(0L))
        backgroundScope.launch { vm.state.collect {} }
        runCurrent()
        assertTrue(vm.state.value.error)

        repo.failReads = false
        repo.victims.value = listOf(victim(1, lastSeen = 0))
        vm.retry()
        runCurrent()
        assertFalse(vm.state.value.error)
        assertEquals(1, vm.state.value.items.size)
    }

    @Test fun detailIsLoadingThenLoadedWithHealthAndNotes() = runTest {
        setUpMain()
        val repo = FakeVictimRepository()
        val health = HealthInfo(allergies = setOf(Allergy.LATEX))
        repo.victims.value = listOf(victim(7, lastSeen = 0, health = health))
        val vm = VictimDetailViewModel(sessionId = 7L, repository = repo, nowMs = { 0L }, ticks = flowOf(0L))
        backgroundScope.launch { vm.state.collect {} }
        runCurrent()

        val loaded = vm.state.value as VictimDetailUi.Loaded
        assertEquals(health, loaded.health)
    }

    @Test fun detailIsNotFoundWhenVictimIsMissing() = runTest {
        setUpMain()
        val repo = FakeVictimRepository()
        val vm = VictimDetailViewModel(sessionId = 7L, repository = repo, nowMs = { 0L }, ticks = flowOf(0L))
        backgroundScope.launch { vm.state.collect {} }
        runCurrent()
        assertEquals(VictimDetailUi.NotFound, vm.state.value)
    }

    @Test fun validNoteIsPersistedAndDraftIsClearedOnSuccess() = runTest {
        setUpMain()
        val repo = FakeVictimRepository()
        val vm = VictimDetailViewModel(sessionId = 9L, repository = repo, nowMs = { 0L }, ticks = flowOf(0L))
        var saved = false
        assertTrue(vm.addNote("  ekip yolda  ") { saved = true })
        runCurrent()
        assertEquals(listOf(9L to "ekip yolda"), repo.added)
        assertTrue(saved)
        assertFalse(vm.noteSaveFailed.value)
    }

    @Test fun failedNoteWriteKeepsDraftAndReportsError() = runTest {
        setUpMain()
        val repo = FakeVictimRepository()
        repo.failWrites = true
        val vm = VictimDetailViewModel(sessionId = 9L, repository = repo, nowMs = { 0L }, ticks = flowOf(0L))
        var saved = false
        assertTrue(vm.addNote("önemli not") { saved = true })
        runCurrent()
        assertFalse("başarısız yazmada taslak temizlenmemeli", saved)
        assertTrue(vm.noteSaveFailed.value)
    }

    @Test fun doubleTapWhileSavingWritesTheNoteOnlyOnce() = runTest {
        setUpMain()
        val repo = FakeVictimRepository()
        val vm = VictimDetailViewModel(sessionId = 9L, repository = repo, nowMs = { 0L }, ticks = flowOf(0L))
        var savedCount = 0
        assertTrue(vm.addNote("tek not") { savedCount++ })
        // Yazma bitmeden ikinci dokunuş: ikinci kayıt başlatılmamalı.
        assertTrue(vm.addNote("tek not") { savedCount++ })
        runCurrent()
        assertEquals(listOf(9L to "tek not"), repo.added)
        assertEquals(1, savedCount)
        assertFalse(vm.noteSaving.value)
    }

    @Test fun blankOrOversizedNoteIsRejectedAndNothingIsWritten() = runTest {
        setUpMain()
        val repo = FakeVictimRepository()
        val vm = VictimDetailViewModel(sessionId = 9L, repository = repo, nowMs = { 0L }, ticks = flowOf(0L))
        var saved = false
        assertFalse(vm.addNote("   ") { saved = true })
        assertFalse(vm.addNote("a".repeat(VictimListRules.NOTE_MAX_CHARS + 1)) { saved = true })
        runCurrent()
        assertTrue(repo.added.isEmpty())
        assertFalse(saved)
    }

    @Test fun listNeverSortsByMedicalFields() = runTest {
        setUpMain()
        val repo = FakeVictimRepository()
        // Aynı son görülme; tıbbi alan farklı. Sıralama yalnızca oturum kimliğine düşer (K5).
        val withAllergy = victim(5, lastSeen = 50, health = HealthInfo(allergies = setOf(Allergy.NSAID)))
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
