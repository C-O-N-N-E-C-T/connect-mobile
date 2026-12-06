package com.connect.mobile.sos.broadcast.system

import android.content.Context
import android.os.PowerManager
import com.connect.mobile.sos.broadcast.BroadcastWakeLock

/**
 * OSP-88 review R1 (b): yayıncının tek bir işlemi süresince tutulan, süre sınırlı PARTIAL_WAKE_LOCK
 * ("connect:sos-broadcast"). Referans sayımsızdır: yeniden almak süreyi yeniler, tek release bırakır. Her
 * alış en çok [BroadcastWakeLock.MAX_TIMEOUT_MS] sürer; süreç çökse bile kilit kendiliğinden bırakılır.
 */
class AndroidBroadcastWakeLock(context: Context) : BroadcastWakeLock {
    private val wakeLock: PowerManager.WakeLock =
        context.applicationContext.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, TAG)
            .apply { setReferenceCounted(false) }

    override fun acquire(timeoutMs: Long) {
        wakeLock.acquire(timeoutMs.coerceIn(1L, BroadcastWakeLock.MAX_TIMEOUT_MS))
    }

    override fun release() {
        if (wakeLock.isHeld) wakeLock.release()
    }

    private companion object {
        const val TAG = "connect:sos-broadcast"
    }
}
