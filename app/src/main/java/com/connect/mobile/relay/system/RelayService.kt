package com.connect.mobile.relay.system

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import com.connect.mobile.ConnectApplication
import com.connect.mobile.relay.RelayRunner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * OSP-102 (S6-3, K10, AC-S6-3.6/3.7): aktarıcının kendi ön plan servisi (`connectedDevice`, exported=false,
 * bildirim 9103 / `relay_service`). Ne zaman çalışacağına karar vermez: başlatıcı ([AndroidRelayServiceLauncher])
 * isteyince motoru [RelayRunner.attach] ile servis kapsamında başlatır, durdurulunca bırakır (politika S6-4).
 *
 * - İzin yoksa (OSP-87 L2 deseni) API 34 altında önce startForeground, sonra durur; 34+'da startForeground
 *   çağırmadan durur (yoksa SecurityException).
 * - Yapışkan yeniden başlatma (null intent) ya da arada gelen stop: runner istenmiyor → servis kendini durdurur
 *   (S6-4 burada denetleyiciye sormayı ekleyecek).
 * - S6-4'ün relay_log.jsonl'i gelene kadar motor olayları başlık düzeyinde logcat'e yazılır.
 */
class RelayService : Service() {

    private var scope: CoroutineScope? = null
    private var eventLog: Job? = null
    private var runner: RelayRunner? = null

    override fun onBind(intent: Intent?): IBinder? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun onCreate() {
        super.onCreate()
        alive = true
        // Motor CPU işidir: ana iş parçacığında değil, tek iş parçacıklı sırayla çalışır.
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val container = (application as ConnectApplication).container
        val runner = container.relayRunner.also { this.runner = it }
        val notifications = RelayNotifications(this).also { it.ensureChannel() }

        if (intent?.action == ACTION_STOP) {
            runner.detach()
            removeForeground()
            stopSelf()
            return START_NOT_STICKY
        }
        if (!RelayServiceGate.bluetoothGranted(this)) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) enterForeground(notifications.foreground())
            runner.detach()
            stopSelf()
            return START_NOT_STICKY
        }
        if (!enterForeground(notifications.foreground())) {
            runner.detach()
            stopSelf()
            return START_NOT_STICKY
        }
        val serviceScope = scope ?: run {
            stopSelf()
            return START_NOT_STICKY
        }
        if (eventLog == null) {
            // Abonelik attach'tan ÖNCE ve hemen (UNDISPATCHED) kurulur ki ilk olaylar kaçmasın.
            val log = container.log
            eventLog = serviceScope.launch(start = CoroutineStart.UNDISPATCHED) {
                runner.events.collect { log.debug(it.logLine()) }
            }
        }
        // Yapışkan yeniden başlatma ya da gelmeden iptal edilmiş başlatma: attach false.
        if (!runner.attach(serviceScope)) {
            removeForeground()
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        runner?.detach()
        scope?.cancel()
        scope = null
        eventLog = null
        removeForeground()
        alive = false
        super.onDestroy()
    }

    private fun enterForeground(notification: Notification): Boolean = try {
        ServiceCompat.startForeground(this, RelayNotifications.NOTIFICATION_ID, notification, foregroundServiceType())
        true
    } catch (_: IllegalStateException) {
        false // API 31+ ForegroundServiceStartNotAllowedException
    } catch (_: SecurityException) {
        false
    }

    private fun removeForeground() {
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (_: RuntimeException) {
            // Ön planda değilse ya da sistem reddederse sessizce geç.
        }
    }

    private fun foregroundServiceType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0

    companion object {
        const val ACTION_START = "com.connect.mobile.relay.action.START"
        const val ACTION_STOP = "com.connect.mobile.relay.action.STOP"

        /** Servis yaşıyor mu (onCreate … onDestroy); T-3.13 "servis yok edildi" denetimi için. */
        @Volatile
        var alive: Boolean = false
            private set

        /** Açık (explicit) intent; servis dışa kapalı olduğundan eylemler yalnızca uygulama içinden gelir. */
        fun intent(context: Context, action: String): Intent =
            Intent(context, RelayService::class.java).setAction(action)
    }
}
