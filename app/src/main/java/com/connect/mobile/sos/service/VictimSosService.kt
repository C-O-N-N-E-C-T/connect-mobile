package com.connect.mobile.sos.service

import android.app.Service
import android.content.Intent
import android.os.IBinder

/**
 * OSP-84 (#1, K7): afetzede nöbetçi + SOS yayın ön plan servisinin manifest yer tutucusu.
 *
 * TODO(#4): Eren — kalıcı bildirimli nöbetçi servis (foregroundServiceType="connectedDevice"),
 * SosController'ın gerçek sahibi, WakeLock'lu geri sayım, DataStore'da kalıcı sessionId/seq, START_STICKY.
 * TODO(#9): Eren — SosActive'de AdvertisingSet ile SosCodec.encodeManufacturerData yayını.
 *
 * Bu PR'da hiçbir yerden başlatılmaz. Yanlışlıkla başlatılırsa startForeground çağırmadan hemen durur
 * (ön plan zaman aşımı çökmesine yol açmasın diye) ve yeniden başlatılmaz.
 */
class VictimSosService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        stopSelf(startId)
        return START_NOT_STICKY
    }
}
