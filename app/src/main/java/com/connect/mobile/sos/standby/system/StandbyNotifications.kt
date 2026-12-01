package com.connect.mobile.sos.standby.system

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.connect.mobile.MainActivity
import com.connect.mobile.R
import com.connect.mobile.sos.SosState
import com.connect.mobile.sos.standby.HealthAlertAction
import com.connect.mobile.sos.standby.SelfCheckReason

/**
 * OSP-87 (#4, D15, D21): nöbet bildirimleri.
 * - 9101 `standby_service` (LOW): ön plan servisinin kalıcı bildirimi; eylem düğmesi YOK (D21: tek
 *   dokunuşla durdurma OSP-92'nin basılı tutarak durdurma korumasını atlardı), dokununca uygulama açılır.
 * - 9102 `standby_health` (HIGH): öz denetim ve servis başlatma hatası (D8) uyarısı; tek, güncellenebilir.
 * Bildirimlerde sağlık verisi, sessionId vb. yoktur.
 */
class StandbyNotifications(context: Context) {
    private val context = context.applicationContext
    private val manager: NotificationManager = this.context.getSystemService(NotificationManager::class.java)

    fun ensureChannels() {
        if (manager.getNotificationChannel(SERVICE_CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    SERVICE_CHANNEL_ID,
                    context.getString(R.string.standby_service_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply { description = context.getString(R.string.standby_service_channel_description) },
            )
        }
        if (manager.getNotificationChannel(HEALTH_CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    HEALTH_CHANNEL_ID,
                    context.getString(R.string.standby_health_channel_name),
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply { description = context.getString(R.string.standby_health_channel_description) },
            )
        }
    }

    /** Ön plan servisinin bildirimi (durum türüne göre metin). */
    fun foreground(state: SosState): Notification {
        val (title, text) = when (state) {
            is SosState.Countdown -> R.string.standby_fgs_title_countdown to R.string.standby_fgs_text_countdown
            is SosState.SosActive -> R.string.standby_fgs_title_active to R.string.standby_fgs_text_active
            SosState.Standby -> R.string.standby_fgs_title_standby to R.string.standby_fgs_text_standby
            // Review N4: Off'ta (geri yükleme bitmeden ya da hemen durmadan önce) "nöbet açık" yazılmaz.
            SosState.Off -> R.string.standby_fgs_title_checking to R.string.standby_fgs_text_checking
        }
        return NotificationCompat.Builder(context, SERVICE_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(context.getString(title))
            .setContentText(context.getString(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openApp(SERVICE_NOTIFICATION_ID))
            .build()
    }

    /** Servis çalışırken kalıcı bildirimi günceller (izin yoksa sessizce geçer). */
    fun updateForeground(state: SosState) {
        if (canPost()) manager.notify(SERVICE_NOTIFICATION_ID, foreground(state))
    }

    /** D13/D8: tek uyarıyı gösterir ya da günceller; nedenler bildirimde saklanır (yineleme önleme). */
    fun showHealthAlert(reasons: Set<SelfCheckReason>) {
        if (reasons.isEmpty() || !canPost()) return
        ensureChannels()
        val lines = SelfCheckReason.entries.filter { it in reasons }.map { context.getString(reasonText(it)) } +
            context.getString(R.string.standby_health_open_app)
        val notification = NotificationCompat.Builder(context, HEALTH_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle(context.getString(R.string.standby_health_title))
            .setContentText(lines.first())
            .setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n")))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setAutoCancel(true)
            .setContentIntent(openApp(HEALTH_NOTIFICATION_ID))
            .addExtras(Bundle().apply { putString(EXTRA_REASONS, encode(reasons)) })
            .build()
        manager.notify(HEALTH_NOTIFICATION_ID, notification)
    }

    fun clearHealthAlert() {
        manager.cancel(HEALTH_NOTIFICATION_ID)
    }

    /**
     * Review N11: tek `standby_health` bildiriminin oku-karar ver-yaz adımı süreç genelinde tek kilit altında
     * (aktör, servis ve öz denetim işçisi farklı iş parçacıklarından günceller; bir neden kaybolmasın).
     */
    fun update(decide: (Set<SelfCheckReason>?) -> HealthAlertAction) {
        synchronized(HEALTH_LOCK) { apply(decide(currentHealthReasons())) }
    }

    /** Saf kuralların ([com.connect.mobile.sos.standby.SelfCheckRules]) kararını uygular. */
    private fun apply(action: HealthAlertAction) {
        when (action) {
            is HealthAlertAction.Post -> showHealthAlert(action.reasons)
            HealthAlertAction.Clear -> clearHealthAlert()
            HealthAlertAction.Keep -> Unit
        }
    }

    /** Şu an gösterilen uyarının nedenleri; uyarı yoksa (ya da kullanıcı kapattıysa) null. */
    fun currentHealthReasons(): Set<SelfCheckReason>? = try {
        manager.activeNotifications
            .firstOrNull { it.id == HEALTH_NOTIFICATION_ID }
            ?.notification?.extras?.getString(EXTRA_REASONS)
            ?.let(::decode)
    } catch (e: RuntimeException) {
        null
    }

    private fun canPost(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    private fun openApp(requestCode: Int): PendingIntent = PendingIntent.getActivity(
        context,
        requestCode,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        const val SERVICE_CHANNEL_ID = "standby_service"
        const val HEALTH_CHANNEL_ID = "standby_health"
        const val SERVICE_NOTIFICATION_ID = 9101
        const val HEALTH_NOTIFICATION_ID = 9102
        private val HEALTH_LOCK = Any()
        private const val EXTRA_REASONS = "com.connect.mobile.standby.HEALTH_REASONS"

        @StringRes
        fun reasonText(reason: SelfCheckReason): Int = when (reason) {
            SelfCheckReason.SERVICE_STOPPED -> R.string.standby_health_reason_service_stopped
            SelfCheckReason.BT_PERMISSION -> R.string.standby_health_reason_bt_permission
            SelfCheckReason.BT_RADIO_OFF -> R.string.standby_health_reason_bt_radio_off
            SelfCheckReason.NOTIFICATIONS -> R.string.standby_health_reason_notifications
            SelfCheckReason.ADVERTISER_UNSUPPORTED -> R.string.standby_health_reason_advertiser_unsupported
            SelfCheckReason.BATTERY_EXEMPTION_REVOKED -> R.string.standby_health_reason_battery
        }

        private fun encode(reasons: Set<SelfCheckReason>): String =
            SelfCheckReason.entries.filter { it in reasons }.joinToString(",") { it.name }

        private fun decode(value: String): Set<SelfCheckReason> =
            value.split(',').mapNotNullTo(linkedSetOf()) { name -> SelfCheckReason.entries.firstOrNull { it.name == name } }
    }
}
