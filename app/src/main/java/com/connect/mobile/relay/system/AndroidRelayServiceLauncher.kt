package com.connect.mobile.relay.system

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.connect.mobile.relay.RelayRunner
import com.connect.mobile.relay.RelayServiceLauncher

/**
 * OSP-102 (S6-3): [RelayServiceLauncher]'ın Android gerçeği. Başlatırken önce izin denetlenir, sonra
 * [RelayRunner.want] ve `startForegroundService`; durdururken önce motor EŞZAMANLI durdurulur (K4), sonra servis.
 */
class AndroidRelayServiceLauncher(context: Context, private val runner: RelayRunner) : RelayServiceLauncher {
    private val appContext = context.applicationContext

    override fun start(): Boolean {
        if (!RelayServiceGate.bluetoothGranted(appContext)) return false
        runner.want()
        return try {
            ContextCompat.startForegroundService(appContext, RelayService.intent(appContext, RelayService.ACTION_START))
            true
        } catch (_: IllegalStateException) {
            // API 31+: arka plandan ön plan servisi başlatma reddedildi (S6-4 Suspended kalır, çökme yok).
            runner.detach()
            false
        } catch (_: SecurityException) {
            runner.detach()
            false
        }
    }

    override suspend fun stop() {
        runner.stop()
        try {
            appContext.stopService(Intent(appContext, RelayService::class.java))
        } catch (_: RuntimeException) {
            // Durdurma sırasında beklenmeyen sistem hatasını yut.
        }
    }
}
