package com.connect.mobile.sos.standby.system

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.connect.mobile.sos.standby.SelfCheckScheduler
import java.util.concurrent.TimeUnit

/**
 * OSP-87 (#4, D13, D14): öz denetimi ilk Off olmayan durumda planlar, Off'ta iptal eder. Tekil ad + KEEP:
 * her nöbet başlangıcında çağrılsa da takvim sıfırlanmaz, iş çoğalmaz. Kısıt yok, girdi verisi yok.
 * WorkManager isteğe bağlı başlatılır (ConnectApplication); afetzede cihazında da artık açılır (D14).
 */
class WorkManagerSelfCheckScheduler(context: Context) : SelfCheckScheduler {
    private val context = context.applicationContext

    override fun schedule() {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(UNIQUE_NAME, ExistingPeriodicWorkPolicy.KEEP, request())
    }

    override fun cancel() {
        WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_NAME)
    }

    companion object {
        const val UNIQUE_NAME = "connect.standby.selfcheck"
        const val INTERVAL_MINUTES = 15L

        fun request(): PeriodicWorkRequest =
            PeriodicWorkRequestBuilder<StandbySelfCheckWorker>(INTERVAL_MINUTES, TimeUnit.MINUTES).build()
    }
}
