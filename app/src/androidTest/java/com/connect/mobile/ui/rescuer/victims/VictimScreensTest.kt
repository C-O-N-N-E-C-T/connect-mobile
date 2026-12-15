package com.connect.mobile.ui.rescuer.victims

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.connect.mobile.R
import com.connect.mobile.protocol.ActivityState
import com.connect.mobile.protocol.HealthInfo
import com.connect.mobile.ui.theme.ConnectTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * OSP-93 (#11) Compose testleri: AC-13 (3 durumlu rozet, ölüm ifadesi yok), AC-29 (doğrulanmamışlık etiketi),
 * boş liste hatırlatması ve not doğrulama. Ekranlar durumsuz olduğu için sahte veriyle test edilir; cihaz/emülatör gerekir.
 */
@RunWith(AndroidJUnit4::class)
class VictimScreensTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun text(id: Int) = context.getString(id)

    private fun card(id: Long, activity: ActivityState, signalLost: Boolean = false) = VictimCardUi(
        sessionId = id,
        shortId = "00ABCD",
        headcount = 3,
        batteryPct = 42,
        lastSeenAtMs = 0L,
        liveDurationMin = 7,
        relayed = true,
        hopCount = 2,
        signalLost = signalLost,
        activity = activity,
    )

    @Test fun emptyListShowsNoticeAndAbsenceReminder() {
        composeTestRule.setContent {
            ConnectTheme {
                VictimListScreen(state = VictimListUiState(loaded = true), onOpen = {}, onBack = {})
            }
        }
        composeTestRule.onNodeWithText(text(R.string.victims_ble_notice)).assertIsDisplayed()
        composeTestRule.onNodeWithText(text(R.string.victims_empty)).assertIsDisplayed()
        composeTestRule.onNodeWithText(text(R.string.victims_absence_hint)).assertIsDisplayed()
    }

    @Test fun cardsShowThreeStateBadgeAndSignalLost() {
        composeTestRule.setContent {
            ConnectTheme {
                VictimListScreen(
                    state = VictimListUiState(
                        items = listOf(
                            card(1, ActivityState.INCONCLUSIVE),
                            card(2, ActivityState.DETECTED, signalLost = true),
                            card(3, ActivityState.NOT_DETECTED),
                        ),
                        loaded = true,
                    ),
                    onOpen = {},
                    onBack = {},
                )
            }
        }
        // Kartlar kaydırılabilir alanda; her kontrolden önce görünür alana getir.
        composeTestRule.onNodeWithText(text(R.string.victims_activity_inconclusive)).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(text(R.string.victims_activity_detected)).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(text(R.string.victims_activity_none)).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(text(R.string.victims_signal_lost)).performScrollTo().assertIsDisplayed()
    }

    @Test fun detailShowsUnverifiedLabelEvenWithoutConsent() {
        composeTestRule.setContent {
            ConnectTheme {
                VictimDetailScreen(
                    state = VictimDetailUi.Loaded(card = card(9, ActivityState.INCONCLUSIVE), health = HealthInfo(), notes = emptyList()),
                    noteSaveFailed = false,
                    onAddNote = { _, _ -> true },
                    onBack = {},
                )
            }
        }
        composeTestRule.onNodeWithText(text(R.string.victims_unverified)).assertIsDisplayed()
        composeTestRule.onNodeWithText(text(R.string.victims_no_consent)).assertIsDisplayed()
        composeTestRule.onNodeWithText(text(R.string.victims_ble_notice)).assertIsDisplayed()
    }

    @Test fun loadingAndNotFoundAreDistinctFromLoaded() {
        composeTestRule.setContent {
            ConnectTheme {
                VictimDetailScreen(
                    state = VictimDetailUi.Loading,
                    noteSaveFailed = false,
                    onAddNote = { _, _ -> true },
                    onBack = {},
                )
            }
        }
        composeTestRule.onNodeWithText(text(R.string.victims_loading)).assertIsDisplayed()
        composeTestRule.onNodeWithText(text(R.string.victims_deleted)).assertDoesNotExist()
    }

    @Test fun blankNoteIsRejectedAndValidNoteIsSubmitted() {
        val submitted = mutableListOf<String>()
        composeTestRule.setContent {
            ConnectTheme {
                VictimDetailScreen(
                    state = VictimDetailUi.Loaded(card = card(9, ActivityState.INCONCLUSIVE), health = HealthInfo(), notes = emptyList()),
                    noteSaveFailed = false,
                    onAddNote = { text, saved ->
                        submitted += text
                        if (text.isNotBlank()) {
                            saved()
                            true
                        } else {
                            false
                        }
                    },
                    onBack = {},
                )
            }
        }
        // Not kartı ekranın altında; düğmeyi görünür alana kaydır, sonra dokun.
        composeTestRule.onNodeWithText(text(R.string.victims_note_add)).performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(text(R.string.victims_note_invalid)).performScrollTo().assertIsDisplayed()

        composeTestRule.onNode(hasSetTextAction()).performScrollTo().performTextInput("ekip yolda")
        composeTestRule.onNodeWithText(text(R.string.victims_note_add)).performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf("", "ekip yolda"), submitted)
    }
}
