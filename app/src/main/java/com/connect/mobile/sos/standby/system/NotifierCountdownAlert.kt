package com.connect.mobile.sos.standby.system

import com.connect.mobile.sos.standby.CountdownAlert
import com.connect.mobile.ui.sos.SosAlertNotifier

/**
 * OSP-87 (#4, D16): #7'nin [SosAlertNotifier]'ı üzerinde ince bağdaştırıcı. Kanal nöbet başlarken
 * oluşturulur (OSP-86 D1 kontrolü "SOS uyarıları" kanalını görebilsin); uyarı yalnızca Countdown'da
 * gösterilir ve Countdown her bittiğinde kaldırılır.
 */
class NotifierCountdownAlert(private val notifier: SosAlertNotifier) : CountdownAlert {
    override fun ensureChannel() = notifier.ensureChannel()

    override fun show() {
        notifier.show()
    }

    override fun cancel() = notifier.cancel()
}
