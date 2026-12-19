package com.connect.mobile.experiment

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.connect.mobile.R
import com.connect.mobile.sos.SosState
import com.connect.mobile.util.AppLogger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * OSP-108 (S6-9 madde 2, 6, 7): "Experiment tools" penceresi cihazda. Yapılandırma geçici bir dosyadan okunur
 * (uygulamanın gerçek files/experiment_config.json'ına dokunulmaz); aktarıcı "çalışıyor" bildirildiği için Start
 * reddedilir ve hiçbir servis başlamaz.
 */
@RunWith(AndroidJUnit4::class)
class ExperimentToolsScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val file = File(context.cacheDir, "osp108-test-${System.nanoTime()}.json")
    private var relayActive = true

    private val hooks = DebugExperimentHooks(
        env = object : ExperimentEnvironment {
            override val appContext: Context = context
            override val log: AppLogger = AppLogger.NONE
            override fun sosState(): SosState = SosState.Off
            override fun relayActive(): Boolean = relayActive
            override fun elapsedRealtimeMs(): Long = 0L
        },
        configFileProvider = { file },
    )

    @After fun cleanUp() {
        file.delete()
    }

    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)

    @Test fun missingFileShowsDefaultsAndAnErrorLine() {
        composeTestRule.setContent { ExperimentToolsScreen(hooks = hooks, onClose = {}) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(text(R.string.experiment_config_defaults)).assertIsDisplayed()
        composeTestRule.onNodeWithText("not found", substring = true).assertIsDisplayed()
        composeTestRule.onNodeWithText(text(R.string.experiment_relay_accept_hop, text(R.string.experiment_accept_all))).assertIsDisplayed()
    }

    @Test fun validFileIsShownAsApplied() {
        file.writeText("""{"v":1,"relayAcceptHop":[0],"rescuerAcceptHop":[2],"unknown":1}""")
        composeTestRule.setContent { ExperimentToolsScreen(hooks = hooks, onClose = {}) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(text(R.string.experiment_config_applied)).assertIsDisplayed()
        composeTestRule.onNodeWithText(text(R.string.experiment_relay_accept_hop, "[0]")).assertIsDisplayed()
        composeTestRule.onNodeWithText(text(R.string.experiment_rescuer_accept_hop, "[2]")).assertIsDisplayed()
        composeTestRule.onNodeWithText("unknown key", substring = true).assertIsDisplayed()
    }

    /** S6-9 madde 7: aynı telefonda aktarıcı çalışırken sentetik üreteç başlamaz; ekranda neden görünür. */
    @Test fun startIsRefusedWhileRelayIsActive() {
        relayActive = true
        composeTestRule.setContent { ExperimentToolsScreen(hooks = hooks, onClose = {}) }
        composeTestRule.onNodeWithText(text(R.string.experiment_synthetic_start)).performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(text(R.string.experiment_refused_relay)).performScrollTo().assertIsDisplayed()
        assertEquals(SyntheticStatus.Refused(SyntheticRefusal.RELAY_ACTIVE), hooks.synthetic.value)
    }
}
