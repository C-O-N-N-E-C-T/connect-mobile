package com.connect.mobile.ui.victim.profile

import android.os.SystemClock
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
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
import com.connect.mobile.ui.victim.profile.PROFILE_HEADCOUNT_TAG
import com.connect.mobile.ui.victim.profile.PROFILE_PAGER_TAG
import com.connect.mobile.victim.profile.ShareSettings
import com.connect.mobile.victim.profile.VictimProfile
import com.connect.mobile.victim.profile.VictimProfileStore
import com.connect.mobile.victim.profile.VictimProfileViewModel
import java.io.IOException
import java.security.GeneralSecurityException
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

        @Volatile var failReads = false

        @Volatile var failWrites = false
        override suspend fun read(): VictimProfile? {
            if (failReads) throw GeneralSecurityException("key invalidated")
            return stored
        }
        override suspend fun write(profile: VictimProfile) {
            if (failWrites) throw GeneralSecurityException("keystore busy")
            stored = profile
        }
        override suspend fun clear() {
            if (failWrites) throw IOException("disk")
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
        headcount().assertIsDisplayed().assertTextEquals("1")
        composeTestRule.onNodeWithText(text(R.string.supplementary_disclaimer)).assertIsDisplayed()
    }

    @Test fun increasingHeadcountIsReflectedOnScreen() {
        val vm = setProfile()
        composeTestRule.onNodeWithContentDescription(text(R.string.profile_headcount_increase)).performClick()
        composeTestRule.waitForIdle()
        headcount().assertIsDisplayed().assertTextEquals("2")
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

    /**
     * S4 / AC3 (KVKK): şifresiz yayın ve geri alınamayan kopyalar uyarısı paylaşım anahtarlarından ÖNCE gelir.
     * R8: anahtarlar TalkBack'te alan adıyla okunur ("Paylaş: Kan grubu").
     */
    @Test fun privacyNoticeIsShownAboveTheShareSwitches() {
        setProfile()
        composeTestRule.onNodeWithTag(PROFILE_PAGER_TAG).performTouchInput { swipeLeft() }
        composeTestRule.waitForIdle()

        val title = composeTestRule.onNodeWithText(text(R.string.profile_privacy_title))
        title.assertIsDisplayed()
        composeTestRule.onNodeWithText(text(R.string.profile_privacy_unencrypted)).assertIsDisplayed()
        composeTestRule.onNodeWithText(text(R.string.profile_privacy_nonrecallable)).assertIsDisplayed()

        val bloodSwitch = composeTestRule.onNodeWithContentDescription(shareLabel(R.string.profile_blood_type))
        val firstSwitchTop = bloodSwitch.getUnclippedBoundsInRoot().top
        val noticeBottom = composeTestRule.onNodeWithText(text(R.string.profile_privacy_nonrecallable))
            .getUnclippedBoundsInRoot().bottom
        assertTrue("gizlilik uyarısı ilk anahtardan önce olmalı", noticeBottom < firstSwitchTop)

        listOf(R.string.profile_age_group, R.string.profile_gender, R.string.profile_allergies, R.string.profile_chronic)
            .forEach { composeTestRule.onNodeWithContentDescription(shareLabel(it)).assertExists() }
    }

    /** AC3: rıza sayfasında Çök-Kapan-Tutun rehberi görünür. */
    @Test fun consentPageShowsSurvivalGuidance() {
        setProfile()
        goToConsentPage()
        composeTestRule.onNodeWithText(text(R.string.profile_survival_title)).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(text(R.string.profile_survival_cover)).performScrollTo().assertIsDisplayed()
    }

    /** R6: okuma hatasında uyarı ve "Tekrar dene" görünür, kontroller pasiftir; tekrar deneme başarılıysa uyarı kapanır. */
    @Test fun readFailureShowsRetryAndDisabledControlsUntilRetrySucceeds() {
        val store = FakeStore(VictimProfile(headcount = 3)).apply { failReads = true }
        setProfile(store)

        composeTestRule.onNodeWithText(text(R.string.profile_load_error)).assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription(text(R.string.profile_headcount_increase)).assertIsNotEnabled()
        composeTestRule.onNodeWithText(text(R.string.profile_emergency_contact)).assertIsNotEnabled()

        store.failReads = false
        composeTestRule.onNodeWithText(text(R.string.profile_retry)).performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText(text(R.string.profile_load_error)).assertDoesNotExist()
        composeTestRule.onNodeWithText(text(R.string.profile_retry)).assertDoesNotExist()
        headcount().assertIsDisplayed().assertTextEquals("3")
        composeTestRule.onNodeWithContentDescription(text(R.string.profile_headcount_increase)).assertIsEnabled()
    }

    /** R6 + KVKK: okuma hatasında geri çekme pasif, profili silme açık kalır. */
    @Test fun readFailureStillAllowsDeletingTheProfile() {
        val store = FakeStore(VictimProfile(headcount = 3)).apply { failReads = true }
        setProfile(store)
        goToConsentPage()

        composeTestRule.onNodeWithText(text(R.string.profile_withdraw)).performScrollTo().assertIsNotEnabled()
        composeTestRule.onNodeWithText(text(R.string.profile_delete)).performScrollTo().assertIsEnabled().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(text(R.string.profile_confirm_yes)).performClick()
        composeTestRule.waitForIdle()

        assertTrue(store.cleared)
        composeTestRule.onNodeWithText(text(R.string.profile_load_error)).assertDoesNotExist()
    }

    /** KVKK: okuma hatasındayken silme de başarısız olursa "silinemedi" uyarısı okuma uyarısıyla birlikte görünür. */
    @Test fun deleteFailureIsShownAlongsideTheReadError() {
        val store = FakeStore(VictimProfile(headcount = 3)).apply {
            failReads = true
            failWrites = true
        }
        setProfile(store)
        goToConsentPage()

        composeTestRule.onNodeWithText(text(R.string.profile_delete)).performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(text(R.string.profile_confirm_yes)).performClick()
        composeTestRule.waitForIdle()

        assertFalse(store.cleared)
        composeTestRule.onNodeWithText(text(R.string.profile_load_error)).assertExists()
        composeTestRule.onNodeWithText(text(R.string.profile_delete_error)).assertExists()
    }

    /** R5/R7: kayıt başarısızsa ekran kayıtlı değere döner ve uyarı çıkar; sonraki başarılı kayıtta uyarı kapanır. */
    @Test fun saveFailureRevertsTheScreenAndTheWarningClearsAfterASuccessfulSave() {
        val store = FakeStore(VictimProfile(headcount = 1)).apply { failWrites = true }
        val vm = setProfile(store)

        composeTestRule.onNodeWithContentDescription(text(R.string.profile_headcount_increase)).performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(text(R.string.profile_save_error)).assertIsDisplayed()
        // Uyarı bandı sayfayı aşağı iter; sayaç görünür alana kaydırılarak doğrulanır.
        headcount().performScrollTo().assertTextEquals("1")
        assertEquals(1, vm.profile.value.headcount)

        store.failWrites = false
        composeTestRule.onNodeWithContentDescription(text(R.string.profile_headcount_increase)).performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(text(R.string.profile_save_error)).assertDoesNotExist()
        headcount().performScrollTo().assertTextEquals("2")
        assertEquals(2, store.stored?.headcount)
    }

    private fun headcount() = composeTestRule.onNodeWithTag(PROFILE_HEADCOUNT_TAG)

    private fun shareLabel(fieldRes: Int) = context.getString(R.string.profile_share_field, text(fieldRes))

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
