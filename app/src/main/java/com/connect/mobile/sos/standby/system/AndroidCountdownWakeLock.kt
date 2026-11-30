package com.connect.mobile.sos.standby.system

import android.content.Context
import android.os.PowerManager
import com.connect.mobile.sos.standby.CountdownWakeLock

/**
 * OSP-87 (#4, D18): geri sayım boyunca süre sınırlı PARTIAL_WAKE_LOCK ("connect:sos-countdown").
 * Referans sayımsızdır: yeniden almak süreyi yeniler, tek release bırakır. Süre sınırı, süreç geri sayımın
 * ortasında çökse bile kilidin bırakılmasını sağlar.
 */
class AndroidCountdownWakeLock(context: Context) : CountdownWakeLock {
    private val wakeLock: PowerManager.WakeLock =
        context.applicationContext.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, TAG)
            .apply { setReferenceCounted(false) }

    override fun acquire(timeoutMs: Long) {
        wakeLock.acquire(timeoutMs)
    }

    override fun release() {
        if (wakeLock.isHeld) wakeLock.release()
    }

    private companion object {
        const val TAG = "connect:sos-countdown"
    }
}
