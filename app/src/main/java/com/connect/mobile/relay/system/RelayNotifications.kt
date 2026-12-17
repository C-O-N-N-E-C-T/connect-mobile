package com.connect.mobile.relay.system

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.connect.mobile.MainActivity
import com.connect.mobile.R

/**
 * OSP-102 (S6-3, AC-S6-3.7): aktarıcı ön plan servisinin bildirim kanalı (`relay_service`, düşük önem) ve kalıcı
 * bildirimi (kimlik 9103). Metinler strings_relay.xml'den; sessionId ya da kurbanın hiçbir verisi yoktur.
 * Dokununca MainActivity açılır (Q11: aktarıcı ekranına doğrudan bağlantı yok).
 */
class RelayNotifications(context: Context) {
    private val context = context.applicationContext
    private val manager: NotificationManager = this.context.getSystemService(NotificationManager::class.java)

    fun ensureChannel() {
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.relay_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
    }

    fun foreground(): Notification = NotificationCompat.Builder(context, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_relay)
        .setContentTitle(context.getString(R.string.relay_notification_title))
        .setContentText(context.getString(R.string.relay_notification_text))
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setShowWhen(false)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .setContentIntent(openApp())
        .build()

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        context,
        NOTIFICATION_ID,
        Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        const val CHANNEL_ID = "relay_service"
        const val NOTIFICATION_ID = 9103
    }
}
