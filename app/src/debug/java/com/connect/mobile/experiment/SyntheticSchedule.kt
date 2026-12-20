package com.connect.mobile.experiment

import com.connect.mobile.sos.broadcast.AdvParams
import com.connect.mobile.sos.broadcast.AdvPhase
import com.connect.mobile.sos.broadcast.BleAdvertiserPort
import com.connect.mobile.sos.broadcast.BleCallbacks
import com.connect.mobile.sos.broadcast.BleFailure
import com.connect.mobile.sos.broadcast.BleStatus
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random

/** Sentetik çalıştırmanın sonucu (debug ekranı gösterir). */
sealed interface SyntheticOutcome {
    /** durationMin doldu. */
    data object Completed : SyntheticOutcome

    /** Yayın başlatılamadı (start hatası ya da onStarted hata durumu). */
    data class StartFailed(val failure: BleFailure) : SyntheticOutcome

    /** Süre dolmadan durduruldu (OSP-103). */
    data class Aborted(val reason: SyntheticAbort) : SyntheticOutcome
}

/**
 * OSP-108 (S6-9, AC-S6-9.1, T-9.1/T-9.2): sentetik üretecin zamanlaması, servisten ayrılmış saf sınıf (sanal saatle
 * test edilir). Tek reklam yuvası kullanır.
 *
 * - Başlangıçta (t = 0) her oturumun seq'i 1'dir; ilk oturumun paketi `advertiser.start` ile LOW_LATENCY'de yayına
 *   çıkar. Oturum başına seq her `60 000 / ratePerMin` ms'de bir artar: seq(t) = 1 + ⌊t · rate / 60 000⌋ (tam sayı
 *   bölmesiyle biriken kayma olmasın diye aralık çarpılarak değil, oranla hesaplanır; 7/dk, 10 dk → tam 70 seq).
 * - Tek oturum: yalnızca seq değişince `setData`, k. değişim ⌈k · 60 000 / rate⌉ ms'de (T-9.1: 6/dk, 10 dk → 59 setData,
 *   seq 2..60).
 * - sessions > 1: oturumlar yuvayı 1 sn'lik dilimlerle paylaşır; dilim k'de oturum (k mod n) kendi güncel seq'iyle
 *   `setData` edilir. Oturumlar gövdeleri sırayla kullanır (oturum i → bodies[i mod bodies.size]).
 * - `update` satırı, bir (oturum, seq) ilk kez yayına çıktığında yazılır: `setData` isteği değil, `onDataSet(SUCCESS)`
 *   geri çağrısı (kurbanın broadcast_log'u gibi; S5 "when setData succeeds", S6-10 t0). İstekler sırayla yanıtlanır
 *   (tek reklam kümesi), bekleyenler FIFO kuyrukta eşlenir.
 * - durationMin dolunca (tam `durationMs`'te) ya da iptalde `advertiser.stop` ve oturum başına `stop` satırı.
 *
 * OSP-103 düzeltmeleri (normal zamanlama ve günlük şeması değişmedi):
 * - Geç uyanılırsa (CPU uykusu) kaçırılan değişimler toplu gönderilmez: sıradaki `setData` saate göre GÜNCEL seq'i taşır;
 *   hiç yayına çıkmayan seq'in `update` satırı olmaz.
 * - İlk değişimden önce `onStarted` en çok [START_CONFIRM_MS] beklenir; hata ya da sessizlik hemen StartFailed'dir.
 * - Arka arkaya [MAX_CONSECUTIVE_FAILURES] setData hatası ya da [abortSignals]'dan bir neden çalışmayı Aborted ile
 *   bitirir.
 *
 * @param clock elapsedRealtime tabanlı saat (testte sanal zaman; `delay` ile aynı taban).
 * @param abortSignals çalışma sürerken dinlenir; ilk değer çalışmayı bitirir.
 * @param onFailures başarısız setData sayısı her arttığında yeni toplam (geri çağrı iş parçacığından da gelebilir).
 */
class SyntheticSchedule(
    private val config: SyntheticConfig,
    private val advertiser: BleAdvertiserPort,
    private val log: SyntheticLog,
    private val clock: () -> Long,
    random: Random,
    private val generation: Int = 1,
    private val abortSignals: Flow<SyntheticAbort> = emptyFlow(),
    private val onFailures: (Int) -> Unit = {},
) {
    /** Bu çalıştırmanın oturumları (kimlik + gövde). */
    val sessions: List<Session> = SyntheticPackets.sessionIds(config.sessions, random).mapIndexed { i, sid ->
        Session(sid, config.bodies[i % config.bodies.size])
    }

    data class Session(val sessionId: Long, val body: SyntheticBody)

    /** Yayına çıkmış son seq (oturum sırası). Geri çağrı iş parçacığından da yazılır: [lock] altında. */
    private val lastAired = IntArray(sessions.size)
    private val aired = HashSet<Pair<Long, Int>>()

    /** Yanıt bekleyen setData istekleri (oturum sırası, seq); onDataSet sırayla tüketir. */
    private val pending = ArrayDeque<Pair<Int, Int>>()
    private val lock = Any()

    /** stop satırları yazıldıktan sonra gelen geç geri çağrılar günlüğe yazılmaz. */
    private var finished = false

    private val startStatus = MutableStateFlow<BleStatus?>(null)
    private val abort = MutableStateFlow<SyntheticAbort?>(null)

    /** Son başarılı setData'dan beri art arda hata sayısı ([lock] altında). */
    private var consecutiveFailures = 0

    /** Başarısız setData sayısı (debug ekranı). */
    @Volatile var setDataFailures: Int = 0
        private set

    private val callbacks = object : BleCallbacks {
        override fun onStarted(generation: Int, status: BleStatus, txDbm: Int) {
            synchronized(lock) {
                if (finished) return
                if (status == BleStatus.SUCCESS) {
                    lastAired[0] = maxOf(lastAired[0], 1)
                    aired += sessions[0].sessionId to 1
                    log.onAir(sessions[0].sessionId, 1, PHASE, txDbm)
                }
            }
            startStatus.value = status
        }

        override fun onStopped(generation: Int) = Unit
        override fun onDataSet(generation: Int, status: BleStatus) {
            if (generation != this@SyntheticSchedule.generation) return
            synchronized(lock) {
                val (index, seq) = pending.removeFirstOrNull() ?: return
                if (finished) return
                if (status == BleStatus.SUCCESS) {
                    consecutiveFailures = 0
                    lastAired[index] = seq
                    val s = sessions[index]
                    if (aired.add(s.sessionId to seq)) log.update(s.sessionId, seq, PHASE)
                    return
                }
            }
            setDataFailed()
        }
        override fun onParamsUpdated(generation: Int, status: BleStatus) = Unit
        override fun onEnabled(generation: Int, enabled: Boolean, status: BleStatus) = Unit
    }

    /** Seq(t) = 1 + ⌊t · rate / 60 000⌋; t başlangıçtan geçen ms. */
    fun seqAt(elapsedSinceStartMs: Long): Int = (1 + elapsedSinceStartMs * config.ratePerMin / MINUTE_MS).toInt()

    /** Tek oturumda k. seq değişiminin anı: ⌈k · 60 000 / rate⌉. */
    private fun changeAt(k: Long): Long = (k * MINUTE_MS + config.ratePerMin - 1) / config.ratePerMin

    /** k. yayın değişiminin anı (tek oturumda seq değişimi, çok oturumda dilim başı). */
    private fun tickAt(k: Long): Long = if (sessions.size == 1) changeAt(k) else k * SLOT_MS

    /** [elapsed] anında yayında olması gereken değişimin sırası ([tickAt]'in tersi). */
    private fun tickDueAt(elapsed: Long): Long =
        if (sessions.size == 1) elapsed * config.ratePerMin / MINUTE_MS else elapsed / SLOT_MS

    suspend fun run(): SyntheticOutcome {
        val t0 = clock()
        for (s in sessions) log.start(s.sessionId, 1, PHASE)
        val first = sessions[0]
        val startFailure = try {
            advertiser.start(generation, AdvParams(PHASE, TX_POWER_LEVEL), bytes(first, 1), callbacks)
        } catch (_: RuntimeException) {
            BleFailure.Other
        }
        if (startFailure != null) {
            for (s in sessions) log.stop(s.sessionId, 0)
            return SyntheticOutcome.StartFailed(startFailure)
        }
        try {
            return coroutineScope {
                val watcher = launch { abortSignals.collect { abort.compareAndSet(null, it) } }
                try {
                    runTicks(t0)
                } finally {
                    watcher.cancel()
                }
            }
        } finally {
            try {
                advertiser.stop(generation)
            } catch (_: RuntimeException) {
                // Port istisna atmaz; durdurma her durumda denenir.
            }
            synchronized(lock) {
                finished = true
                sessions.forEachIndexed { i, s -> log.stop(s.sessionId, lastAired[i]) }
            }
        }
    }

    private suspend fun runTicks(t0: Long): SyntheticOutcome {
        awaitStart()?.let { return it }
        var tick = 1L
        while (tickAt(tick) < config.durationMs) {
            waitUntil(t0 + tickAt(tick))?.let { return SyntheticOutcome.Aborted(it) }
            // Geç uyanıldıysa kaçırılanlar atlanır; delay birkaç ms erken dönerse geri gidilmez.
            tick = maxOf(tick, tickDueAt(clock() - t0))
            if (tickAt(tick) >= config.durationMs) break
            val index = if (sessions.size == 1) 0 else (tick % sessions.size).toInt()
            air(index, seqAt(tickAt(tick)))
            tick++
        }
        return waitUntil(t0 + config.durationMs)?.let { SyntheticOutcome.Aborted(it) } ?: SyntheticOutcome.Completed
    }

    /** null: yayında. onStarted hatası, sessizlik (Watchdog) ya da durdurma nedeni sonucu hemen verir. */
    private suspend fun awaitStart(): SyntheticOutcome? {
        if (startStatus.value == null) {
            withTimeoutOrNull(START_CONFIRM_MS) {
                combine(startStatus, abort) { started, aborted -> started != null || aborted != null }.first { it }
            }
        }
        abort.value?.let { return SyntheticOutcome.Aborted(it) }
        return when (val status = startStatus.value) {
            BleStatus.SUCCESS -> null
            null -> SyntheticOutcome.StartFailed(BleFailure.Watchdog)
            else -> SyntheticOutcome.StartFailed(BleFailure.Status(status))
        }
    }

    private fun setDataFailed() {
        val total = synchronized(lock) {
            if (++consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) abort.compareAndSet(null, SyntheticAbort.SET_DATA_FAILED)
            ++setDataFailures
        }
        onFailures(total)
    }

    private fun air(index: Int, seq: Int) {
        val s = sessions[index]
        // Geri çağrı eşzamanlı da gelebilir: istek, setData'dan önce kuyruğa girer.
        val request = index to seq
        synchronized(lock) { pending.addLast(request) }
        val failure = try {
            advertiser.setData(generation, bytes(s, seq))
        } catch (_: RuntimeException) {
            BleFailure.Other
        }
        if (failure != null) {
            synchronized(lock) { pending.remove(request) }
            setDataFailed()
        }
    }

    private fun bytes(s: Session, seq: Int): ByteArray =
        SyntheticPackets.manufacturerData(s.sessionId, seq, s.body, config.ttl, config.hop)

    /** [target] anına kadar bekler; arada durdurma nedeni çıkarsa hemen onunla döner. */
    private suspend fun waitUntil(target: Long): SyntheticAbort? {
        val wait = target - clock()
        if (wait > 0L) withTimeoutOrNull(wait) { abort.first { it != null } }
        return abort.value
    }

    companion object {
        /** Jira S6-9 madde 4: LOW_LATENCY. */
        val PHASE: AdvPhase = AdvPhase.LOW_LATENCY

        /** sessions > 1 iken oturum başına yuva dilimi (Jira: "1 s each"). */
        const val SLOT_MS: Long = 1_000L

        /** Yayının başladığı bu sürede onaylanmazsa çalışma StartFailed ile biter. */
        const val START_CONFIRM_MS: Long = 2_000L

        const val MAX_CONSECUTIVE_FAILURES: Int = 3

        private const val MINUTE_MS: Long = 60_000L

        /** Kurbanın BleSosBroadcaster.TX_POWER_HIGH_DBM değeri (AdvertisingSetParameters.TX_POWER_HIGH = 1). */
        const val TX_POWER_LEVEL: Int = 1
    }
}
