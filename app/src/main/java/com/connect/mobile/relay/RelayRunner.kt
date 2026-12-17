package com.connect.mobile.relay

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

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
 */
class RelayRunner(
    private val engineFactory: (listener: (RelayEngineEvent) -> Unit, nextGeneration: () -> Int) -> RelayEngine,
    private val stopConfirmMs: Long = STOP_CONFIRM_MS,
) {
    private val lock = Any()
    private val generations = AtomicInteger(0)

    private val _running = MutableStateFlow(false)

    /** Motor işi çalışıyor mu (S6-4: Starting → Active). */
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _events = MutableSharedFlow<RelayEngineEvent>(
        extraBufferCapacity = EVENT_BUFFER_CAPACITY,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** Motor olayları (S6-4 relay_log ve sayaçlar; S6-4'ten önce servis logcat'e yazar). Yavaş toplayıcı en eskiyi kaybeder. */
    val events: SharedFlow<RelayEngineEvent> = _events.asSharedFlow()

    private var wanted = false

    /** Son başlatılan iş ve motoru; [detach]'tan sonra da tutulur ki [stop] yine bekleyebilsin. */
    private var job: Job? = null
    private var engine: RelayEngine? = null

    /** Başlatıcı servisi başlatmadan ÖNCE çağırır. */
    fun want() {
        synchronized(lock) { wanted = true }
    }

    fun isWanted(): Boolean = synchronized(lock) { wanted }

    /**
     * Servis ön plana geçtikten sonra çağırır: istenmişse motoru [serviceScope]'ta başlatır ve true döner; zaten
     * çalışıyorsa yeni motor kurmadan true. İstenmemişse (arada stop, yapışkan yeniden başlatma) false: servis
     * kendini durdurmalıdır.
     */
    fun attach(serviceScope: CoroutineScope): Boolean = synchronized(lock) {
        if (!wanted) return false
        if (job?.isActive == true) return true
        val newEngine = engineFactory({ _events.tryEmit(it) }, { generations.incrementAndGet() })
        val newJob = serviceScope.launch(start = CoroutineStart.LAZY) { runSafely(newEngine) }
        engine = newEngine
        job = newJob
        _running.value = true
        newJob.invokeOnCompletion {
            synchronized(lock) { if (job === newJob) _running.value = false }
        }
        newJob.start()
        !newJob.isCancelled
    }

    /**
     * K4 durdurması: istenmez yapar, motor işini iptal edip BİTMESİNİ bekler (finally'de tarama ve yayın stop
     * çağrıları yapılmıştır), sonra son canlı setin onStopped'ını en çok [stopConfirmMs] bekler. Birden çok kez
     * ya da [detach]'tan sonra çağrılabilir.
     */
    suspend fun stop() {
        val (lastJob, lastEngine) = synchronized(lock) {
            wanted = false
            job to engine
        }
        lastJob?.cancelAndJoin()
        lastEngine?.awaitAdvertiserIdle(stopConfirmMs)
    }

    /** Servis onDestroy / ACTION_STOP: istenmez yapar ve işi iptal eder; beklemez (servis kapsamı zaten kapanıyor). */
    fun detach() {
        synchronized(lock) {
            wanted = false
            job?.cancel()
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
