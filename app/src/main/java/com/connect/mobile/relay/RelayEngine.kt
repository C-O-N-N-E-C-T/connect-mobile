package com.connect.mobile.relay

import com.connect.mobile.ble.scan.BleScannerPort
import com.connect.mobile.ble.scan.ScanRestartPolicy
import com.connect.mobile.ble.scan.ScanStartThrottle
import com.connect.mobile.sos.broadcast.AdvParams
import com.connect.mobile.sos.broadcast.BleAdvertiserPort
import com.connect.mobile.sos.broadcast.BleCallbacks
import com.connect.mobile.sos.broadcast.BleFailure
import com.connect.mobile.sos.broadcast.BleStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * OSP-102 (S6-3, FR-RL-03/04/05/06): çalışan aktarım hattı. Saf Kotlin; Android tarafı (servis, gerçek tarayıcı
 * ve yayıncı) relay/system/ altında bağlanır.
 *
 * ```
 * tarayıcı → Channel(256, DROP_OLDEST) → parse → relayAccepts(hop) → dedup → decide → rewrite → offer
 * zamanlayıcı → due → advertiser.start(gen) → txWindowMs → stop(gen) → onTransmitted   (tek yuva, K8)
 * ```
 *
 * **Eşzamanlılık.** [run] üç iş yürütür: çerçeve işleme (1 coroutine), yayın döngüsü (1 coroutine) ve tarama
 * döngüsü (gövde). [RelayDedupCache] ve [RelayScheduler] iş parçacığı güvenli olmadığından her çağrı kısa bir
 * `synchronized(lock)` içinde yapılır; kilit altında askıya alınma ve dinleyici çağrısı yoktur. Tarayıcı ve
 * yayıncı geri çağrıları yalnızca kanala yazar, bir `CompletableDeferred`'ı tamamlar ya da atomik bir değeri
 * günceller.
 *
 * **Gövde okunmaz (AC-S6-3.4, K2).** Motor manufacturerData'yı kendisi hiç indekslemez: yalnızca
 * [RelayHeaderParser] (indeks 0..9) ve [RelayRules.rewrite] (indeks 9) dokunur; SosCodec çağrılmaz.
 *
 * **Tek kullanımlık.** Pencere ortasında iptal edilen motor zamanlayıcının yuvasını dolu bırakır
 * (RelayScheduler KDoc), bu yüzden her başlatmada yeni motor + yeni dedup + yeni zamanlayıcı kurulur
 * (RelayRunner). [run] ikinci kez çağrılırsa IllegalStateException.
 *
 * @param config bu motorun ayarları; her çalıştırmada yeniden okunabildiği için (OSP-108) relay_on günlüğü buradan
 * alır ([RelayRunner.activeRun], OSP-103).
 * @param clock elapsedRealtime tabanlı saat; [scanThrottle]'ı kullanan herkesle AYNI taban olmalıdır (sınırlayıcı
 * geri giden zamanda geçmişini siler).
 * @param scanThrottle uygulama genelindeki tek tarama başlatma sınırlayıcısı (AppContainer.bleScanThrottle, S6-8).
 * @param scanRestart 20 dakikalık periyodik yeniden başlatma ve hata geri çekilmesi.
 * @param nextGeneration yayın kuşağı kaynağı; üretimde süreç boyunca artan tek sayaç (RelayRunner). Kuşaklar
 * AndroidBleAdvertiser'ın örnek başına tablosunda çakışmasın diye motor başına 1'den başlatılmaz.
 * @param relayAccepts S6-9 deney süzgeci için tek kanca: ayrıştırmadan sonra, dedup'tan önce gelen hop ile
 * çağrılır; false → [RelayEngineEvent.Dropped] (why = [DropReason.EXP_FILTER]). Varsayılan her şeyi kabul eder.
 * @param listener olay alıcısı; motorun coroutine'lerinden, kilit dışında çağrılır, hızlı olmalıdır. Fırlattığı
 * istisna yutulur (motor çökmez).
 */
class RelayEngine(
    val config: RelayConfig,
    private val scanner: BleScannerPort,
    private val advertiser: BleAdvertiserPort,
    private val dedup: RelayDedupCache,
    private val scheduler: RelayScheduler,
    private val clock: () -> Long,
    private val scanThrottle: ScanStartThrottle,
    private val scanRestart: ScanRestartPolicy = ScanRestartPolicy(),
    private val nextGeneration: () -> Int = localGenerationCounter(),
    private val relayAccepts: (hop: Int) -> Boolean = { true },
    private val listener: (RelayEngineEvent) -> Unit,
) {
    private class Frame(val companyId: Int, val data: ByteArray?, val rssi: Int)

    private class Pending(val generation: Int, val started: CompletableDeferred<BleStatus>)

    /** Kuyruğa alınmış döngünün giden değerleri; 1. yayında [RelayEngineEvent.CycleStarted] için okunur. */
    private class Outgoing(val hop: Int, val ttl: Int)

    private class Handled(val events: List<RelayEngineEvent>, val accepted: Boolean = false)

    private val lock = Any()
    private val runCalled = AtomicBoolean(false)
    private val received = AtomicLong(0L)
    private val processed = AtomicLong(0L)
    private val frames = Channel<Frame>(FRAME_CHANNEL_CAPACITY, BufferOverflow.DROP_OLDEST)

    /** Yeni kabul edilen döngü mevcut uyanma anından erken olabilir; yayın döngüsünü uyandırır. */
    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** Uçuştaki yayın (onStarted onu tamamlar). start'tan ÖNCE yazılır: geri çağrı eşzamanlı gelebilir. */
    private val inFlight = AtomicReference<Pending?>(null)

    /** onStarted(SUCCESS) gelmiş, onStopped gelmemiş kuşaklar ([awaitAdvertiserIdle]). */
    private val liveGenerations = MutableStateFlow<Set<Int>>(emptySet())

    /** [lock] altında; boyutu zamanlayıcıdaki döngü sayısıyla (≤ maxPending) sınırlıdır. */
    private val outgoing = HashMap<RelayKey, Outgoing>()

    /** Yalnızca yayın döngüsünden okunur/yazılır. */
    private var consecutiveAdvFailures = 0

    private val callbacks = object : BleCallbacks {
        override fun onStarted(generation: Int, status: BleStatus, txDbm: Int) {
            if (status == BleStatus.SUCCESS) liveGenerations.update { it + generation }
            val pending = inFlight.get()
            if (pending != null && pending.generation == generation) {
                pending.started.complete(status)
            } else if (status == BleStatus.SUCCESS) {
                // Gecikmiş ya da başıboş set (ör. bekçiden sonra gelen başarı): asla yayında kalmamalı.
                advertiser.stop(generation)
            }
        }

        override fun onStopped(generation: Int) {
            liveGenerations.update { it - generation }
        }

        override fun onDataSet(generation: Int, status: BleStatus) = Unit

        override fun onParamsUpdated(generation: Int, status: BleStatus) = Unit

        override fun onEnabled(generation: Int, enabled: Boolean, status: BleStatus) = Unit
    }

    /** Tarayıcıdan gelen (kanala yazılan) çerçeve sayısı; taşmada düşenler dahil (T-3.11). */
    val receivedFrames: Long get() = received.get()

    /** İşlenen çerçeve sayısı = rx düzeyindeki Forwarded + Duplicate + Dropped olayları (T-3.11). */
    val processedFrames: Long get() = processed.get()

    /**
     * Tarar, doğrular ve yeniden yayınlar; iptal edilene kadar döner. İptalde (finally) uçuştaki yayın ve tarama
     * aynı çağrı içinde durdurulur (AC-S6-3.6). Ölümcül olaylarda bile kendisi durmaz; kararı S6-4 verir.
     */
    suspend fun run() {
        check(runCalled.compareAndSet(false, true)) { "RelayEngine tek kullanımlıktır; yeni motor kurun" }
        try {
            coroutineScope {
                launch { processFrames() }
                launch { advertiseLoop() }
                scanLoop()
            }
        } finally {
            stopScanner()
            frames.close()
        }
    }

    /**
     * Canlı set kalmayana (son onStopped gelene) ya da [timeoutMs] dolana kadar bekler; boşaldıysa true.
     * RelayRunner.stop() bunu iptal + join'den SONRA çağırır (K4: kurban seti başlamadan aktarıcı seti bırakılsın).
     */
    suspend fun awaitAdvertiserIdle(timeoutMs: Long): Boolean =
        withTimeoutOrNull(timeoutMs) { liveGenerations.first { it.isEmpty() } } != null

    // --- çerçeve yolu ---

    private suspend fun processFrames() {
        for (frame in frames) {
            val handled = try {
                handle(frame)
            } catch (_: RuntimeException) {
                // Sözleşmeye göre olmaz; tek bozuk çerçeve motoru düşürmesin (AC-S6-3.5). Yine de rx olayı üretilir:
                // işlenen her çerçeveye tam bir rx olayı (review R6).
                Handled(listOf(internalErrorDrop(frame)))
            }
            processed.incrementAndGet()
            handled.events.forEach(::emit)
            if (handled.accepted) wake.trySend(Unit)
        }
    }

    private fun handle(f: Frame): Handled {
        val parsed = RelayHeaderParser.parse(f.companyId, f.data)
        if (parsed is RelayParseResult.Rejected) {
            return Handled(listOf(RelayEngineEvent.Dropped(DropReason.PARSE, null, null, null, f.rssi, parsed.reason)))
        }
        val h = (parsed as RelayParseResult.Ok).header
        // S6-9 kancası: dedup'tan ÖNCE; reddedilen örnek dedup'a yazılmaz (OSP-108: Dropped(EXP_FILTER)).
        if (!relayAccepts(h.hop)) {
            return Handled(listOf(RelayEngineEvent.Dropped(DropReason.EXP_FILTER, h.key, h.hop, h.ttl, f.rssi)))
        }
        return synchronized(lock) { admit(h, f) }
    }

    private fun internalErrorDrop(f: Frame) =
        RelayEngineEvent.Dropped(null, null, null, null, f.rssi, local = LocalDropReason.INTERNAL_ERROR)

    /** [lock] altında: dedup → decide → rewrite → offer. */
    private fun admit(h: RelayHeader, f: Frame): Handled {
        val now = clock()
        if (!dedup.firstSeen(h.key, now)) {
            return Handled(listOf(RelayEngineEvent.Duplicate(h.key, h.hop, h.ttl, f.rssi)))
        }
        return when (val d = RelayRules.decide(h, config)) {
            is RelayDecision.Drop -> Handled(listOf(RelayEngineEvent.Dropped(d.why, h.key, h.hop, h.ttl, f.rssi)))
            is RelayDecision.Forward -> {
                // Ok ⇒ veri 20 bayt; Forward ⇒ ttl/hop rewrite'ın aralığında.
                val bytes = RelayRules.rewrite(requireNotNull(f.data), d.ttl, d.hop)
                val forwarded = RelayEngineEvent.Forwarded(h.key, h.hop, h.ttl, f.rssi)
                when (val r = scheduler.offer(RelayItem(h.key, d.ttl, d.hop, bytes), now)) {
                    OfferResult.Accepted -> {
                        outgoing[h.key] = Outgoing(d.hop, d.ttl)
                        Handled(listOf(forwarded), accepted = true)
                    }
                    is OfferResult.Replaced -> {
                        outgoing.remove(h.key.copy(seq = r.oldSeq))
                        outgoing[h.key] = Outgoing(d.hop, d.ttl)
                        Handled(listOf(forwarded, RelayEngineEvent.Replaced(h.sessionId, h.segIdx, r.oldSeq, h.seq)))
                    }
                    is OfferResult.Dropped ->
                        Handled(listOf(RelayEngineEvent.Dropped(r.why, h.key, h.hop, h.ttl, f.rssi)))
                }
            }
        }
    }

    // --- yayın döngüsü (tek yuva) ---

    private suspend fun advertiseLoop() {
        while (true) {
            val tx = synchronized(lock) { scheduler.due(clock()) }
            if (tx != null) {
                transmit(tx)
                continue
            }
            val wakeAt = synchronized(lock) { scheduler.nextWakeAtMs() }
            if (wakeAt == null) {
                wake.receive()
            } else {
                val wait = wakeAt - clock()
                if (wait > 0L) withTimeoutOrNull(wait) { wake.receive() } else yield()
            }
        }
    }

    private suspend fun transmit(tx: RelayTx) {
        if (tx.attempt == 1) {
            val out = synchronized(lock) { outgoing.remove(tx.key) }
            if (out != null) emit(RelayEngineEvent.CycleStarted(tx.key, out.hop, out.ttl))
        }
        val gen = nextGeneration()
        val pending = Pending(gen, CompletableDeferred())
        inFlight.set(pending)
        val t0 = clock()
        var failure: BleFailure? = null
        var onAir = false
        try {
            failure = try {
                advertiser.start(gen, AdvParams(config.advPhase, TX_POWER_LEVEL), tx.data, callbacks)
            } catch (_: RuntimeException) {
                BleFailure.Other // Port istisna atmaz; yine de motor çökmesin.
            }
            if (failure == null) {
                val status = withTimeoutOrNull(config.txWindowMs) { pending.started.await() }
                failure = when (status) {
                    null -> BleFailure.Watchdog
                    BleStatus.SUCCESS -> null
                    else -> BleFailure.Status(status)
                }
                if (failure == null) {
                    onAir = true
                    consecutiveAdvFailures = 0
                    val rest = config.txWindowMs - (clock() - t0)
                    if (rest > 0L) delay(rest) // durdurma başlangıçtan tam txWindowMs sonra (T-3.1)
                }
            }
        } finally {
            inFlight.set(null)
            stopAdvertiser(gen) // HER ZAMAN, iptalde de (AC-S6-3.6, T-3.10)
        }
        if (failure != null) {
            consecutiveAdvFailures++
            emit(
                RelayEngineEvent.AdvertiserFailed(
                    failure = failure,
                    fatal = consecutiveAdvFailures >= FATAL_FAILURE_THRESHOLD,
                    key = tx.key,
                    attempt = tx.attempt,
                ),
            )
        }
        // Başarısız deneme de sayılır (sınırlı döngü, [J102] madde 2).
        synchronized(lock) { scheduler.onTransmitted(tx, clock()) }
        emit(RelayEngineEvent.Transmitted(tx.key, tx.attempt, gen, onAir))
    }

    // --- tarama döngüsü ---

    private suspend fun scanLoop() {
        var consecutiveFailures = 0
        while (true) {
            val now = clock()
            if (!scanThrottle.tryAcquire(now)) {
                delay(scanThrottle.nextAllowedDelayMs(now).coerceAtLeast(1L))
                continue
            }
            val error = CompletableDeferred<Int>()
            val framesBefore = received.get()
            val started = try {
                scanner.start(
                    onFrame = { companyId, data, rssi ->
                        received.incrementAndGet()
                        frames.trySend(Frame(companyId, data, rssi))
                    },
                    onError = { code -> error.complete(code) },
                )
            } catch (_: RuntimeException) {
                false
            }
            val code: Int? = if (!started) {
                SCAN_START_FAILED_CODE
            } else {
                withTimeoutOrNull(scanRestart.nextPeriodicDelayMs(0L)) { error.await() }
            }
            stopScanner()
            if (code == null) {
                consecutiveFailures = 0 // sağlıklı dönem bitti → periyodik yeniden başlatma
                continue
            }
            if (received.get() > framesBefore) consecutiveFailures = 0 // bu oturum çerçeve teslim etti
            consecutiveFailures++
            emit(RelayEngineEvent.ScannerFailed(code, fatal = consecutiveFailures >= FATAL_FAILURE_THRESHOLD))
            delay(scanRestart.nextFailureRetryDelayMs(consecutiveFailures, scanThrottle.nextAllowedDelayMs(clock())))
        }
    }

    // --- yardımcılar ---

    private fun stopScanner() {
        try {
            scanner.stop()
        } catch (_: RuntimeException) {
            // Port istisna atmaz; finally bloğunu yarıda kesmesin.
        }
    }

    private fun stopAdvertiser(generation: Int) {
        try {
            advertiser.stop(generation)
        } catch (_: RuntimeException) {
            // Port istisna atmaz; finally bloğunu yarıda kesmesin.
        }
    }

    /** Dinleyicinin her istisnası yutulur: kayıt hatası aktarımı durdurmamalı (AC-S6-3.5). */
    private fun emit(event: RelayEngineEvent) {
        try {
            listener(event)
        } catch (_: Exception) {
            // Bilerek yutulur.
        }
    }

    companion object {
        /** Tarama kanalı kapasitesi; RescuerScanController ile aynı (taşmada en eski atılır). */
        const val FRAME_CHANNEL_CAPACITY: Int = 256

        /** Art arda bu kadar başarısızlık fatal sayılır ([J102] madde 2). */
        const val FATAL_FAILURE_THRESHOLD: Int = 3

        /**
         * Yayın gücü seviyesi: kurbanın kullandığı BleSosBroadcaster.TX_POWER_HIGH_DBM ile aynı değer
         * (AdvertisingSetParameters.TX_POWER_HIGH = 1; adı "DBM" olsa da bir seviyedir). Eşitlik testle denetlenir;
         * relay/ BleSosBroadcaster'ı içe aktarmasın diye burada sabittir.
         */
        const val TX_POWER_LEVEL: Int = 1

        /** scanner.start() false döndüğünde ScannerFailed'da kullanılan kod (Android'in kodları 1..6). */
        const val SCAN_START_FAILED_CODE: Int = -1
    }
}

/** Testler için motor başına kuşak sayacı (1, 2, 3, …). Üretimde RelayRunner süreç boyunca tek sayaç verir. */
internal fun localGenerationCounter(): () -> Int {
    val counter = AtomicInteger(0)
    return { counter.incrementAndGet() }
}
