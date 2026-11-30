package com.connect.mobile.data.victims.retention

import com.connect.mobile.util.AppLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * OSP-85: uygulama açılışındaki yerel veri bakımı (süreç başına bir kez; Activity yeniden oluşturulsa da
 * tekrarlanmaz). Ana iş parçacığını bloklamadan [dispatcher] üzerinde:
 * 1. 30 gün temizliği ([purge]; arka plan modunda açar, asla DB silmez; DB yoksa hiçbir şey açmaz);
 * 2. YALNIZCA şifreli DB dosyası varsa günlük temizlik işinin planlanması ([scheduleDaily], KEEP).
 *    DB yoksa (ör. yalnızca Afetzede modunda kullanılan cihaz) WorkManager hiç başlatılmaz; DB ilk kez
 *    oluşturulduğunda iş açıcının onDatabaseCreated geri çağrısıyla planlanır.
 * Hatalar yalnızca loglanır: bir sonraki açılışta / günlük işte yeniden denenir.
 */
class LocalDataMaintenance(
    private val purge: suspend () -> Int,
    private val databaseExists: () -> Boolean,
    private val scheduleDaily: () -> Unit,
    private val log: AppLogger,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val started = AtomicBoolean(false)

    /** İlk çağrıda bakımı başlatır ve işini döndürür; sonraki çağrılarda hiçbir şey yapmaz (null). */
    fun start(scope: CoroutineScope): Job? {
        if (!started.compareAndSet(false, true)) return null
        return scope.launch(dispatcher) {
            try {
                val deleted = purge()
                log.debug("startup retention purge: $deleted victim(s) removed")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.debug("startup retention purge failed: ${e.javaClass.simpleName}")
            }
            if (!databaseExists()) return@launch
            try {
                scheduleDaily()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.debug("retention work scheduling failed: ${e.javaClass.simpleName}")
            }
        }
    }
}
