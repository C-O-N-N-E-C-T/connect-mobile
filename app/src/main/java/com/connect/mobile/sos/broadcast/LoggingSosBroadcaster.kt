package com.connect.mobile.sos.broadcast

import com.connect.mobile.auth.grant.MonotonicClock
import com.connect.mobile.sos.SosState
import com.connect.mobile.sos.standby.SosBroadcaster
import com.connect.mobile.util.AppLogger

/**
 * OSP-87 (#4, D12): #9 / OSP-88 BLE yayın motorunun yerine duran kayıtçı; hiçbir şey yayınlamaz.
 * AC-01 cihaz ölçümü için başlangıç anını loglar (`AC01 broadcaster.start=<elapsedRealtime>`; denetleyicinin
 * `AC01 expire=` satırıyla farkı ≤ 5 sn olmalı). Yalnızca debug logcat (D19); sessionId/seq §7.3 adım 7
 * doğrulaması içindir, sağlık verisi yoktur.
 */
class LoggingSosBroadcaster(private val log: AppLogger, private val clock: MonotonicClock) : SosBroadcaster {
    override fun start(active: SosState.SosActive) {
        log.debug("AC01 broadcaster.start=${clock.elapsedRealtimeMillis()}")
        log.debug("sos broadcast start (stand-in) sid=${active.sessionId} seq=${active.seq}")
    }

    override fun update(active: SosState.SosActive) {
        log.debug("sos broadcast update (stand-in) sid=${active.sessionId} seq=${active.seq}")
    }

    override fun stop() {
        log.debug("sos broadcast stop (stand-in)")
    }
}
