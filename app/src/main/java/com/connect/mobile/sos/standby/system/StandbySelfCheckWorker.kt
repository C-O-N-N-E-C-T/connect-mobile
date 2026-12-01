package com.connect.mobile.sos.standby.system

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.connect.mobile.ConnectApplication
import com.connect.mobile.sos.SosState
import com.connect.mobile.sos.standby.SelfCheckRules
import com.connect.mobile.sos.standby.StandbySosController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * OSP-87 (#4, §3.8, D13, D14): periyodik nöbet öz denetimi (en az 15 dk; Doze altında en iyi çaba).
 *
 * 1. Denetleyicinin girdisini okur (servis beklenen mi, çalışıyor mu, `USER_START` engelleyicileri, pil
 *    muafiyeti ve taban çizgisi) ve [SelfCheckRules.evaluate]'i çalıştırır.
 * 2. Servis durmuşsa denetleyici üzerinden TEK bir yeniden başlatma dener (yalnızca arka plan başlatma
 *    muafiyeti varsa başarılı olur; başarısızlıkta D8 uygulanır).
 * 3. Tek `standby_health` bildirimini gösterir/günceller; nedenler değişmedikçe yeniden göndermez,
 *    sağlıklıyken kaldırır.
 *
 * Girdi verisi (input Data) YOKTUR: WorkManager'ın iç DB'si şifresizdir (OSP-85 kuralı). Yansıma ile kurulur:
 * LocalDataModule'ün fabrikası tanımadığı işçide null döner ve varsayılan fabrikaya düşülür.
 */
class StandbySelfCheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        try {
            val app = applicationContext as ConnectApplication
            // AppContainer kurulurken ana iş parçacığı gerektiren ProcessLifecycleOwner gözlemcileri ekler;
            // süreç yalnızca bu iş için başlatılmış olabilir.
            val container = withContext(Dispatchers.Main) { app.container }
            val controller = container.sosController as? StandbySosController ?: return Result.success()
            // Süreç bu iş için başladıysa geri yükleme yan etkileri (EnsureHost, D8) önce bitsin.
            controller.awaitIdle()
            val input = controller.selfCheckInput(container.readinessProbe)
            var verdict = SelfCheckRules.evaluate(input)
            if (SelfCheckRules.needsRestart(verdict)) {
                // Review L5: tek yazar üzerinden; başarısızlıkta D8 (ve uyarısı) denetleyicide uygulanır.
                val restart = controller.ensureHost()
                if (restart != null) verdict = SelfCheckRules.afterRestart(verdict, restart)
            }
            // D8 durumu Off yaptıysa bildirime dokunulmaz (D8 uyarısı kalır).
            val expectedRunning = controller.state.value != SosState.Off
            val notifications = StandbyNotifications(app).also { it.ensureChannels() }
            notifications.apply(SelfCheckRules.alertAction(notifications.currentHealthReasons(), verdict, expectedRunning))
            container.log.debug("standby self-check: ${verdict.javaClass.simpleName}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Periyodik iş bir sonraki aralıkta yeniden çalışır.
            return Result.success()
        }
        return Result.success()
    }
}
