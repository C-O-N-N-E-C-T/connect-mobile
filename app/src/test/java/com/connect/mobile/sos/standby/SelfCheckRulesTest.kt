package com.connect.mobile.sos.standby

import com.connect.mobile.readiness.ReadinessItemId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** OSP-87 (#4, D13): öz denetim kuralları, tek yeniden başlatma ve bildirim yineleme önleme. */
class SelfCheckRulesTest {
    private val healthy = SelfCheckInput(
        expectedRunning = true,
        serviceRunning = true,
        userStartBlockers = emptySet(),
        batteryExempt = true,
        batteryExemptBaseline = true,
    )

    private fun alert(vararg reasons: SelfCheckReason) = SelfCheckVerdict.Alert(reasons.toSet())

    @Test fun healthyWhenEverythingIsFine() {
        val verdict = SelfCheckRules.evaluate(healthy)
        assertEquals(SelfCheckVerdict.Healthy, verdict)
        assertFalse(SelfCheckRules.needsRestart(verdict))
    }

    @Test fun serviceStoppedWhileExpectedAlertsAndRequestsRestart() {
        val verdict = SelfCheckRules.evaluate(healthy.copy(serviceRunning = false))
        assertEquals(alert(SelfCheckReason.SERVICE_STOPPED), verdict)
        assertTrue(SelfCheckRules.needsRestart(verdict))
    }

    @Test fun eachUserStartBlockerAlerts() {
        val expected = mapOf(
            ReadinessItemId.BLUETOOTH_PERMISSIONS to SelfCheckReason.BT_PERMISSION,
            ReadinessItemId.BLUETOOTH_RADIO to SelfCheckReason.BT_RADIO_OFF,
            ReadinessItemId.NOTIFICATIONS to SelfCheckReason.NOTIFICATIONS,
            ReadinessItemId.BLE_ADVERTISER to SelfCheckReason.ADVERTISER_UNSUPPORTED,
        )
        for ((blocker, reason) in expected) {
            val verdict = SelfCheckRules.evaluate(healthy.copy(userStartBlockers = setOf(blocker)))
            assertEquals(blocker.name, alert(reason), verdict)
            assertFalse(SelfCheckRules.needsRestart(verdict))
        }
    }

    @Test fun batteryExemptionRevokedAgainstBaselineAlerts() {
        val revoked = SelfCheckRules.evaluate(healthy.copy(batteryExempt = false, batteryExemptBaseline = true))
        assertEquals(alert(SelfCheckReason.BATTERY_EXEMPTION_REVOKED), revoked)
    }

    @Test fun batteryWithoutBaselineNeverAlerts() {
        assertEquals(SelfCheckVerdict.Healthy, SelfCheckRules.evaluate(healthy.copy(batteryExempt = false, batteryExemptBaseline = false)))
        assertEquals(SelfCheckVerdict.Healthy, SelfCheckRules.evaluate(healthy.copy(batteryExempt = false, batteryExemptBaseline = null)))
        // Okunamayan değer (null) geri alma sayılmaz.
        assertEquals(SelfCheckVerdict.Healthy, SelfCheckRules.evaluate(healthy.copy(batteryExempt = null)))
    }

    @Test fun offIsHealthyEvenWithBlockers() {
        val off = SelfCheckInput(
            expectedRunning = false,
            serviceRunning = false,
            userStartBlockers = setOf(ReadinessItemId.BLUETOOTH_PERMISSIONS, ReadinessItemId.BLUETOOTH_RADIO),
            batteryExempt = false,
            batteryExemptBaseline = true,
        )
        assertEquals(SelfCheckVerdict.Healthy, SelfCheckRules.evaluate(off))
    }

    @Test fun multipleReasonsAreCombined() {
        val verdict = SelfCheckRules.evaluate(
            healthy.copy(
                serviceRunning = false,
                userStartBlockers = setOf(ReadinessItemId.BLUETOOTH_RADIO),
                batteryExempt = false,
            ),
        )
        assertEquals(
            alert(SelfCheckReason.SERVICE_STOPPED, SelfCheckReason.BT_RADIO_OFF, SelfCheckReason.BATTERY_EXEMPTION_REVOKED),
            verdict,
        )
    }

    @Test fun successfulRestartDropsServiceStopped() {
        val stopped = alert(SelfCheckReason.SERVICE_STOPPED)
        assertEquals(SelfCheckVerdict.Healthy, SelfCheckRules.afterRestart(stopped, HostStart.Started))
        val both = alert(SelfCheckReason.SERVICE_STOPPED, SelfCheckReason.NOTIFICATIONS)
        assertEquals(alert(SelfCheckReason.NOTIFICATIONS), SelfCheckRules.afterRestart(both, HostStart.Started))
        val notAllowed = HostStart.NotAllowed("ForegroundServiceStartNotAllowedException")
        assertEquals(stopped, SelfCheckRules.afterRestart(stopped, notAllowed))
    }

    @Test fun sameReasonSetGivesSameNotification() {
        val reasons = setOf(SelfCheckReason.BT_RADIO_OFF)
        val verdict = SelfCheckVerdict.Alert(reasons)
        assertEquals(HealthAlertAction.Post(reasons), SelfCheckRules.alertAction(null, verdict, expectedRunning = true))
        assertEquals(HealthAlertAction.Keep, SelfCheckRules.alertAction(reasons, verdict, expectedRunning = true))
        val changed = SelfCheckVerdict.Alert(setOf(SelfCheckReason.BT_RADIO_OFF, SelfCheckReason.NOTIFICATIONS))
        assertEquals(HealthAlertAction.Post(changed.reasons), SelfCheckRules.alertAction(reasons, changed, expectedRunning = true))
    }

    @Test fun healthyClearsShownAlertOnlyWhileStandbyIsExpected() {
        val shown = setOf(SelfCheckReason.SERVICE_STOPPED)
        assertEquals(HealthAlertAction.Clear, SelfCheckRules.alertAction(shown, SelfCheckVerdict.Healthy, expectedRunning = true))
        assertEquals(HealthAlertAction.Keep, SelfCheckRules.alertAction(null, SelfCheckVerdict.Healthy, expectedRunning = true))
        // Off: D8 uyarısı kullanıcı uygulamayı açana kadar kalır.
        assertEquals(HealthAlertAction.Keep, SelfCheckRules.alertAction(shown, SelfCheckVerdict.Healthy, expectedRunning = false))
    }

    @Test fun hostFailureReasons() {
        assertEquals(
            setOf(SelfCheckReason.SERVICE_STOPPED, SelfCheckReason.BT_PERMISSION),
            SelfCheckRules.reasonsFor(HostStart.Blocked(setOf(ReadinessItemId.BLUETOOTH_PERMISSIONS))),
        )
        assertEquals(setOf(SelfCheckReason.SERVICE_STOPPED), SelfCheckRules.reasonsFor(HostStart.NotAllowed("x")))
        assertTrue(SelfCheckRules.reasonsFor(HostStart.Started).isEmpty())
    }

    /** Review M3: servis başlayınca yalnızca D8 nedenleri kalkar. */
    @Test fun hostStartClearsOnlyHostReasons() {
        assertEquals(HealthAlertAction.Keep, SelfCheckRules.onHostStarted(null))
        assertEquals(
            HealthAlertAction.Clear,
            SelfCheckRules.onHostStarted(setOf(SelfCheckReason.SERVICE_STOPPED, SelfCheckReason.BT_PERMISSION)),
        )
        assertEquals(
            HealthAlertAction.Post(setOf(SelfCheckReason.BT_RADIO_OFF)),
            SelfCheckRules.onHostStarted(setOf(SelfCheckReason.SERVICE_STOPPED, SelfCheckReason.BT_RADIO_OFF)),
        )
        assertEquals(HealthAlertAction.Keep, SelfCheckRules.onHostStarted(setOf(SelfCheckReason.BATTERY_EXEMPTION_REVOKED)))
    }

    /** Review N6: kullanıcı nöbeti kapatınca nöbetle ilgili nedenler kalkar. */
    @Test fun standbyEndClearsNonHostReasons() {
        assertEquals(HealthAlertAction.Keep, SelfCheckRules.onStandbyEnded(null))
        assertEquals(HealthAlertAction.Clear, SelfCheckRules.onStandbyEnded(setOf(SelfCheckReason.BT_RADIO_OFF)))
        assertEquals(
            HealthAlertAction.Post(setOf(SelfCheckReason.SERVICE_STOPPED)),
            SelfCheckRules.onStandbyEnded(setOf(SelfCheckReason.SERVICE_STOPPED, SelfCheckReason.NOTIFICATIONS)),
        )
    }

    @Test fun hostFailureMergesWithShownReasons() {
        val notAllowed = HostStart.NotAllowed("x")
        assertEquals(HealthAlertAction.Post(setOf(SelfCheckReason.SERVICE_STOPPED)), SelfCheckRules.withHostFailure(null, notAllowed))
        assertEquals(
            HealthAlertAction.Post(setOf(SelfCheckReason.SERVICE_STOPPED, SelfCheckReason.BT_RADIO_OFF)),
            SelfCheckRules.withHostFailure(setOf(SelfCheckReason.BT_RADIO_OFF), notAllowed),
        )
        assertEquals(HealthAlertAction.Keep, SelfCheckRules.withHostFailure(setOf(SelfCheckReason.SERVICE_STOPPED), notAllowed))
    }
}
