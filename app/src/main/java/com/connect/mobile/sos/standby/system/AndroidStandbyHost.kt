package com.connect.mobile.sos.standby.system

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.connect.mobile.readiness.GatePurpose
import com.connect.mobile.readiness.GateResult
import com.connect.mobile.readiness.StandbyReadiness
import com.connect.mobile.sos.service.VictimSosService
import com.connect.mobile.sos.standby.HostStart
import com.connect.mobile.sos.standby.SelfCheckRules
import com.connect.mobile.sos.standby.StandbyHost

/**
 * OSP-87 (#4, §3.6, D8): nöbetçi ön plan servisini başlatır/durdurur.
 *
 * `startForegroundService`'ten ÖNCE `SERVICE_START` kapısı çalışır (Android 14+'da BT izni olmadan
 * `connectedDevice` servisi `startForeground`'da SecurityException atar). Arka plandan başlatma yasağı
 * (API 31+ ForegroundServiceStartNotAllowedException, bir IllegalStateException) ve SecurityException
 * yakalanır ve [HostStart.NotAllowed] olur; hiçbiri uygulamayı çökertmez. Başarısızlıkta tek
 * `standby_health` uyarısı burada gösterilir (saf denetleyicinin bildirim kapısı yoktur).
 */
class AndroidStandbyHost(context: Context, private val readiness: StandbyReadiness) : StandbyHost {
    private val context = context.applicationContext
    private val notifications by lazy { StandbyNotifications(this.context) }

    override fun ensureRunning(): HostStart {
        if (VictimSosService.running.get()) return HostStart.Started
        val result = when (val gate = readiness.check(GatePurpose.SERVICE_START)) {
            is GateResult.Blocked -> HostStart.Blocked(gate.missing)
            GateResult.Allowed -> try {
                ContextCompat.startForegroundService(context, Intent(context, VictimSosService::class.java))
                HostStart.Started
            } catch (e: IllegalStateException) {
                HostStart.NotAllowed(e.javaClass.simpleName)
            } catch (e: SecurityException) {
                HostStart.NotAllowed(e.javaClass.simpleName)
            }
        }
        if (result !is HostStart.Started) notifications.showHealthAlert(SelfCheckRules.reasonsFor(result))
        return result
    }

    override fun stop() {
        context.stopService(Intent(context, VictimSosService::class.java))
    }

    override fun isRunning(): Boolean = VictimSosService.running.get()
}
