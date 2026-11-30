package com.connect.mobile.data.victims.retention

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import com.connect.mobile.data.db.DbKeyUnrecoverableException
import com.connect.mobile.util.AppLogger
import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * OSP-85: günlük 30 gün temizliği. Girdi verisi (input Data) YOKTUR: WorkManager kendi iç DB'sini şifresiz
 * tutar, bu yüzden oraya kayıt kimliği, tarih eşiği vb. hiçbir şey yazılmaz; eşik çalışma anında
 * [RetentionPurger] içindeki enjekte saatten hesaplanır.
 *
 * Bağımlılık kurucuyla verilir ([RetentionWorkerFactory]); WorkManager'ın yansıma ile kurmasına gerek yok.
 */
class RetentionPurgeWorker(
    context: Context,
    params: WorkerParameters,
    private val purger: RetentionPurger,
    private val log: AppLogger,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = when (runRetentionPurge(purger, log)) {
        RetentionOutcome.SUCCESS -> Result.success()
        RetentionOutcome.RETRY -> Result.retry()
        RetentionOutcome.FAILURE -> Result.failure()
    }
}

/** OSP-85: işçinin sonucu; WorkManager'dan bağımsız tutulur ki JVM testinde doğrulanabilsin. */
enum class RetentionOutcome { SUCCESS, RETRY, FAILURE }

/**
 * OSP-85: [RetentionPurgeWorker.doWork]'ün mantığı. [purger] arka plan modunda DB açar (silme YAPMAZ):
 * - kurtarılamaz anahtar ([DbKeyUnrecoverableException]) → RETRY; silme yalnızca ön plandaki kullanıcı
 *   akışında yapılır, sonra iş başarılı olur;
 * - diğer IOException (ör. Keystore meşgul) → RETRY (geri çekilmeyle);
 * - beklenmeyen hata → FAILURE (periyodik iş ertesi gün yine çalışır).
 */
suspend fun runRetentionPurge(purger: RetentionPurger, log: AppLogger): RetentionOutcome = try {
    val deleted = purger.purgeNow()
    log.debug("retention purge done: $deleted victim(s) removed")
    RetentionOutcome.SUCCESS
} catch (e: CancellationException) {
    throw e
} catch (e: DbKeyUnrecoverableException) {
    log.debug("retention purge skipped: db key unrecoverable (${e.reason}); wipe is foreground-only")
    RetentionOutcome.RETRY
} catch (e: IOException) {
    log.debug("retention purge failed transiently: ${e.javaClass.simpleName}")
    RetentionOutcome.RETRY
} catch (e: Exception) {
    log.debug("retention purge failed: ${e.javaClass.simpleName}")
    RetentionOutcome.FAILURE
}

/** OSP-85: periyodik işin sabitleri ve zamanlaması (sabitler JVM testinde doğrulanır). */
object RetentionWork {
    /** Tekil iş adı: aynı ad ile ikinci kez kuyruğa alma mevcut işi korur (KEEP). */
    const val UNIQUE_NAME = "connect.retention.purge"
    const val REPEAT_INTERVAL_HOURS: Long = 24

    /** KEEP: her açılışta çağrılsa da günlük takvim sıfırlanmaz, iş çoğalmaz. */
    val EXISTING_POLICY: ExistingPeriodicWorkPolicy = ExistingPeriodicWorkPolicy.KEEP

    /**
     * Kısıt yok: temizlik ucuzdur ve KVKK gereği eski veri pil/ağ durumundan bağımsız silinmeli. Ağ
     * gerekmez (tamamen yerel). Girdi verisi bilerek boştur.
     */
    fun request(): PeriodicWorkRequest =
        PeriodicWorkRequestBuilder<RetentionPurgeWorker>(REPEAT_INTERVAL_HOURS, TimeUnit.HOURS).build()

    fun schedule(workManager: WorkManager) {
        workManager.enqueueUniquePeriodicWork(UNIQUE_NAME, EXISTING_POLICY, request())
    }
}

/**
 * OSP-85: [RetentionPurgeWorker]'ı bağımlılıklarıyla kurar. Tanımadığı sınıf adında null döner;
 * WorkManager bu durumda varsayılan (yansıma) fabrikasına düşer.
 */
class RetentionWorkerFactory(
    private val purger: () -> RetentionPurger,
    private val log: AppLogger,
) : WorkerFactory() {
    override fun createWorker(
        appContext: Context,
        workerClassName: String,
        workerParameters: WorkerParameters,
    ): ListenableWorker? =
        if (handles(workerClassName)) RetentionPurgeWorker(appContext, workerParameters, purger(), log) else null

    companion object {
        /** Bu fabrikanın kurduğu işçi sınıfı mı (diğerleri için null → varsayılan fabrika). */
        fun handles(workerClassName: String): Boolean = workerClassName == RetentionPurgeWorker::class.java.name
    }
}
