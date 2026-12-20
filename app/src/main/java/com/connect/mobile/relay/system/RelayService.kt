package com.connect.mobile.relay.system

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import com.connect.mobile.AppContainer
import com.connect.mobile.ConnectApplication
import com.connect.mobile.relay.RelayServiceAction
import com.connect.mobile.relay.RelayServiceCommand
import com.connect.mobile.relay.RelayServiceLifecycle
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
 * isteyince motoru [RelayRunner.attach] ile servis kapsamında başlatır, durdurulunca bırakır (politika S6-4,
 * DefaultRelayController).
 *
 * - İzin yoksa (OSP-87 L2 deseni) API 34 altında önce startForeground, sonra durur; 34+'da startForeground
 *   çağırmadan durur (yoksa SecurityException).
 * - Arada gelen stop: runner istenmiyor → servis kendini durdurur. Yapışkan yeniden başlatma (null intent):
 *   denetleyiciye sorulur (OSP-103); koşullar uygunsa ön plana geçip motoru bağlar, değilse sessizce durur.
 *   Kararların hepsi saf [RelayServiceLifecycle]'dadır (review R1/R2/R5; JVM testli).
 * - Motor olayları başlık düzeyinde logcat'e de yazılır (debug); kalıcı günlük relay_log.jsonl'dir.
 */
class RelayService : Service() {

    private var scope: CoroutineScope? = null
    private var eventLog: Job? = null
    private var lifecycle: RelayServiceLifecycle? = null
    private var instance = 0

    override fun onBind(intent: Intent?): IBinder? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun onCreate() {
        super.onCreate()
        alive = true
        // Motor CPU işidir: ana iş parçacığında değil, tek iş parçacıklı sırayla çalışır.
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
        val lifecycle = (application as ConnectApplication).container.relayRunner.serviceLifecycle
        this.lifecycle = lifecycle
        instance = lifecycle.onCreate()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val container = (application as ConnectApplication).container
        val lifecycle = container.relayRunner.serviceLifecycle
        val notifications = RelayNotifications(this).also { it.ensureChannel() }
        val command = when (intent?.action) {
            null -> RelayServiceCommand.STICKY_RESTART
            ACTION_STOP -> RelayServiceCommand.STOP
            else -> RelayServiceCommand.START
        }
        when (lifecycle.onStartCommand(command, RelayServiceGate.bluetoothGranted(this), Build.VERSION.SDK_INT)) {
            RelayServiceAction.STOP_QUIETLY -> return stopFor(startId)
            RelayServiceAction.FOREGROUND_THEN_STOP -> {
                // startForegroundService sözleşmesi: durmadan önce startForeground (review R1/R5).
                enterForeground(notifications.foreground())
                return stopFor(startId)
            }
            RelayServiceAction.ASK_CONTROLLER -> {
                askController(container, startId)
                return START_STICKY
            }
            RelayServiceAction.FOREGROUND_THEN_RUN -> Unit
        }
        return runInForeground(container, startId)
    }

    /** Cevap ana iş parçacığında işlenir ki onStartCommand/onDestroy ile araya girmesin; servis ölürse iş iptal olur. */
    private fun askController(container: AppContainer, startId: Int) {
        scope?.launch(Dispatchers.Main.immediate) {
            if (container.relayController.onServiceRestarted()) {
                runInForeground(container, startId)
            } else {
                // Ön plana hiç geçilmedi; arada gelen START'ın bildirimine dokunulmaz.
                stopSelf(startId)
            }
        }
    }

    private fun runInForeground(container: AppContainer, startId: Int): Int {
        val runner = container.relayRunner
        val lifecycle = runner.serviceLifecycle
        val notifications = RelayNotifications(this)
        if (!enterForeground(notifications.foreground())) {
            lifecycle.onForegroundFailed()
            return stopFor(startId)
        }
        val serviceScope = scope ?: return stopFor(startId)
        if (eventLog == null) {
            // Abonelik attach'tan ÖNCE ve hemen (UNDISPATCHED) kurulur ki ilk olaylar kaçmasın.
            val log = container.log
            eventLog = serviceScope.launch(start = CoroutineStart.UNDISPATCHED) {
                runner.events.collect { log.debug(it.logLine()) }
            }
        }
        // Arada durdurma istendiyse attach false.
        if (!runner.attach(serviceScope)) return stopFor(startId)
        return START_STICKY
    }

    override fun onDestroy() {
        // Review R2: yalnızca bu örnek temizlenir. Runner'ın "istenen" bilgisine dokunulmaz; bu örneğin motor işi
        // kendi kapsamıyla birlikte iptal olur.
        scope?.cancel()
        scope = null
        eventLog = null
        lifecycle?.onDestroy(instance)
        removeForeground()
        alive = false
        super.onDestroy()
    }

    /**
     * Bildirimi kaldırır ve YALNIZCA bu komut en son komutsa durur (stopSelf(startId)): arada yeni bir START
     * kuyruktaysa servis kalır ve o komut karar verir.
     */
    private fun stopFor(startId: Int): Int {
        removeForeground()
        stopSelf(startId)
        return START_NOT_STICKY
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
