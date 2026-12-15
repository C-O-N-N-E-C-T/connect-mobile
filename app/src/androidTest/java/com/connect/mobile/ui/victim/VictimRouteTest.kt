package com.connect.mobile.ui.victim

import android.os.SystemClock
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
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
import com.connect.mobile.ui.victim.profile.PROFILE_PAGER_TAG
import com.connect.mobile.ui.victim.relay.RelayRig
import com.connect.mobile.victim.profile.VictimProfile
import com.connect.mobile.victim.profile.VictimProfileStore
import com.connect.mobile.victim.profile.VictimProfileViewModel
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

    /** OSP-104: aktarıcı penceresi sahte denetleyici ve bellek içi depoyla (diske dokunmaz). */
    private val relay by lazy { RelayRig() }

    /** Profil deposu bellek içi; ekran testi diske dokunmaz. */
    private val profileStore = object : VictimProfileStore {
        override suspend fun read(): VictimProfile? = null
        override suspend fun write(profile: VictimProfile) = Unit
        override suspend fun clear() = Unit
    }

    private fun openChecklistInStandby() {
        controller.send(SosEvent.StartStandby)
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
            )
        }
        composeTestRule.onNodeWithText(text(R.string.readiness_open_checklist)).performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(text(R.string.readiness_intro)).assertExists()
    }

    /** OSP-91 S5 (FR-V-03): Çök-Kapan-Tutun rehberi kurulumda, yani hazırlık kontrol listesinde de görünür. */
    @Test fun survivalGuidanceIsShownInTheReadinessChecklist() {
        openChecklistInStandby()

        composeTestRule.onNodeWithText(text(R.string.profile_survival_title)).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(text(R.string.profile_survival_drop)).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(text(R.string.profile_survival_hold_desc)).performScrollTo().assertIsDisplayed()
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

    /** OSP-91: aktif SOS sırasında profil ve rıza penceresi açılabilir (rıza geri çekme erişilebilir kalır). */
    @Test fun profileOpensOverActiveSosAndCountdownClosesIt() {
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
            )
        }
        composeTestRule.runOnIdle { controller.send(SosEvent.ManualSos) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(text(R.string.sos_active_title)).assertIsDisplayed()

        // Aktif SOS ekranındaki profil girişi penceresi açar; SOS ekranı arkada kalmaya devam eder.
        composeTestRule.onNodeWithText(text(R.string.profile_open)).performClick()
        composeTestRule.waitForIdle()
        // Başlık ile açma düğmesi aynı metni taşır; profil penceresinin ilk sayfasındaki giriş metni ayırt edici.
        composeTestRule.onNodeWithText(text(R.string.profile_intro)).assertExists()
        // Pencere açıkken arkadaki SOS ekranı erişilemez: "SOS'u durdur" ekran okuyucu ağacında yok.
        composeTestRule.onNodeWithText(text(R.string.sos_active_stop_button)).assertDoesNotExist()

        // Geri sayım başlarsa profil kapanır; "İyi misiniz?" ekranı en önde kalır.
        composeTestRule.runOnIdle {
            controller.forceState(SosState.Countdown(TriggerSource.SHAKE, SystemClock.elapsedRealtime() + 45_000L))
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(text(R.string.profile_title)).assertDoesNotExist()
        composeTestRule.onNodeWithText(text(R.string.sos_prompt_title)).assertIsDisplayed()
    }

    /** OSP-91: aktif SOS sırasında rıza geri çekme onayı açılır, iptal edilince profil açık kalır. */
    @Test fun withdrawConfirmationWorksDuringActiveSos() {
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
            )
        }
        composeTestRule.runOnIdle { controller.send(SosEvent.ManualSos) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(text(R.string.profile_open)).performClick()
        composeTestRule.waitForIdle()

        // Rıza sayfasına git (üçüncü sayfa) ve geri çekme onayını aç.
        repeat(2) {
            composeTestRule.onNodeWithTag(PROFILE_PAGER_TAG).performTouchInput { swipeLeft() }
            composeTestRule.waitForIdle()
        }
        composeTestRule.onNodeWithText(text(R.string.profile_withdraw)).performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(text(R.string.profile_confirm_withdraw)).assertExists()

        composeTestRule.onNodeWithText(text(R.string.profile_cancel)).performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(text(R.string.profile_confirm_withdraw)).assertDoesNotExist()
        // SOS hâlâ aktif: profil penceresi açık kalır, SOS ekranı arkada durur.
        composeTestRule.onNodeWithText(text(R.string.profile_withdraw)).assertExists()
    }

    @Test fun activeSosReplacesTheChecklist() {
        openChecklistInStandby()

        composeTestRule.runOnIdle { controller.send(SosEvent.ManualSos) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(text(R.string.sos_active_title)).assertIsDisplayed()
        composeTestRule.onNodeWithText(text(R.string.readiness_intro)).assertDoesNotExist()
        composeTestRule.onNodeWithText(text(R.string.readiness_open_checklist)).assertDoesNotExist()
    }

    /** VictimRoute'u Off durumunda kurar (aktarıcı testleri). */
    private fun setRoute() {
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
            )
        }
        composeTestRule.waitForIdle()
    }

    /** T-5.14 (AC-S6-5.8, K4): aktarıcı kutusu Off ve Standby'de var. */
    @Test fun relayTileIsShownInOffAndStandby() {
        setRoute()
        composeTestRule.onNodeWithText(text(R.string.relay_home_tile)).performScrollTo().assertIsDisplayed()

        composeTestRule.runOnIdle { controller.send(SosEvent.StartStandby) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(text(R.string.relay_home_tile)).performScrollTo().assertIsDisplayed()
    }

    /** T-5.14 (AC-S6-5.8, K4): geri sayımda ve aktif SOS'ta aktarıcı kutusu yok. */
    @Test fun relayTileIsHiddenInCountdownAndActiveSos() {
        setRoute()
        composeTestRule.runOnIdle {
            controller.forceState(SosState.Countdown(TriggerSource.SHAKE, SystemClock.elapsedRealtime() + 45_000L))
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(text(R.string.sos_prompt_title)).assertIsDisplayed()
        composeTestRule.onNodeWithText(text(R.string.relay_home_tile)).assertDoesNotExist()

        composeTestRule.runOnIdle { controller.send(SosEvent.NeedHelp) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(text(R.string.sos_active_title)).assertIsDisplayed()
        composeTestRule.onNodeWithText(text(R.string.relay_home_tile)).assertDoesNotExist()
    }

    /** T-5.14 (AC-S6-5.8, K4): aktarıcı penceresi açıkken geri sayım başlarsa pencere kapanır. */
    @Test fun countdownClosesAnOpenRelaySheet() {
        setRoute()
        composeTestRule.onNodeWithText(text(R.string.relay_home_tile)).performScrollTo().performClick()
        composeTestRule.waitForIdle()
        // Onay sayfasının giriş metni pencereye özgü (başlık, kutunun etiketiyle aynı).
        composeTestRule.onNodeWithText(text(R.string.relay_intro)).assertExists()

        composeTestRule.runOnIdle {
            controller.forceState(SosState.Countdown(TriggerSource.SHAKE, SystemClock.elapsedRealtime() + 45_000L))
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(text(R.string.relay_intro)).assertDoesNotExist()
        composeTestRule.onNodeWithText(text(R.string.sos_prompt_title)).assertIsDisplayed()

        // "İyiyim" ile ana ekrana dönülür; pencere kendiliğinden yeniden açılmaz.
        composeTestRule.onNodeWithText(text(R.string.sos_prompt_im_ok)).performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(text(R.string.relay_intro)).assertDoesNotExist()
        composeTestRule.onNodeWithText(text(R.string.relay_home_tile)).assertExists()
    }
}
