package com.connect.mobile.sos.trigger

import android.app.Notification
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.connect.mobile.ConnectApplication
import com.connect.mobile.sos.SosEvent
import com.connect.mobile.sos.TriggerSource

/**
 * OSP-90 (`FR-V-07`, `AC-22`): Katı beyaz listeli resmi deprem bildirimi dinleyicisi.
 *
 * - Yalnızca doğrulanmış resmi paket adlarını (`tr.gov.icisleri.afad`,
 *   `io.crossplatform.afad.deprem`, `edu.boun.rasathane`), `com.google.android.gms`
 *   deprem kanallarını ve debug derlemede `com.android.shell` (`connect_test_earthquake`)
 *   etiketini dinler.
 * - Gizlilik (`AC-22`): Başka uygulamaların bildirimleri ilk satırda atlanır; bildirim
 *   başlığı, metni veya ekstra içerikleri (`EXTRA_TITLE`, `EXTRA_TEXT`, `EXTRA_BIG_TEXT`)
 *   hiçbir koşulda okunmaz, saklanmaz veya loglanmaz.
 */
class EarthquakeNotificationListener : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        try {
            val status = sbn ?: return
            val pkg = status.packageName ?: return
            val app = application as? ConnectApplication ?: return
            val filter = app.container.earthquakeNotificationFilter
            if (!filter.isCandidatePackage(pkg)) return

            val notification = status.notification ?: return
            val isGroupSummary = (notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0
            val isOngoing = status.isOngoing ||
                (notification.flags and Notification.FLAG_ONGOING_EVENT) != 0

            val meta = NotificationMetadata(
                packageName = pkg,
                channelId = notification.channelId,
                tag = status.tag,
                key = status.key,
                isOngoing = isOngoing,
                isGroupSummary = isGroupSummary,
            )

            val result = filter.evaluate(meta, SystemClock.elapsedRealtime())
            if (result is NotificationFilterResult.Accepted) {
                app.container.log.debug("OSP-90 notification trigger accepted: ${result.match.name}")
                app.container.sosController.send(SosEvent.Trigger(TriggerSource.NOTIFICATION))
            }
        } catch (_: RuntimeException) {
            // OEM bildirim servisi veya Binder hatası uygulamayı çökertmemeli.
        }
    }
}
