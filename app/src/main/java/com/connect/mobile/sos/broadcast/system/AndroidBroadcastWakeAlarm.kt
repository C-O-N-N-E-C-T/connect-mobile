package com.connect.mobile.sos.broadcast.system

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.connect.mobile.sos.broadcast.BroadcastWakeAlarm
import com.connect.mobile.util.AppLogger

/**
 * OSP-88 Q3 takibi (§12.5): kalp atışı/evre zamanlayıcısını derin Doze'da uyandıran tek, kesin olmayan alarm.
 *
 * - `AlarmManager.setAndAllowWhileIdle(ELAPSED_REALTIME_WAKEUP, …)`: kesin alarm API'si değil, izin gerekmez
 *   (SCHEDULE_EXACT_ALARM yalnızca kesin alarmlar içindir; AlarmManager belgesi). Manifest değişmez (K7).
 * - Android bu alarmları uygulama başına kısar: normalde ~1 dk'da bir, düşük güç boştayken "ör. 15 dk"
 *   (AlarmManager belgesi), Doze sayfasına göre 9 dk'da bir [cihazda doğrulanacak]. Tetik zamanından önce asla
 *   çalmaz. Teslimde uygulama ~10 sn geçici güç muafiyeti listesine alınır (AlarmManager belgesi); bu sürede
 *   alınan kilit (yayıncının ≤ 10 sn kilidi) çalışır.
 * - Alıcı yalnızca çalışma anında kaydedilir (`RECEIVER_NOT_EXPORTED`, özel eylem), manifestte yoktur. İlk
 *   [schedule]'da kaydedilir, [cancel]'da kaldırılır. PendingIntent paketle sınırlı ve değişmezdir; aynı
 *   PendingIntent ile yeni alarm öncekinin yerini alır (`set` belgesi: filterEquals).
 * - [schedule] ve [cancel] yayıncının aktöründen çağrılır; `onReceive` ana iş parçacığında yalnızca geri çağrıyı
 *   çağırır (kilit + kanal). Hiçbir istisna dışarı çıkmaz.
 */
class AndroidBroadcastWakeAlarm(context: Context, private val log: AppLogger) : BroadcastWakeAlarm {
    private val appContext = context.applicationContext
    private val lock = Any()

    @Volatile private var onWake: (() -> Unit)? = null
    private var registered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != ACTION) return
            try {
                onWake?.invoke()
            } catch (e: RuntimeException) {
                log.debug("sos broadcast alarm receive failed: ${e.javaClass.simpleName}")
            }
        }
    }

    private val pendingIntent: PendingIntent by lazy {
        PendingIntent.getBroadcast(
            appContext,
            REQUEST_CODE,
            Intent(ACTION).setPackage(appContext.packageName),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    override fun schedule(atElapsedMs: Long, onWake: () -> Unit) {
        synchronized(lock) {
            this.onWake = onWake
            try {
                if (!registered) {
                    ContextCompat.registerReceiver(appContext, receiver, IntentFilter(ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
                    registered = true
                }
                val alarms = appContext.getSystemService(AlarmManager::class.java) ?: run {
                    log.debug("sos broadcast alarm unavailable")
                    return
                }
                alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, atElapsedMs, pendingIntent)
            } catch (e: RuntimeException) {
                // SecurityException (ör. OEM alarm sınırı) dahil: alarm yoksa elapsedRealtime sayacı yine çalışır.
                log.debug("sos broadcast alarm schedule failed: ${e.javaClass.simpleName}")
            }
        }
    }

    override fun cancel() {
        synchronized(lock) {
            onWake = null
            try {
                appContext.getSystemService(AlarmManager::class.java)?.cancel(pendingIntent)
            } catch (e: RuntimeException) {
                log.debug("sos broadcast alarm cancel failed: ${e.javaClass.simpleName}")
            }
            if (registered) {
                registered = false
                try {
                    appContext.unregisterReceiver(receiver)
                } catch (e: RuntimeException) {
                    // Zaten kaldırılmış.
                    log.debug("sos broadcast alarm unregister failed: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    private companion object {
        /** Uygulamaya özel eylem; alıcı dışa açık değildir. */
        const val ACTION = "com.connect.mobile.sos.broadcast.ALARM_WAKE"
        const val REQUEST_CODE = 0x0588
    }
}
