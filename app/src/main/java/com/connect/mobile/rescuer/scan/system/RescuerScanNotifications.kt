package com.connect.mobile.rescuer.scan.system

import android.Manifest
import android.app.Notification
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
import com.connect.mobile.MainActivity
import com.connect.mobile.R
import com.connect.mobile.rescuer.scan.RescuerScanError
import com.connect.mobile.rescuer.scan.RescuerScanState

/**
 * OSP-89: Kurtarıcı BLE tarama ön plan servisinin bildirim kanalı (`rescuer_scan`) ve
 * kalıcı servis bildirimi (kimlik `9301`). Sağlık verisi veya sessionId içermez.
 */
class RescuerScanNotifications(context: Context) {
    private val context = context.applicationContext
    private val manager: NotificationManager = this.context.getSystemService(NotificationManager::class.java)

    fun ensureChannel() {
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.rescuer_scan_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = context.getString(R.string.rescuer_scan_channel_description)
                },
            )
        }
    }

    fun foreground(state: RescuerScanState): Notification {
        val textRes = when (state) {
            is RescuerScanState.Scanning -> R.string.rescuer_scan_fgs_text_scanning
            is RescuerScanState.Error -> when (state.reason) {
                RescuerScanError.BLUETOOTH_OFF -> R.string.rescuer_scan_fgs_text_waiting_bt
                else -> R.string.rescuer_scan_fgs_text_checking
            }
            RescuerScanState.Idle -> R.string.rescuer_scan_fgs_text_checking
        }
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(context.getString(R.string.rescuer_scan_fgs_title))
            .setContentText(context.getString(textRes))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openApp())
            .build()
    }

    fun updateForeground(state: RescuerScanState) {
        if (canPost()) {
            try {
                manager.notify(NOTIFICATION_ID, foreground(state))
            } catch (_: SecurityException) {
                // İzin kullanıcı tarafından sonradan kaldırılmışsa sessizce geç.
            }
        }
    }

    private fun canPost(): Boolean {
        val runtimeGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (!runtimeGranted) return false
        return try {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        context,
        NOTIFICATION_ID,
        Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        const val CHANNEL_ID = "rescuer_scan"
        const val NOTIFICATION_ID = 9301
    }
}
