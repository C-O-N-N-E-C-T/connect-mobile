package com.connect.mobile.rescuer.scan.system

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.connect.mobile.rescuer.scan.RescuerScanHost
import com.connect.mobile.rescuer.scan.RescuerScanService

/**
 * OSP-89: [RescuerScanService] ön plan servisini güvenli biçimde başlatır ve durdurur.
 * `ForegroundServiceStartNotAllowedException` (`IllegalStateException`) ve `SecurityException`
 * yakalanarak uygulamanın çökmesi engellenir.
 */
class AndroidRescuerScanHost(context: Context) : RescuerScanHost {
    private val appContext = context.applicationContext

    override fun startService(): Boolean = try {
        ContextCompat.startForegroundService(
            appContext,
            Intent(appContext, RescuerScanService::class.java),
        )
        true
    } catch (_: IllegalStateException) {
        false
    } catch (_: SecurityException) {
        false
    }

    override fun stopService() {
        try {
            appContext.stopService(Intent(appContext, RescuerScanService::class.java))
        } catch (_: RuntimeException) {
            // Durdurma sırasında beklenmeyen sistem hatasını yut.
        }
    }
}
