package com.connect.mobile.relay

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger

/** OSP-103: çalışan motorun kimliği (süreç boyunca artan) ve GERÇEKTEN kullandığı ayarlar. */
data class ActiveRun(val id: Int, val config: RelayConfig)

/**
 * OSP-102 (S6-3): [RelayEngine]'in sahibi (saf Kotlin). Motor işi servis kapsamında başlatılır (Jira: "service
 * scope"), ama iş referansı burada tutulur; böylece S6-4 durdurmayı BEKLEYEBİLİR ([stop], K4). onDestroy
 * eşzamansız olduğundan yalnızca stopService yetmezdi.
 *
 * **want / attach** (RescuerScanController'ın desiredActive deseni): başlatıcı servisi başlatmadan önce [want]
 * der, servis ön plana geçince [attach] eder. Arada gelen [stop] ya da süreç ölümünden sonraki yapışkan yeniden
 * başlatma (yeni runner, want yok) [attach]'ı false yapar ve servis kendini durdurur. S6-4 orada denetleyiciye
 * sormayı ekler.
 *
 * **Kuşaklar.** Bütün motorlara tek bir süreç geneli sayaç verilir: aktarıcının tek AndroidBleAdvertiser
 * örneğinde kuşak numaraları hiçbir zaman tekrar etmez (eski motorun gecikmiş geri çağrısı yenisinin setini
 * durduramaz).
 *
 * Her başlatmada [engineFactory] yeni motor (yeni dedup + yeni zamanlayıcı) kurar; motorlar tek kullanımlıktır.
 *
 * @param engineFactory dinleyici ve kuşak kaynağıyla motor kurar (AppContainer).
 * @param stopConfirmMs [stop]'un son canlı setin onStopped'ını en çok bekleyeceği süre.
 * @param onEvent OSP-103: motor olaylarının EŞZAMANLI alıcısı (günlük ve sayaçlar), çalıştırma kimliğiyle. [events]
 * yavaş toplayıcıda en eski olayı kaybeder; bu kanca kaybetmez ve [stop] döndüğünde son olay da verilmiştir. Motorun
 * coroutine'lerinden çağrılır, hızlı olmalıdır; fırlattığı istisnayı motor yutar.
 */
class RelayRunner(
    private val engineFactory: (listener: (RelayEngineEvent) -> Unit, nextGeneration: () -> Int) -> RelayEngine,
    private val stopConfirmMs: Long = STOP_CONFIRM_MS,
    private val onEvent: (runId: Int, event: RelayEngineEvent) -> Unit = { _, _ -> },
) {
    private val lock = Any()
    private val generations = AtomicInteger(0)

    private val _running = MutableStateFlow(false)

    /** Motor işi çalışıyor mu (S6-4: Starting → Active). */
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _activeRun = MutableStateFlow<ActiveRun?>(null)

    /** Çalışan motor; yoksa null. [running] ile aynı anda değişir (OSP-103). */
    val activeRun: StateFlow<ActiveRun?> = _activeRun.asStateFlow()

    private var lastRunId = 0

    private val _events = MutableSharedFlow<RelayEngineEvent>(
        extraBufferCapacity = EVENT_BUFFER_CAPACITY,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** Motor olayları (S6-4 relay_log ve sayaçlar; S6-4'ten önce servis logcat'e yazar). Yavaş toplayıcı en eskiyi kaybeder. */
    val events: SharedFlow<RelayEngineEvent> = _events.asSharedFlow()

    private var wanted = false

    /** Bir motor çalıştırması: işi ve motoru. */
    private class Run(val job: Job, val engine: RelayEngine)

    /**
     * Henüz [stop] ile beklenmemiş çalıştırmalar (iptal edilmiş ama finally'si bitmemiş olanlar dahil) ve en
     * sonuncusu. Sonuncu [detach]/[stop]'tan sonra da tutulur ki [stop] yine bekleyebilsin.
     */
    private val runs = mutableListOf<Run>()
    private var latest: Run? = null

    /**
     * Servis başlatma/durdurma kararları (review R1/R2/R3/R5). Runner'a aittir ki başlatıcı ve servis aynı nesneyi
     * görsün (AppContainer'a satır eklemeden).
     */
    val serviceLifecycle: RelayServiceLifecycle = RelayServiceLifecycle(this)

    /** Başlatıcı servisi başlatmadan ÖNCE çağırır. */
    fun want() {
        synchronized(lock) { wanted = true }
    }

    fun isWanted(): Boolean = synchronized(lock) { wanted }

    /**
     * Başarısız bir başlatma isteğinin [want]'ını geri alır; hiçbir işi iptal ETMEZ (review R3: çalışan motor,
     * reddedilen tekrar başlatma yüzünden durmamalı).
     */
    fun withdrawWant() {
        synchronized(lock) { wanted = false }
    }

    /**
     * Servis ön plana geçtikten sonra çağırır: istenmişse motoru [serviceScope]'ta başlatır ve true döner; zaten
     * çalışıyorsa yeni motor kurmadan true. İstenmemişse (arada stop, yapışkan yeniden başlatma) false: servis
     * kendini durdurmalıdır.
     *
     * Review R4: iptal edilmiş ama henüz bitmemiş eski iş varsa yeni motor onun bitmesini (finally'deki tarama ve
     * yayın stop çağrıları) BEKLER; iki motor hiçbir an üst üste binmez.
     */
    fun attach(serviceScope: CoroutineScope): Boolean = synchronized(lock) {
        if (!wanted) return false
        if (latest?.job?.isActive == true) return true
        runs.removeAll { it.job.isCompleted && it !== latest }
        val previous = runs.map { it.job }.filterNot { it.isCompleted }
        val runId = ++lastRunId
        val listener: (RelayEngineEvent) -> Unit = {
            _events.tryEmit(it)
            onEvent(runId, it)
        }
        val newEngine = engineFactory(listener) { generations.incrementAndGet() }
        val newJob = serviceScope.launch(start = CoroutineStart.LAZY) {
            for (old in previous) old.join()
            runSafely(newEngine)
        }
        val run = Run(newJob, newEngine)
        runs += run
        latest = run
        _activeRun.value = ActiveRun(runId, newEngine.config)
        _running.value = true
        newJob.invokeOnCompletion {
            synchronized(lock) {
                if (latest === run) {
                    _activeRun.value = null
                    _running.value = false
                }
            }
        }
        newJob.start()
        !newJob.isCancelled
    }

    /**
     * K4 durdurması: istenmez yapar, BÜTÜN motor işlerini iptal edip bitmelerini bekler (finally'de tarama ve yayın
     * stop çağrıları yapılmıştır; review R4: yalnız en yenisi değil), sonra canlı setlerin onStopped'ını toplam en
     * çok [stopConfirmMs] bekler. Birden çok kez ya da [detach]'tan sonra çağrılabilir.
     */
    suspend fun stop() {
        val snapshot = synchronized(lock) {
            wanted = false
            runs.toList()
        }
        for (run in snapshot) run.job.cancel()
        for (run in snapshot) run.job.join()
        withTimeoutOrNull(stopConfirmMs) {
            for (run in snapshot) run.engine.awaitAdvertiserIdle(Long.MAX_VALUE)
        }
        synchronized(lock) { runs.removeAll { it in snapshot && it !== latest } }
    }

    /**
     * ACTION_STOP ve servisin izin/ön plan hatası yolları: istenmez yapar ve son işi iptal eder; beklemez. Servisin
     * onDestroy'u bunu ÇAĞIRMAZ (review R2): eski örneğin geç onDestroy'u yeni başlatmanın isteğini silmesin.
     */
    fun detach() {
        synchronized(lock) {
            wanted = false
            latest?.job?.cancel()
        }
    }

    private suspend fun runSafely(engine: RelayEngine) {
        try {
            engine.run()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Beklenmez; bir hata servis kapsamının yakalanmamış istisna işleyicisine (çökme) ulaşmasın.
        }
    }

    companion object {
        /** = BleSosBroadcaster.STOP_CONFIRM_MS: onStopped için en uzun bekleme (geri sayım 30–60 sn, fark edilmez). */
        const val STOP_CONFIRM_MS: Long = 2_000L

        /** Olay akışının toplayıcı başına tamponu (tarama kanalıyla aynı). */
        const val EVENT_BUFFER_CAPACITY: Int = RelayEngine.FRAME_CHANNEL_CAPACITY
    }
}
