package com.connect.mobile.sos.standby.system

import com.connect.mobile.sos.standby.HealthAlerts
import com.connect.mobile.sos.standby.HostStart
import com.connect.mobile.sos.standby.SelfCheckRules

/** OSP-87 (#4, D8, review N4/N6): denetleyicinin uyarı kapısının bildirim uygulaması. */
class NotificationHealthAlerts(private val notifications: StandbyNotifications) : HealthAlerts {
    override fun hostFailed(result: HostStart) {
        notifications.update { shown -> SelfCheckRules.withHostFailure(shown, result) }
    }

    override fun standbyEnded() {
        notifications.update(SelfCheckRules::onStandbyEnded)
    }
}
