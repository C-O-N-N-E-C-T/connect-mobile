package com.connect.mobile.ui.victim

import android.os.SystemClock
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.connect.mobile.R
import com.connect.mobile.auth.grant.MonotonicClock
import com.connect.mobile.readiness.BluetoothFact
import com.connect.mobile.readiness.DeviceInfo
import com.connect.mobile.readiness.HibernationFact
import com.connect.mobile.readiness.RadioState
import com.connect.mobile.readiness.ReadinessFacts
import com.connect.mobile.readiness.ReadinessPermissions
import com.connect.mobile.readiness.ReadinessProbe
import com.connect.mobile.sos.FakeSosController
import com.connect.mobile.sos.SosEvent
import com.connect.mobile.sos.SosState
import com.connect.mobile.sos.TriggerSource
import com.connect.mobile.ui.readiness.ReadinessViewModel
import com.connect.mobile.ui.sos.SosViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * OSP-86 (#3, inceleme M1): güvenlik kuralı. Hazırlık listesi hiçbir zaman geri sayımın ("İyi misiniz?")
 * ya da aktif SOS'un üstünde kalmaz; "İyiyim"den sonra ana ekran döner, liste değil. Sahte probe ve
 * [FakeSosController] ile (emülatör/cihaz gerektirir). Metinler cihaz dilinden okunur.
 */
@RunWith(AndroidJUnit4::class)
class VictimRouteTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun text(id: Int) = context.getString(id)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val clock = object : MonotonicClock {
        override fun elapsedRealtimeMillis() = SystemClock.elapsedRealtime()
        override fun bootCount() = MonotonicClock.UNKNOWN_BOOT
    }
    private val controller = FakeSosController(scope = scope, monotonicClock = clock, wallClock = System::currentTimeMillis)

    /** Her şeyi hazır gösteren sahte probe (gerçek izin/donanım okunmaz). */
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

    @After fun tearDown() = scope.cancel()

    private fun openChecklistInStandby() {
        controller.send(SosEvent.StartStandby)
        val sosViewModel = SosViewModel(controller = controller, monotonicClock = clock, wallClock = System::currentTimeMillis)
        val readinessViewModel = ReadinessViewModel(probe = probe, sosController = controller)
        composeTestRule.setContent {
            VictimRoute(sosViewModel = sosViewModel, readinessViewModel = readinessViewModel, onChangeMode = {})
        }
        composeTestRule.onNodeWithText(text(R.string.readiness_open_checklist)).performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(text(R.string.readiness_intro)).assertExists()
    }

    @Test fun countdownReplacesTheChecklistAndImOkReturnsHome() {
        openChecklistInStandby()

        composeTestRule.runOnIdle {
            controller.forceState(SosState.Countdown(TriggerSource.SHAKE, SystemClock.elapsedRealtime() + 45_000L))
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(text(R.string.sos_prompt_title)).assertIsDisplayed()
        composeTestRule.onNodeWithText(text(R.string.readiness_intro)).assertDoesNotExist()

        composeTestRule.onNodeWithText(text(R.string.sos_prompt_im_ok)).performClick()
        composeTestRule.waitForIdle()
        // "İyiyim" → Standby ana ekranı ("Nöbeti durdur" görünür); liste geri gelmez.
        composeTestRule.onNodeWithText(text(R.string.readiness_stop_standby)).assertExists()
        composeTestRule.onNodeWithText(text(R.string.readiness_intro)).assertDoesNotExist()
        composeTestRule.onNodeWithText(text(R.string.sos_prompt_title)).assertDoesNotExist()
    }

    @Test fun activeSosReplacesTheChecklist() {
        openChecklistInStandby()

        composeTestRule.runOnIdle { controller.send(SosEvent.ManualSos) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(text(R.string.sos_active_title)).assertIsDisplayed()
        composeTestRule.onNodeWithText(text(R.string.readiness_intro)).assertDoesNotExist()
        composeTestRule.onNodeWithText(text(R.string.readiness_open_checklist)).assertDoesNotExist()
    }
}
