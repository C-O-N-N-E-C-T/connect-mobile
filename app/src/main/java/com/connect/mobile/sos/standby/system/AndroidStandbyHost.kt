package com.connect.mobile.sos.standby.system

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.connect.mobile.readiness.GatePurpose
import com.connect.mobile.readiness.GateResult
import com.connect.mobile.readiness.StandbyReadiness
import com.connect.mobile.sos.service.VictimSosService
import com.connect.mobile.sos.standby.HostStart
import com.connect.mobile.sos.standby.StandbyHost

/**
 * OSP-87 (#4, §3.6, D8): nöbetçi ön plan servisini başlatır/durdurur.
 *
 * `startForegroundService`'ten ÖNCE `SERVICE_START` kapısı çalışır (Android 14+'da BT izni olmadan
 * `connectedDevice` servisi `startForeground`'da SecurityException atar). Arka plandan başlatma yasağı
 * (API 31+ ForegroundServiceStartNotAllowedException, bir IllegalStateException) ve SecurityException
 * yakalanır ve [HostStart.NotAllowed] olur; hiçbiri uygulamayı çökertmez. Uyarıyı (D8) denetleyici
 * [com.connect.mobile.sos.standby.HealthAlerts] ile gösterir: yalnızca Off olmayan durumda.
 *
 * Review L1/L2: yaşam durumu [VictimSosService.liveness]'tadır. Durdurma bekleyen servis yeniden kullanılmaz;
 * başlatma beklerken `stopService` çağrılmaz (servis `startForeground`'dan sonra Off görüp kendini durdurur).
 */
class AndroidStandbyHost(context: Context, private val readiness: StandbyReadiness) : StandbyHost {
    private val context = context.applicationContext
    private val liveness get() = VictimSosService.liveness

    override fun ensureRunning(): HostStart {
        if (liveness.isRunning()) return HostStart.Started
        return when (val gate = readiness.check(GatePurpose.SERVICE_START)) {
            is GateResult.Blocked -> HostStart.Blocked(gate.missing)
            GateResult.Allowed -> try {
                liveness.onStartRequested()
                ContextCompat.startForegroundService(context, Intent(context, VictimSosService::class.java))
                HostStart.Started
            } catch (e: IllegalStateException) {
                liveness.onStartFailed()
                HostStart.NotAllowed(e.javaClass.simpleName)
            } catch (e: SecurityException) {
                liveness.onStartFailed()
                HostStart.NotAllowed(e.javaClass.simpleName)
            }
        }
    }

    override fun stop() {
        if (liveness.onStopRequested()) context.stopService(Intent(context, VictimSosService::class.java))
    }

    override fun isRunning(): Boolean = liveness.isRunning()
}
