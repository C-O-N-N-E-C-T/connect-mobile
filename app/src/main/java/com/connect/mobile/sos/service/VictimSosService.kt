package com.connect.mobile.sos.service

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
import com.connect.mobile.sos.standby.HostStart
import com.connect.mobile.sos.standby.SelfCheckRules
import com.connect.mobile.sos.standby.StandbySosController
import com.connect.mobile.sos.standby.system.StandbyNotifications
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * OSP-87 (#4, §3.6): afetzede nöbetçi ön plan servisi (foregroundServiceType="connectedDevice", START_STICKY).
 *
 * Durum makinesinin sahibi süreç boyunca yaşayan [StandbySosController]'dır (D1); bu servis yalnızca süreci
 * ön planda canlı tutar ve kalıcı bildirimi gösterir. Denetleyici servisi `StandbyHost` ile başlatır ve
 * durdurur; geri sayım zamanlayıcısı denetleyicinin kapsamında çalışır.
 *
 * Her `onStartCommand`'da (açık başlatma ya da `null` intent ile sticky yeniden başlatma) `SERVICE_START`
 * kapısı yeniden çalışır: engelliyse `startForeground` çağrılmadan durur ve D8 uygulanır (çökme yok).
 * Durum Off ise (kullanıcı nöbeti kapattıktan sonra gelen sticky yeniden başlatma) kendini durdurur.
 * Bildirimde eylem düğmesi yoktur (D21); `onTaskRemoved` yoktur, yani son uygulamalardan kaydırmak nöbeti
 * durdurmaz.
 *
 * TODO(#9): Eren — SosActive'de AdvertisingSet ile SosCodec.encodeManufacturerData yayını (OSP-88,
 * `SosBroadcaster` arayüzü üzerinden).
 */
class VictimSosService : Service() {
    private var scope: CoroutineScope? = null
    private var stateUpdates: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running.set(true)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val container = (application as ConnectApplication).container
        val controller = container.sosController as? StandbySosController
        val notifications = StandbyNotifications(this).also { it.ensureChannels() }

        val gate = container.standbyReadiness.check(GatePurpose.SERVICE_START)
        if (gate is GateResult.Blocked) {
            stopAfterFailure(controller, notifications, HostStart.Blocked(gate.missing))
            return START_STICKY
        }
        try {
            ServiceCompat.startForeground(
                this,
                StandbyNotifications.SERVICE_NOTIFICATION_ID,
                notifications.foreground(container.sosController.state.value),
                foregroundServiceType(),
            )
        } catch (e: IllegalStateException) {
            // API 31+ ForegroundServiceStartNotAllowedException (bir IllegalStateException).
            stopAfterFailure(controller, notifications, HostStart.NotAllowed(e.javaClass.simpleName))
            return START_STICKY
        } catch (e: SecurityException) {
            // API 34+: connectedDevice ön koşulu (BT izni) kapıdan sonra geri alındıysa.
            stopAfterFailure(controller, notifications, HostStart.NotAllowed(e.javaClass.simpleName))
            return START_STICKY
        }
        controller?.onHostStarted()

        val state = container.sosController.state
        if (state.value == SosState.Off) {
            stopSelf()
            return START_STICKY
        }
        notifications.clearHealthAlert()
        if (stateUpdates == null) {
            stateUpdates = scope?.launch {
                state.collect { if (it != SosState.Off) notifications.updateForeground(it) }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running.set(false)
        scope?.cancel()
        scope = null
        stateUpdates = null
        super.onDestroy()
    }

    /** API 29+ tür bildirilir (34+'da zorunlu); 26–28'de tür yoktur. */
    private fun foregroundServiceType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0

    /** D8: denetleyiciye bildir, tek sağlık uyarısını göster, `startForeground` olmadan dur. */
    private fun stopAfterFailure(
        controller: StandbySosController?,
        notifications: StandbyNotifications,
        result: HostStart,
    ) {
        controller?.onHostStartFailed(result)
        notifications.showHealthAlert(SelfCheckRules.reasonsFor(result))
        stopSelf()
    }

    companion object {
        /** Servis bu süreçte çalışıyor mu; `StandbyHost.isRunning()`'in tek kaynağı (süreç ölünce false). */
        val running = AtomicBoolean(false)
    }
}
