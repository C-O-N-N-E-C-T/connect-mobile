package com.connect.mobile.ui.victim

import android.os.SystemClock
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.connect.mobile.ConnectApplication
import com.connect.mobile.R
import com.connect.mobile.auth.grant.MonotonicClock
import com.connect.mobile.experiment.DebugEntry
import com.connect.mobile.readiness.BluetoothFact
import com.connect.mobile.readiness.DeviceInfo
import com.connect.mobile.readiness.HibernationFact
import com.connect.mobile.readiness.RadioState
import com.connect.mobile.readiness.ReadinessFacts
import com.connect.mobile.readiness.ReadinessPermissions
import com.connect.mobile.readiness.ReadinessProbe
import com.connect.mobile.sos.FakeSosController
import com.connect.mobile.sos.SosState
import com.connect.mobile.sos.TriggerSource
import com.connect.mobile.ui.readiness.ReadinessViewModel
import com.connect.mobile.ui.sos.SosViewModel
import com.connect.mobile.ui.victim.relay.RelayRig
import com.connect.mobile.victim.profile.VictimProfile
import com.connect.mobile.victim.profile.VictimProfileStore
import com.connect.mobile.victim.profile.VictimProfileViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * OSP-108 (S6-9 madde 6): afetzede ana ekranındaki debug kutusu ve penceresi. Liste boşsa (release) kutu yok;
 * doluysa kutu var, dokununca pencere açılır, geri sayım başlarsa kapanır (SOS önceliği). Ayrıca debug
 * derlemesinin gerçek kancalarının "Experiment tools" girişini verdiği denetlenir.
 */
@RunWith(AndroidJUnit4::class)
class VictimRouteDebugEntryTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val clock = object : MonotonicClock {
        override fun elapsedRealtimeMillis() = SystemClock.elapsedRealtime()
        override fun bootCount() = MonotonicClock.UNKNOWN_BOOT
    }
    private val controller = FakeSosController(scope = scope, monotonicClock = clock, wallClock = System::currentTimeMillis)
    private val probe = object : ReadinessProbe {
        override fun snapshot() = ReadinessFacts(
            sdkInt = 34,
            grantedPermissions = ReadinessPermissions.PROBED.toSet(),
            bluetooth = BluetoothFact(
                hasLeFeature = true,
                radio = RadioState.ON,
                advertiserPresent = true,
                multipleAdvertisementSupported = true,
                extendedAdvertisingSupported = true,
            ),
            notificationsEnabled = true,
            sosAlertChannelBlocked = false,
            notificationListenerEnabled = true,
            canUseFullScreenIntent = true,
            ignoringBatteryOptimizations = true,
            hibernation = HibernationFact.NOT_READ,
            device = DeviceInfo("Test", "test", "Device", "14", 34),
        )

        override suspend fun unusedAppRestrictions() = HibernationFact.DISABLED
    }
    private val relay by lazy { RelayRig() }
    private val profileStore = object : VictimProfileStore {
        override suspend fun read(): VictimProfile? = null
        override suspend fun write(profile: VictimProfile) = Unit
        override suspend fun clear() = Unit
    }

    @After fun tearDown() = scope.cancel()

    private val entry = DebugEntry(
        label = { "Test tools" },
        content = { onClose ->
            Text("Debug window body")
            TextButton(onClick = onClose) { Text("Close debug") }
        },
    )

    private fun setRoute(entries: List<DebugEntry>) {
        val sosViewModel = SosViewModel(controller = controller, monotonicClock = clock, wallClock = System::currentTimeMillis)
        val readinessViewModel = ReadinessViewModel(probe = probe, sosController = controller)
        val profileViewModel = VictimProfileViewModel(store = profileStore, sos = controller)
        composeTestRule.setContent {
            VictimRoute(
                sosViewModel = sosViewModel,
                readinessViewModel = readinessViewModel,
                profileViewModel = profileViewModel,
                relayViewModel = relay.viewModel,
                onChangeMode = {},
                debugEntries = entries,
            )
        }
        composeTestRule.waitForIdle()
    }

    /** Release'te debugEntries boş: kutu yok (AC-S6-9.5). */
    @Test fun noEntriesMeansNoDebugTile() {
        setRoute(emptyList())
        composeTestRule.onNodeWithText(context.getString(R.string.relay_home_tile)).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag(DEBUG_ENTRY_TAG_PREFIX + 0).assertDoesNotExist()
    }

    @Test fun entryTileOpensAndClosesItsWindow() {
        setRoute(listOf(entry))
        composeTestRule.onNodeWithTag(DEBUG_ENTRY_TAG_PREFIX + 0).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Test tools").assertIsDisplayed()

        composeTestRule.onNodeWithTag(DEBUG_ENTRY_TAG_PREFIX + 0).performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Debug window body").assertIsDisplayed()

        composeTestRule.onNodeWithText("Close debug").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Debug window body").assertDoesNotExist()
    }

    /** SOS önceliği: pencere açıkken geri sayım başlarsa pencere kapanır, kutu da gizlenir. */
    @Test fun countdownClosesTheDebugWindow() {
        setRoute(listOf(entry))
        composeTestRule.onNodeWithTag(DEBUG_ENTRY_TAG_PREFIX + 0).performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Debug window body").assertExists()

        composeTestRule.runOnIdle {
            controller.forceState(SosState.Countdown(TriggerSource.SHAKE, SystemClock.elapsedRealtime() + 45_000L))
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Debug window body").assertDoesNotExist()
        composeTestRule.onNodeWithText(context.getString(R.string.sos_prompt_title)).assertIsDisplayed()
        composeTestRule.onNodeWithTag(DEBUG_ENTRY_TAG_PREFIX + 0).assertDoesNotExist()
    }

    /** Debug derlemesi (connectedDebugAndroidTest): gerçek kancalar tek "Experiment tools" girişi verir. */
    @Test fun debugBuildProvidesTheExperimentToolsEntry() {
        // AppContainer yaşam döngüsü gözlemcisi eklediği için ana iş parçacığında kurulmalı.
        var size = -1
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            size = (context.applicationContext as ConnectApplication).container.experimentHooks.debugEntries.size
        }
        assertEquals(1, size)
    }
}
