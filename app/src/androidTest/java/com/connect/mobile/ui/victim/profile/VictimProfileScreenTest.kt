package com.connect.mobile.ui.victim.profile

import android.os.SystemClock
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.connect.mobile.R
import com.connect.mobile.auth.grant.MonotonicClock
import com.connect.mobile.sos.FakeSosController
import com.connect.mobile.ui.theme.ConnectTheme
import com.connect.mobile.ui.victim.profile.PROFILE_PAGER_TAG
import com.connect.mobile.victim.profile.ShareSettings
import com.connect.mobile.victim.profile.VictimProfile
import com.connect.mobile.victim.profile.VictimProfileStore
import com.connect.mobile.victim.profile.VictimProfileViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * OSP-91 (E1) Compose UI testleri: varsayılanlar, kişi sayısı, rıza geri çekme ve profil silme onayları.
 * Depo bellek içidir; diske yazılmaz. Metinler cihaz dilinden okunur. Emülatör/cihaz gerektirir.
 */
@RunWith(AndroidJUnit4::class)
class VictimProfileScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun text(id: Int) = context.getString(id)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val clock = object : MonotonicClock {
        override fun elapsedRealtimeMillis() = SystemClock.elapsedRealtime()
        override fun bootCount() = MonotonicClock.UNKNOWN_BOOT
    }
    private val sos = FakeSosController(scope = scope, monotonicClock = clock, wallClock = System::currentTimeMillis)

    private class FakeStore(var stored: VictimProfile? = null) : VictimProfileStore {
        var cleared = false
        override suspend fun read(): VictimProfile? = stored
        override suspend fun write(profile: VictimProfile) {
            stored = profile
        }
        override suspend fun clear() {
            stored = null
            cleared = true
        }
    }

    @After fun tearDown() = scope.cancel()

    private fun setProfile(store: FakeStore = FakeStore()): VictimProfileViewModel {
        val viewModel = VictimProfileViewModel(store = store, sos = sos)
        composeTestRule.setContent {
            ConnectTheme {
                VictimProfileScreen(viewModel = viewModel, onBack = {})
            }
        }
        composeTestRule.waitForIdle()
        return viewModel
    }

    /** Rıza ve güvenlik sayfasına (3. sayfa) iki kez kaydırır. */
    private fun goToConsentPage() {
        repeat(2) {
            composeTestRule.onNodeWithTag(PROFILE_PAGER_TAG).performTouchInput { swipeLeft() }
            composeTestRule.waitForIdle()
        }
    }

    @Test fun firstPageShowsHeadcountOneAndTheDisclaimer() {
        setProfile()
        composeTestRule.onNodeWithText(text(R.string.profile_title)).assertIsDisplayed()
        composeTestRule.onNodeWithText("1").assertIsDisplayed()
        composeTestRule.onNodeWithText(text(R.string.supplementary_disclaimer)).assertIsDisplayed()
    }

    @Test fun increasingHeadcountIsReflectedOnScreen() {
        val vm = setProfile()
        composeTestRule.onNodeWithContentDescription(text(R.string.profile_headcount_increase)).performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("2").assertIsDisplayed()
        assertEquals(2, vm.profile.value.headcount)
    }

    @Test fun withdrawAsksForConfirmationAndClearsSharedValues() {
        val store = FakeStore(VictimProfile(headcount = 4, share = ShareSettings(ageGroup = true)))
        val vm = setProfile(store)
        goToConsentPage()

        composeTestRule.onNodeWithText(text(R.string.profile_withdraw)).performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(text(R.string.profile_confirm_withdraw)).assertExists()
        composeTestRule.onNodeWithText(text(R.string.profile_confirm_yes)).performClick()
        composeTestRule.waitForIdle()

        // Geri çekme paylaşımları kapatır, kişi sayısını korur.
        assertFalse(vm.profile.value.share.anyEnabled)
        assertEquals(4, vm.profile.value.headcount)
        assertNull(store.stored?.ageGroup)
        composeTestRule.onNodeWithText(text(R.string.profile_confirm_withdraw)).assertDoesNotExist()
    }

    @Test fun cancellingWithdrawKeepsConsents() {
        val store = FakeStore(VictimProfile(headcount = 2, share = ShareSettings(chronic = true)))
        val vm = setProfile(store)
        goToConsentPage()

        composeTestRule.onNodeWithText(text(R.string.profile_withdraw)).performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(text(R.string.profile_cancel)).performClick()
        composeTestRule.waitForIdle()

        assertTrue(vm.profile.value.share.chronic)
    }

    @Test fun deletingProfileAsksForConfirmationAndClearsStore() {
        val store = FakeStore(VictimProfile(headcount = 7))
        setProfile(store)
        goToConsentPage()

        composeTestRule.onNodeWithText(text(R.string.profile_delete)).performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(text(R.string.profile_confirm_delete)).assertExists()
        composeTestRule.onNodeWithText(text(R.string.profile_confirm_yes)).performClick()
        composeTestRule.waitForIdle()

        assertTrue(store.cleared)
        assertNull(store.stored)
    }
}
