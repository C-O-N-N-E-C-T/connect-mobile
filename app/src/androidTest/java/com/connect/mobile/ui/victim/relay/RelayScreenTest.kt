package com.connect.mobile.ui.victim.relay

import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.connect.mobile.R
import com.connect.mobile.readiness.ReadinessPermissions
import com.connect.mobile.relay.RelayBatteryPolicy
import com.connect.mobile.relay.RelayEvent
import com.connect.mobile.relay.RelaySettings
import com.connect.mobile.relay.RelayState
import com.connect.mobile.relay.SuspendReason
import com.connect.mobile.ui.theme.ConnectTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * OSP-104 (S6-5): aktarıcı onay ve kontrol ekranı. Gerçek ViewModel, [com.connect.mobile.relay.FakeRelayController]
 * ve bellek içi depo ile (emülatör gerekir, diske dokunmaz). Metinler cihaz dilinden okunur.
 */
@RunWith(AndroidJUnit4::class)
class RelayScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)

    private val riskIds = listOf(
        R.string.relay_risk_unencrypted,
        R.string.relay_risk_public,
        R.string.relay_risk_battery,
        R.string.relay_risk_no_guarantee,
        R.string.relay_risk_own_sos,
    )

    private fun riskText(id: Int): String = if (id == R.string.relay_risk_battery) {
        text(id, RelayBatteryPolicy.ENTRY_PCT, RelayBatteryPolicy.SUSPEND_BELOW_PCT)
    } else {
        text(id)
    }

    private fun show(rig: RelayRig, onClose: () -> Unit = {}, wrap: @Composable (@Composable () -> Unit) -> Unit = { it() }) {
        composeTestRule.setContent {
            ConnectTheme {
                wrap { RelayRoute(viewModel = rig.viewModel, onClose = onClose) }
            }
        }
        composeTestRule.waitForIdle()
    }

    /** T-5.9 (AC-S6-5.1, AC-S6-5.2): onay yok → beş risk metni, işaretsiz kutu, pasif "Kabul", anahtar yok. */
    @Test fun t5_9_consentPageGatesTheSwitch() {
        val rig = RelayRig()
        show(rig)

        riskIds.forEachIndexed { index, id ->
            composeTestRule.onNodeWithTag(RELAY_RISK_TAG_PREFIX + index).performScrollTo().assertIsDisplayed()
            composeTestRule.onNodeWithText(riskText(id)).assertIsDisplayed()
        }
        composeTestRule.onNodeWithTag(RELAY_CONSENT_CHECKBOX_TAG).performScrollTo().assertIsOff()
        composeTestRule.onNodeWithTag(RELAY_ACCEPT_TAG).performScrollTo().assertIsNotEnabled()
        composeTestRule.onNodeWithTag(RELAY_SWITCH_TAG).assertDoesNotExist()

        composeTestRule.onNodeWithTag(RELAY_CONSENT_CHECKBOX_TAG).performClick()
        composeTestRule.onNodeWithTag(RELAY_ACCEPT_TAG).performScrollTo().assertIsEnabled().performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag(RELAY_SWITCH_TAG).performScrollTo().assertIsDisplayed().assertIsOff()
        assertTrue(rig.store.state.value.hasConsent)
        assertFalse(rig.store.state.value.enabled)
        // Onay tek başına aktarımı başlatmaz.
        assertTrue(rig.controller.events.isEmpty())
    }

    /** T-5.10 (AC-S6-5.2): riskler onay kutusundan önce gelir (son riskin altı < kutunun üstü). */
    @Test fun t5_10_risksComeBeforeTheCheckbox() {
        show(RelayRig())
        val lastRisk = composeTestRule.onNodeWithTag(RELAY_RISK_TAG_PREFIX + (riskIds.size - 1)).getUnclippedBoundsInRoot()
        val checkbox = composeTestRule.onNodeWithTag(RELAY_CONSENT_CHECKBOX_TAG).getUnclippedBoundsInRoot()
        assertTrue("risk alt=${lastRisk.bottom}, kutu üst=${checkbox.top}", lastRisk.bottom < checkbox.top)
    }

    /** AC-S6-5.1: onay sayfasını kapatmak onay vermez. */
    @Test fun closingTheConsentPageLeavesConsentAbsent() {
        val rig = RelayRig()
        var closed = false
        show(rig, onClose = { closed = true })
        composeTestRule.onNodeWithTag(RELAY_CONSENT_CHECKBOX_TAG).performScrollTo().performClick()
        composeTestRule.onNodeWithText(text(R.string.relay_close)).performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertTrue(closed)
        assertEquals(RelaySettings.DEFAULT, rig.store.state.value)
        assertTrue(rig.controller.events.isEmpty())
    }

    /** T-5.12 (AC-S6-5.6): her RelayState doğru metinle gösterilir; durum kartı kibar canlı bölgedir. */
    @Test fun t5_12_statusCardShowsEveryState() {
        val rig = RelayRig(settings = InMemoryRelayConsentStore.CONSENTED)
        show(rig)
        val cases: List<Pair<RelayState, String>> = listOf(
            RelayState.Off to text(R.string.relay_status_off),
            RelayState.Starting to text(R.string.relay_status_starting),
            RelayState.Active(7, 0, 0) to text(R.string.relay_status_active, 7),
            RelayState.Suspended(SuspendReason.BATTERY_LOW, 14) to
                text(R.string.relay_status_battery_low, 14, RelayBatteryPolicy.RESUME_PCT),
            RelayState.Suspended(SuspendReason.BATTERY_UNKNOWN, null) to text(R.string.relay_status_battery_unknown),
            RelayState.Suspended(SuspendReason.BATTERY_LOW, null) to text(R.string.relay_status_battery_unknown),
            RelayState.Suspended(SuspendReason.BLUETOOTH_OFF, 50) to text(R.string.relay_status_bt_off),
            RelayState.Suspended(SuspendReason.PERMISSION_MISSING, 50) to text(R.string.relay_status_permission),
            RelayState.Suspended(SuspendReason.OWN_SOS, 50) to text(R.string.relay_status_own_sos),
            RelayState.Suspended(SuspendReason.ADVERTISER_ERROR, 50) to text(R.string.relay_status_error),
            RelayState.Suspended(SuspendReason.SCANNER_ERROR, 50) to text(R.string.relay_status_error),
        )
        cases.forEach { (state, expected) ->
            composeTestRule.runOnIdle { rig.controller.setState(state) }
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag(RELAY_STATUS_TAG)
                .performScrollTo()
                .assert(hasText(expected))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        }
        // Örnek metin Jira'daki gibi: "Paused: battery 14% (resumes at 20%)" (EN cihazda).
        assertTrue(text(R.string.relay_status_battery_low, 14, 20).contains("14"))
    }

    /** T-5.13 (AC-S6-5.7): izin eksik → "izin gerekli", "İzin ver"; anahtar açılmaz. Kalıcı ret → "Ayarları aç". */
    @Test fun t5_13_missingPermissionsAreRequestedAndBlockTheSwitch() {
        val probe = FakeRelayProbe(granted = ReadinessPermissions.PROBED.toSet() - ReadinessPermissions.BLUETOOTH_SCAN)
        val rig = RelayRig(settings = InMemoryRelayConsentStore.CONSENTED, probe = probe)
        show(rig)

        composeTestRule.onNodeWithTag(RELAY_STATUS_TAG).performScrollTo().assert(hasText(text(R.string.relay_status_permission)))
        composeTestRule.onNodeWithText(text(R.string.relay_grant_permission)).performScrollTo().assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        composeTestRule.onNodeWithTag(RELAY_SWITCH_TAG).performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertTrue(rig.controller.events.isEmpty())
        assertFalse(rig.store.state.value.enabled)
        composeTestRule.onNodeWithTag(RELAY_SWITCH_TAG).assertIsOff()

        val scan = setOf(ReadinessPermissions.BLUETOOTH_SCAN)
        composeTestRule.runOnIdle {
            rig.viewModel.onPermissionResult(scan, scan, rationaleBefore = scan, rationaleAfter = emptySet())
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(text(R.string.relay_open_settings)).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(text(R.string.relay_grant_permission)).assertDoesNotExist()
    }

    /** İnceleme (Kerem): yalnız bildirim izni eksikken "Bluetooth izni" değil "bildirim izni" yazar. */
    @Test fun onlyNotificationPermissionMissingShowsNotificationText() {
        val probe = FakeRelayProbe(granted = ReadinessPermissions.PROBED.toSet() - ReadinessPermissions.POST_NOTIFICATIONS)
        val rig = RelayRig(settings = InMemoryRelayConsentStore.CONSENTED, probe = probe)
        show(rig)
        composeTestRule.onNodeWithTag(RELAY_STATUS_TAG).performScrollTo()
            .assert(hasText(text(R.string.relay_status_notification_permission)))
        composeTestRule.onNodeWithText(text(R.string.relay_status_permission)).assertDoesNotExist()
    }

    /** AC-S6-5.4: pil %19'da anahtar açılmaz ve giriş mesajı yüzdeyi gösterir. */
    @Test fun lowBatteryShowsEntryMessageWithPercentage() {
        val rig = RelayRig(settings = InMemoryRelayConsentStore.CONSENTED, batteryPct = 19)
        show(rig)
        composeTestRule.onNodeWithTag(RELAY_SWITCH_TAG).performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(text(R.string.relay_entry_battery, RelayBatteryPolicy.ENTRY_PCT, 19))
            .performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag(RELAY_SWITCH_TAG).assertIsOff()
        assertTrue(rig.controller.events.isEmpty())
    }

    /** T-5.15 (AC-S6-5.5): geri çekme diyaloğu; Vazgeç değiştirmez, onay → onay sayfası + ConsentWithdrawn. */
    @Test fun t5_15_withdrawNeedsConfirmation() {
        val rig = RelayRig(settings = InMemoryRelayConsentStore.CONSENTED.copy(enabled = true))
        rig.controller.setState(RelayState.Active(2, 0, 0))
        show(rig)
        composeTestRule.onNodeWithTag(RELAY_SWITCH_TAG).performScrollTo().assertIsOn()

        composeTestRule.onNodeWithTag(RELAY_WITHDRAW_TAG).performScrollTo().performClick()
        composeTestRule.onNodeWithText(text(R.string.relay_withdraw_dialog_title)).assertIsDisplayed()
        composeTestRule.onNodeWithText(text(R.string.relay_cancel)).performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(text(R.string.relay_withdraw_dialog_title)).assertDoesNotExist()
        composeTestRule.onNodeWithTag(RELAY_SWITCH_TAG).assertExists()
        assertTrue(rig.controller.events.isEmpty())
        assertTrue(rig.store.state.value.hasConsent)

        composeTestRule.onNodeWithTag(RELAY_WITHDRAW_TAG).performScrollTo().performClick()
        composeTestRule.onNode(hasText(text(R.string.relay_withdraw)) and hasAnyAncestor(isDialog())).performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag(RELAY_CONSENT_CHECKBOX_TAG).performScrollTo().assertIsDisplayed().assertIsOff()
        composeTestRule.onNodeWithTag(RELAY_SWITCH_TAG).assertDoesNotExist()
        assertEquals(listOf<RelayEvent>(RelayEvent.ConsentWithdrawn), rig.controller.events)
        assertFalse(rig.store.state.value.hasConsent)
        assertFalse(rig.store.state.value.enabled)
    }

    /** AC-S6-5.9 (T-5.6 ekran tarafı): yazma hatası relay_save_error gösterir ve olay göndermez. */
    @Test fun storeWriteFailureShowsSaveError() {
        val rig = RelayRig(settings = InMemoryRelayConsentStore.CONSENTED)
        rig.store.failNext = 1
        show(rig)
        composeTestRule.onNodeWithTag(RELAY_SWITCH_TAG).performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(text(R.string.relay_save_error)).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag(RELAY_SWITCH_TAG).assertIsOff()
        assertTrue(rig.controller.events.isEmpty())
    }

    /** T-5.16 (AC-S6-5.10): yazı ölçeği 2.0'da "Kabul" ve "Geri çek" kaydırılarak erişilir, ≥ 48 dp ve tıklanır. */
    @Test fun t5_16_usableAtFontScale2() {
        val rig = RelayRig()
        show(rig, wrap = { content -> DeviceConfigurationOverride(DeviceConfigurationOverride.FontScale(2f)) { content() } })

        composeTestRule.onNodeWithTag(RELAY_CONSENT_CHECKBOX_TAG).performScrollTo()
            .assertHeightIsAtLeast(48.dp).performClick()
        composeTestRule.onNodeWithTag(RELAY_ACCEPT_TAG).performScrollTo()
            .assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag(RELAY_SWITCH_TAG).performScrollTo().assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithText(text(R.string.relay_close)).performScrollTo().assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithText(text(R.string.relay_view_disclosure)).performScrollTo().assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag(RELAY_WITHDRAW_TAG).performScrollTo()
            .assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        composeTestRule.onNodeWithText(text(R.string.relay_withdraw_dialog_title)).assertIsDisplayed()
        composeTestRule.onNode(hasText(text(R.string.relay_withdraw)) and hasAnyAncestor(isDialog()))
            .assertHeightIsAtLeast(48.dp)
        composeTestRule.onNode(hasText(text(R.string.relay_cancel)) and hasAnyAncestor(isDialog()))
            .assertHeightIsAtLeast(48.dp)
    }
}
