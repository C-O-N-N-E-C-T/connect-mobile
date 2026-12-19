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

    private val lifecycle get() = runner.serviceLifecycle

    override fun start(): Boolean {
        if (!RelayServiceGate.bluetoothGranted(appContext)) return false
        // Reddedilirse (API 31+ arka plan yasağı, SecurityException) false; çalışan motor durmaz (review R3).
        return lifecycle.requestStart {
            ContextCompat.startForegroundService(appContext, RelayService.intent(appContext, RelayService.ACTION_START))
        }
    }

    override fun adoptRestartedService() = runner.want()

    override suspend fun stop() {
        // Başlatma beklerken ya da arada yeni başlatma geldiyse stopService çağrılmaz (review R1/R2).
        lifecycle.requestStop {
            try {
                appContext.stopService(Intent(appContext, RelayService::class.java))
            } catch (_: RuntimeException) {
                // Durdurma sırasında beklenmeyen sistem hatasını yut.
            }
        }
    }
}
