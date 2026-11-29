package com.connect.mobile.rescuer.scan

import android.app.Service
import android.content.Intent
import android.os.IBinder

/**
 * OSP-84 (#1, K7): kurtarıcı BLE tarama ön plan servisinin manifest yer tutucusu.
 *
 * TODO(#10): Ömer Faruk — ekran kapalıyken de süren tarama (ScanFilter: 0xFFFF + SosProtocol.magic()
 * / magicMask()), SosCodec.decode ile doğrulama, LRU dedup ve #2 şifreli DB'ye yazma.
 *
 * Bu PR'da hiçbir yerden başlatılmaz; yanlışlıkla başlatılırsa hemen durur ve yeniden başlatılmaz.
 */
class RescuerScanService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        stopSelf(startId)
        return START_NOT_STICKY
    }
}
