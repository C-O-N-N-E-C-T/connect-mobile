package com.connect.mobile.ui.sos

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import android.app.Notification
import com.connect.mobile.R

/**
 * OSP-92 (#7, AC): kilit ekranı uyarısını gönderir. Tam ekran intent kullanılabiliyorsa onu, değilse
 * yüksek öncelikli bildirimi kullanır. Çağrı yeri #4 nöbetçi servisidir; bu sınıf yalnızca gönderimi yapar.
 */
class SosAlertNotifier(private val context: Context) {

    private val notifications: NotificationManager =
        context.getSystemService(NotificationManager::class.java)

    /**
     * Uyarıyı gösterir. Bildirim izni yoksa (Android 13+) hiçbir şey göstermez ve null döner.
     * Aksi halde kullanılan gösterim biçimini döner.
     */
    fun show(): SosAlertDelivery? {
        if (!canPostNotifications()) return null
        ensureChannel()

        val delivery = chooseSosAlertDelivery(
            sdkInt = Build.VERSION.SDK_INT,
            canUseFullScreenIntent = canUseFullScreenIntent(),
        )
        val pendingIntent = PendingIntent.getActivity(
            context,
            REQUEST_CODE,
            Intent(context, SosAlertActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(context.getString(R.string.sos_alert_notification_title))
            .setContentText(context.getString(R.string.sos_alert_notification_text))
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setOngoing(true)
            .setAutoCancel(false)
            .setContentIntent(pendingIntent)
        if (delivery == SosAlertDelivery.FULL_SCREEN_INTENT) {
            builder.setFullScreenIntent(pendingIntent, true)
        }
        notifications.notify(NOTIFICATION_ID, builder.build())
        return delivery
    }

    /** SOS bittiğinde ya da kullanıcı yanıt verdiğinde uyarıyı kaldırır. */
    fun cancel() {
        NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
    }

    private fun canPostNotifications(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    /** Android 14+: tam ekran intent izni kullanıcı tarafından kapatılmış olabilir. */
    private fun canUseFullScreenIntent(): Boolean =
        Build.VERSION.SDK_INT < FULL_SCREEN_INTENT_RUNTIME_SDK || notifications.canUseFullScreenIntent()

    private fun ensureChannel() {
        if (notifications.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.sos_alert_channel_name),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        notifications.createNotificationChannel(channel)
    }

    companion object {
        const val CHANNEL_ID = "sos_alerts"
        const val NOTIFICATION_ID = 9201
        private const val REQUEST_CODE = 9201
    }
}
