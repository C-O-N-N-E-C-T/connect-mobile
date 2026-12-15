package com.connect.mobile.ui.rescuer.victims

import android.content.Context
import android.content.res.Configuration
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.connect.mobile.protocol.ActivityState
import com.connect.mobile.protocol.HealthInfo
import com.connect.mobile.ui.theme.ConnectTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/** OSP-106 (S6-7, T-7.12, AC-S6-7.6): detaydaki sinyal yolu metni, EN ve TR kaynaklarıyla (çoğul doğru). */
@RunWith(AndroidJUnit4::class)
class VictimDetailScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val baseContext = InstrumentationRegistry.getInstrumentation().targetContext

    private fun localized(tag: String): Context {
        val config = Configuration(baseContext.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) }
        return baseContext.createConfigurationContext(config)
    }

    private fun card(relayed: Boolean, hops: Int) = VictimCardUi(
        sessionId = 0xABCDL,
        shortId = "00ABCD",
        headcount = 1,
        batteryPct = 50,
        lastSeenAtMs = 0L,
        liveDurationMin = 1,
        relayed = relayed,
        hopCount = hops,
        signalLost = false,
        activity = ActivityState.INCONCLUSIVE,
    )

    private fun assertSignalPath(languageTag: String, relayed: Boolean, hops: Int, expected: String) {
        val context = localized(languageTag)
        composeTestRule.setContent {
            CompositionLocalProvider(
                LocalContext provides context,
                LocalConfiguration provides context.resources.configuration,
            ) {
                ConnectTheme {
                    VictimDetailScreen(
                        state = VictimDetailUi.Loaded(card(relayed, hops), HealthInfo(), emptyList()),
                        noteSaveFailed = false,
                        onAddNote = { _, _ -> true },
                        onBack = {},
                    )
                }
            }
        }
        composeTestRule.onNodeWithTag(VICTIM_SIGNAL_PATH_TAG).performScrollTo().assertTextEquals(expected)
    }

    @Test fun t7_12_enRelayedOneHop() = assertSignalPath("en", relayed = true, hops = 1, expected = "Relayed – 1 hop")

    @Test fun t7_12_enRelayedThreeHops() = assertSignalPath("en", relayed = true, hops = 3, expected = "Relayed – 3 hops")

    @Test fun t7_12_enDirect() = assertSignalPath("en", relayed = false, hops = 0, expected = "Direct signal")

    @Test fun t7_12_trRelayedOneHop() = assertSignalPath("tr", relayed = true, hops = 1, expected = "Aktarıldı – 1 atlama")

    @Test fun t7_12_trRelayedThreeHops() = assertSignalPath("tr", relayed = true, hops = 3, expected = "Aktarıldı – 3 atlama")

    @Test fun t7_12_trDirect() = assertSignalPath("tr", relayed = false, hops = 0, expected = "Doğrudan sinyal")
}
