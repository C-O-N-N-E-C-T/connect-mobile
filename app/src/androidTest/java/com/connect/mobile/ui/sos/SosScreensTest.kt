package com.connect.mobile.ui.sos

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.connect.mobile.sos.AdvertisingError
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * OSP-92 (#7): SOS ekranlarının Compose UI testleri (emülatör/cihaz gerektirir).
 * Basılı tutma süresinin gerçek zamanlı doğrulaması yerine erişilebilirlik eylemi ve hızlı dokunma
 * davranışı test edilir; 3 saniyelik süre cihazda elle kontrol edilmelidir.
 */
@RunWith(AndroidJUnit4::class)
class SosScreensTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun setPrompt(remainingMs: Long = 45_000L, onImOk: () -> Unit = {}, onNeedHelp: () -> Unit = {}) {
        composeTestRule.setContent {
            SosPromptScreen(remainingMs = remainingMs, onImOk = onImOk, onNeedHelp = onNeedHelp)
        }
    }

    @Test fun promptShowsBothChoicesWithAtLeast48dpTargets() {
        setPrompt()
        composeTestRule.onNodeWithText("I am safe").assertHasClickAction().assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithText("I need help").assertHasClickAction().assertHeightIsAtLeast(48.dp)
    }

    @Test fun promptShowsRemainingTime() {
        setPrompt(remainingMs = 45_000L)
        composeTestRule.onNodeWithText("Time left: 00:45").assertIsDisplayed()
    }

    @Test fun promptButtonsInvokeTheirCallbacks() {
        var imOk = 0
        var needHelp = 0
        setPrompt(onImOk = { imOk++ }, onNeedHelp = { needHelp++ })
        composeTestRule.onNodeWithText("I am safe").performClick()
        composeTestRule.onNodeWithText("I need help").performClick()
        assertEquals(1, imOk)
        assertEquals(1, needHelp)
    }

    @Test fun holdToStopIgnoresAQuickTap() {
        var stopped = 0
        composeTestRule.setContent { HoldToStopButton(onConfirmed = { stopped++ }) }
        composeTestRule.onNodeWithText("Hold to stop SOS").performTouchInput { click() }
        composeTestRule.waitForIdle()
        assertEquals(0, stopped)
    }

    @Test fun holdToStopExposesALongClickActionForTalkBack() {
        var stopped = 0
        composeTestRule.setContent { HoldToStopButton(onConfirmed = { stopped++ }) }
        composeTestRule.onNodeWithContentDescription("Stop SOS. Press and hold for 3 seconds to confirm.")
            .performSemanticsAction(SemanticsActions.OnLongClick)
        assertEquals(1, stopped)
    }

    @Test fun activeScreenShowsElapsedTimeAndAdvertisingError() {
        composeTestRule.setContent {
            ActiveSosScreen(
                elapsedMs = 65_000L,
                advertisingError = AdvertisingError.BLUETOOTH_OFF,
                onStop = {},
            )
        }
        composeTestRule.onNodeWithText("SOS is active").assertIsDisplayed()
        composeTestRule.onNodeWithText("01:05").assertIsDisplayed()
        composeTestRule
            .onNodeWithText("The broadcast could not start. Check Bluetooth and try again.")
            .assertIsDisplayed()
    }
}
