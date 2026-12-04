package com.connect.mobile.ui.rescuer.victims

import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.connect.mobile.R
import com.connect.mobile.data.db.entity.SyncStatus
import com.connect.mobile.data.victims.DiscoveredVictim
import com.connect.mobile.data.victims.FieldNote
import com.connect.mobile.data.victims.VictimRepository
import com.connect.mobile.protocol.ActivityState
import com.connect.mobile.protocol.HealthInfo
import com.connect.mobile.protocol.SosPacket
import com.connect.mobile.rescuer.victims.VictimListRules
import com.connect.mobile.ui.theme.ConnectTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * OSP-93: liste ekranında kartların sırası (son görülme, yeni önce) ve canlı SOS süresi ekranda doğrulanır.
 * Depo bellek içi sahtedir; veritabanına dokunulmaz.
 */
@RunWith(AndroidJUnit4::class)
class VictimListSortTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private class FakeRepo(initial: List<DiscoveredVictim>) : VictimRepository {
        val victims = MutableStateFlow(initial)
        override suspend fun recordCapture(packet: SosPacket, rssi: Int, rawPayload: ByteArray, observedAtMs: Long) = Unit
        override suspend fun addFieldNote(sessionId: Long, text: String): String = "n"
        override suspend fun purgeExpiredRecords(cutoffEpochMs: Long): Int = 0
        override fun observeVictims(): Flow<List<DiscoveredVictim>> = victims
        override fun observeVictim(sessionId: Long): Flow<DiscoveredVictim?> = victims.map { l -> l.firstOrNull { it.sessionId == sessionId } }
        override fun observeFieldNotes(sessionId: Long): Flow<List<FieldNote>> = flowOf(emptyList())
    }

    private fun victim(id: Long, lastSeen: Long, firstSeq: Long, sosMin: Int) = DiscoveredVictim(
        sessionId = id,
        lastSeqNum = 0,
        seqFirstSeenAtMs = firstSeq,
        firstSeenAtMs = firstSeq,
        lastSeenAtMs = lastSeen,
        headcount = 1,
        batteryPct = 50,
        sosDurationMin = sosMin,
        baroPressureHpa = null,
        activityState = ActivityState.INCONCLUSIVE,
        health = HealthInfo(),
        lastRssi = -60,
        lastHopCount = 0,
        syncStatus = SyncStatus.PENDING,
    )

    /** Sabit saat: testler dakika hesabını ve sinyal kaybını kararlı biçimde doğrular. */
    private fun setList(vararg victims: DiscoveredVictim) {
        val vm = VictimListViewModel(FakeRepo(victims.toList()), nowMs = { NOW }, ticks = flowOf(NOW))
        composeTestRule.setContent {
            ConnectTheme {
                val state by vm.state.collectAsStateWithLifecycle()
                VictimListScreen(state = state, onOpen = {}, onBack = {})
            }
        }
        composeTestRule.waitForIdle()
    }

    @Test fun newestLastSeenIsDisplayedAboveOlder() {
        val older = victim(ID_OLDER, lastSeen = NOW - 60_000L, firstSeq = NOW - 60_000L, sosMin = 1)
        val newer = victim(ID_NEWER, lastSeen = NOW - 5_000L, firstSeq = NOW - 5_000L, sosMin = 1)
        setList(older, newer)

        val newerTop = composeTestRule.onNodeWithText(VictimListRules.shortSessionId(ID_NEWER))
            .fetchSemanticsNode().boundsInRoot.top
        val olderTop = composeTestRule.onNodeWithText(VictimListRules.shortSessionId(ID_OLDER))
            .fetchSemanticsNode().boundsInRoot.top
        assertTrue("yeni kart üstte olmalı: $newerTop vs $olderTop", newerTop < olderTop)
    }

    @Test fun liveDurationIsRecordedMinutesPlusElapsedSinceFirstSeen() {
        // Kayıtlı 2 dk + ilk görülmeden beri 3 dk 30 sn = 2 + 3 = 5 dk.
        val v = victim(ID_NEWER, lastSeen = NOW, firstSeq = NOW - 210_000L, sosMin = 2)
        setList(v)

        composeTestRule.onNodeWithText(context.getString(R.string.victims_card_duration, 5)).assertIsDisplayed()
    }

    private companion object {
        const val ID_OLDER = 0x0AAAAAL
        const val ID_NEWER = 0x0BBBBBL
        const val NOW = 1_764_400_000_000L
    }
}
