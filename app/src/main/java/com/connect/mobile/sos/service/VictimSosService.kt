package com.connect.mobile.sos.service

import android.app.Notification
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import com.connect.mobile.ConnectApplication
import com.connect.mobile.readiness.GatePurpose
import com.connect.mobile.readiness.GateResult
import com.connect.mobile.sos.SosState
import com.connect.mobile.sos.trigger.ShakeMonitorPort
import com.connect.mobile.sos.standby.HostLiveness
import com.connect.mobile.sos.standby.HostStart
import com.connect.mobile.sos.standby.SelfCheckRules
import com.connect.mobile.sos.standby.StandbySosController
import com.connect.mobile.sos.standby.system.StandbyNotifications
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * OSP-87 (#4, §3.6): afetzede nöbetçi ön plan servisi (foregroundServiceType="connectedDevice", START_STICKY).
 *
 * Durum makinesinin sahibi süreç boyunca yaşayan [StandbySosController]'dır (D1); bu servis yalnızca süreci
 * ön planda canlı tutar ve kalıcı bildirimi gösterir. Denetleyici servisi `StandbyHost` ile başlatır ve
 * durdurur; geri sayım zamanlayıcısı denetleyicinin kapsamında çalışır.
 *
 * Her `onStartCommand`'da (açık başlatma ya da `null` intent ile sticky yeniden başlatma) `SERVICE_START`
 * kapısı yeniden çalışır: engelliyse D8 denetleyiciye bildirilir ve servis durur (çökme yok). Uyarıyı
 * denetleyici yalnızca durum Off değilse gösterir.
 *
 * Review H1: durum Off görünüyorsa hemen durmaz; geri yükleme (D2 süresi dolmuş geç okuma dahil) bitene kadar
 * bekler ve ancak durum hâlâ Off ise kendini durdurur (kullanıcı nöbeti kapattıktan sonra gelen sticky
 * yeniden başlatma). Review L2: mümkün olduğunda `startForeground` her zaman durmadan önce çağrılır.
 *
 * Bildirimde eylem düğmesi yoktur (D21); `onTaskRemoved` yoktur, yani son uygulamalardan kaydırmak nöbeti
 * durdurmaz.
 *
 * OSP-88: BLE yayını BleSosBroadcaster'dadır (SosBroadcaster üzerinden).
 */
class VictimSosService : Service() {
    private var scope: CoroutineScope? = null
    private var stateUpdates: Job? = null
    private var shakeMonitorJob: Job? = null
    private var activeShakeMonitor: ShakeMonitorPort? = null
    private var instance = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = liveness.onCreate()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        liveness.onStartCommand()
        val container = (application as ConnectApplication).container
        val controller = container.sosController as? StandbySosController
        val state = container.sosController.state
        val notifications = StandbyNotifications(this).also { it.ensureChannels() }

        val gate = container.standbyReadiness.check(GatePurpose.SERVICE_START)
        if (gate is GateResult.Blocked) {
            // Review L2: 34 öncesinde connectedDevice izin ön koşulu yoktur; önce ön plana geçip sonra durulur.
            // 34+'da izinsiz startForeground SecurityException atar: kapı önce, durma sonra (cihazda doğrulanır).
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                enterForeground(notifications.foreground(SosState.Off))
            }
            controller?.onHostStartFailed(HostStart.Blocked(gate.missing))
            stopNow()
            return START_STICKY
        }
        val failure = enterForeground(notifications.foreground(state.value))
        if (failure != null) {
            controller?.onHostStartFailed(failure)
            stopNow()
            return START_STICKY
        }
        controller?.onHostStarted()
        // OSP-103: süreç arka planda yeniden doğduysa aktarıcı denetleyicisi de kurulur ve açık bırakılmışsa devam eder.
        container.relayController
        // Review M3: servis yalnızca kendi giderdiği D8 nedenlerini kaldırır; diğer uyarılar kalır.
        notifications.update(SelfCheckRules::onHostStarted)

        // Review H1 + N10: "durum Off mu?" kararını tek yazar verir, D2 geç okuması dahil geri yüklemeden sonra;
        // Off ise denetleyici host'u (bu servisi) durdurur. Karar ile durdurma arasında geçiş araya giremez.
        if (controller != null) controller.stopHostIfOff() else if (state.value == SosState.Off) stopNow()
        if (stateUpdates == null) {
            stateUpdates = scope?.launch {
                state.collect { if (it != SosState.Off) notifications.updateForeground(it) }
            }
        }
        // OSP-90 (#5): ivmeölçer yalnızca Standby durumunda kayıtlı kalır; Off/Countdown/SosActive'de serbest bırakılır.
        if (shakeMonitorJob == null) {
            val monitor = container.shakeMonitor
            activeShakeMonitor = monitor
            shakeMonitorJob = scope?.launch {
                state
                    .map { it == SosState.Standby }
                    .distinctUntilChanged()
                    .collect { inStandby ->
                        if (inStandby) monitor.start() else monitor.stop()
                    }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        activeShakeMonitor?.stop()
        activeShakeMonitor = null
        shakeMonitorJob = null
        liveness.onDestroy(instance)
        scope?.cancel()
        scope = null
        stateUpdates = null
        super.onDestroy()
    }

    /** `startForeground`; başarısızsa D8 sonucu döner (çökme yok). */
    private fun enterForeground(notification: Notification): HostStart? = try {
        ServiceCompat.startForeground(
            this,
            StandbyNotifications.SERVICE_NOTIFICATION_ID,
            notification,
            foregroundServiceType(),
        )
        null
    } catch (e: IllegalStateException) {
        // API 31+ ForegroundServiceStartNotAllowedException (bir IllegalStateException).
        HostStart.NotAllowed(e.javaClass.simpleName)
    } catch (e: SecurityException) {
        // API 34+: connectedDevice ön koşulu (BT izni) kapıdan sonra geri alındıysa.
        HostStart.NotAllowed(e.javaClass.simpleName)
    }

    private fun stopNow() {
        liveness.onStopRequested()
        stopSelf()
    }

    /** API 29+ tür bildirilir (34+'da zorunlu); 26–28'de tür yoktur. */
    private fun foregroundServiceType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0

    companion object {
        /** Servisin bu süreçteki yaşam durumu; `StandbyHost.isRunning()`'in tek kaynağı (süreç ölünce sıfır). */
        val liveness = HostLiveness()
    }
}
