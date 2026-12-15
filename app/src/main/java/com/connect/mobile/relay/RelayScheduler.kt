package com.connect.mobile.relay

import kotlin.random.Random

/**
 * Zamanlayıcıya teklif edilen, iletilmeye hazır paket.
 *
 * @property key örneğin kimliği (oturum + seq + segment).
 * @property ttl iletilecek paketin yeni ttl'i; zamanlayıcı kararlarında KULLANILMAZ.
 * @property hop iletilecek paketin yeni hop'u; zamanlayıcı kararlarında KULLANILMAZ.
 * @property data RelayRules.rewrite'tan çıkmış manufacturerData; içeriği okunmaz, aynı referans yayına geçer.
 */
data class RelayItem(val key: RelayKey, val ttl: Int, val hop: Int, val data: ByteArray) {
    /** Üretilen toString dizinin baytlarını (sağlık, pil vb.) yazardı; gövde loglara sızmasın diye yalnız başlık. */
    override fun toString(): String = "RelayItem(key=$key, ttl=$ttl, hop=$hop)"
}

/** [RelayScheduler.offer] sonucu. Hız sınırı burada yoktur: sınırlanan öğe düşmez, bekler (Accepted). */
sealed interface OfferResult {
    /** Yeni bir iletme döngüsü kuyruğa alındı. */
    data object Accepted : OfferResult

    /** Aynı (oturum, segment) için bekleyen eski seq'in yerine geçti (K7). */
    data class Replaced(val oldSeq: Int) : OfferResult

    /** Kuyruğa alınmadı: STALE ya da QUEUE_FULL. */
    data class Dropped(val why: DropReason) : OfferResult
}

/**
 * Tek bir yayın (bir reklam penceresi).
 *
 * @property attempt döngüdeki kaçıncı yayın (1..retransmissions).
 * @property data teklif edilen dizinin kendisi (kopya değil).
 */
data class RelayTx(val key: RelayKey, val attempt: Int, val data: ByteArray) {
    /** Gövde baytları loglara sızmasın (bkz. [RelayItem.toString]). */
    override fun toString(): String = "RelayTx(key=$key, attempt=$attempt)"
}

/**
 * OSP-101 (S6-2, FR-RL-04/06, NFR-SEC-07): aktarıcının gönderim zamanlayıcısı. Neyin ne zaman yayınlanacağına
 * karar verir; radyoya, saate ve coroutine'lere dokunmaz. Zaman (elapsedRealtime tabanlı) ve rastgelelik
 * dışarıdan verilir.
 *
 * **Altı kural**
 * 1. **Döngü:** kabul edilen öğe tam `retransmissions` kez yayınlanır. 1. yayın kabul + jitter'da, sonraki her
 *    yayın bir öncekinin BİTİŞİ + jitter'da başlar.
 * 2. **Tek yuva (K8):** aynı anda en çok bir yayın uçuştadır; [onTransmitted] gelene dek [due] null döner.
 * 3. **Oturum hız sınırı:** aynı oturumun iki döngü başlangıcı arasında en az `perSessionMinIntervalMs` olur.
 *    Erken gelen öğe düşürülmez, başlangıcı ileri itilir; böylece güncelleme yağmurunda bile son durum iletilir.
 *    Bu yüzden zamanlayıcı DropReason.RATE'i hiç üretmez. Aynı (oturum, segment) için bekleyen öğenin yerine
 *    daha yeni seq geçer (K7); daha yeni olmayan STALE ile düşer.
 * 4. **Sınırlı kuyruk:** `maxPending` dolunca yeni öğe QUEUE_FULL ile düşer; eldekiler asla atılmaz.
 * 5. **Eşit öncelik (AC-18):** sıra yalnızca planlanan başlangıç, eşitlikte kabul sırasıdır. Paketin gövdesi,
 *    hop'u ve ttl'i sıraya, kabule ya da zamana etki etmez; zamanlayıcı paketi ayrıştırmaz.
 * 6. **Yineleme denetimi burada değildir:** çağıran ÖNCE [RelayDedupCache.firstSeen]'i çağırmalı, yalnızca true
 *    dönerse [offer] etmelidir. Bu şart atlanırsa aynı örnek yeni bir döngü başlatabilir (AC-09 bozulur).
 *
 * **Tek coroutine:** bu sınıf bilerek iş parçacığı güvenli değildir; motor bütün çağrıları tek bir
 * coroutine'den yapar.
 *
 * **Belirsiz noktalarda verilen kararlar**
 * - Döngü başlangıcı, [due]'nun 1. yayını fiilen verdiği andır, planlanan an değil. Yuva doluyken geciken bir
 *   döngü planlanan ana göre sayılsaydı iki gerçek başlangıç birbirine sınırdan daha yakın düşebilirdi.
 * - Hız sınırı kişi (sessionId) başınadır, segment başına değil. Aynı oturumun iki segmenti beklerken biri
 *   başlayınca diğeri en az başlangıç + aralığa itilir.
 * - Yerine geçen öğe eskisinin planlanan zamanını ve kabul sırasını devralır, yeni jitter çekilmez. Çekilseydi
 *   sık güncellenen bir oturumun gönderimi her seferinde ertelenir ve hiç başlamayabilirdi.
 * - STALE karşılaştırması yalnızca bekleyen (1. yayını başlamamış) öğeyle yapılır; başlamış döngü yarıda
 *   kesilmez. Kuyruk doluyken de önce yer değiştirme/STALE, sonra QUEUE_FULL değerlendirilir.
 *
 * **Motorun bilmesi gereken sonuçlar**
 * - QUEUE_FULL ile düşen örnek yeniden denenmez: anahtarı teklif edilmeden önce dedup'a yazıldığı için sonraki
 *   kopyaları `dedupExpiryMs` boyunca yineleme sayılır. O oturumdan ancak sonraki seq gelince iletim olur.
 * - Yayın penceresi içinde iptal edilen motor [onTransmitted]'ı çağıramaz. Aynı zamanlayıcı [clear] edilmeden
 *   yeniden kullanılırsa yuva dolu kalır ve [due] hep null döner. Yeniden başlatmadan önce hem zamanlayıcı hem
 *   [RelayDedupCache] temizlenmeli ya da ikisi de yeniden oluşturulmalıdır; dedup temizlenmezse yarıda kalan
 *   örneklerin kopyaları yineleme sayılıp iletilmez.
 *
 * @param random jitter kaynağı (üretimde Random.Default, testte sabit tohum/değer).
 */
class RelayScheduler(private val config: RelayConfig, private val random: Random) {

    /**
     * Elde tutulan bir iletme döngüsü.
     *
     * @property order kabul sırası; başlangıç zamanı eşitse küçük olan önce gider.
     * @property startAtMs sıradaki yayının planlanan başlangıcı.
     * @property attemptsStarted başlamış yayın sayısı; 0 ise döngü henüz bekliyordur ve yeri değiştirilebilir.
     */
    private class Cycle(
        var key: RelayKey,
        var data: ByteArray,
        val order: Long,
        var startAtMs: Long,
        var attemptsStarted: Int = 0,
    ) {
        val waiting: Boolean get() = attemptsStarted == 0
    }

    private class InFlight(val cycle: Cycle, val tx: RelayTx)

    /** Uçuştaki dahil bütün döngüler. En çok maxPending (≤ 256) öğe olduğundan düz tarama yeterlidir. */
    private val cycles = mutableListOf<Cycle>()

    private var inFlight: InFlight? = null

    /** Oturum → son döngünün fiili başlangıcı. Ekleme sırası = zaman sırası (bkz. [recordCycleStart]). */
    private val lastCycleStart = LinkedHashMap<Long, Long>()

    private var nextOrder = 0L

    /** İletilecek öğeyi kuyruğa alır. Yalnızca dedup.firstSeen true döndüyse çağrılmalıdır (kural 6). */
    fun offer(item: RelayItem, nowMs: Long): OfferResult {
        val key = item.key
        val waiting = cycles.firstOrNull {
            it.waiting && it.key.sessionId == key.sessionId && it.key.segIdx == key.segIdx
        }
        if (waiting != null) {
            val oldSeq = waiting.key.seq
            if (!isNewer(key.seq, oldSeq)) return OfferResult.Dropped(DropReason.STALE)
            // Zaman ve kabul sırası bilerek korunur (açlık olmasın).
            waiting.key = key
            waiting.data = item.data
            return OfferResult.Replaced(oldSeq)
        }
        if (cycles.size >= config.maxPending) return OfferResult.Dropped(DropReason.QUEUE_FULL)

        val jittered = nowMs + jitter()
        val rateBound = lastCycleStart[key.sessionId]?.let { it + config.perSessionMinIntervalMs }
        val startAtMs = if (rateBound == null) jittered else maxOf(jittered, rateBound)
        cycles += Cycle(key, item.data, nextOrder++, startAtMs)
        return OfferResult.Accepted
    }

    /**
     * Başlangıç zamanı gelmiş ([nowMs] dahil) ilk yayını verir ve yuvayı doldurur; yoksa ya da bir yayın
     * uçuştaysa null. Dönen yayının penceresi bitince AYNI nesneyle [onTransmitted] çağrılmalıdır.
     */
    fun due(nowMs: Long): RelayTx? {
        if (inFlight != null) return null
        val cycle = cycles.filter { it.startAtMs <= nowMs }
            .minWithOrNull(compareBy({ it.startAtMs }, { it.order }))
            ?: return null

        if (cycle.waiting) recordCycleStart(cycle, nowMs)
        cycle.attemptsStarted++
        val tx = RelayTx(cycle.key, cycle.attemptsStarted, cycle.data)
        inFlight = InFlight(cycle, tx)
        return tx
    }

    /**
     * Yayın penceresi bittiğinde (ya da yayın başlatılamadığında; deneme yine sayılır) çağrılır: sonraki yayını
     * planlar veya döngüyü tamamlar.
     *
     * [tx], [due]'nun verdiği nesnenin kendisi olmalıdır. Uçuştakiyle eşleşmeyen çağrı (yinelenen ya da [clear]
     * sonrası geç gelen) etkisizdir. Karşılaştırma kimlikledir (===): clear sonrası aynı anahtar yeniden teklif
     * edilirse eski yayının geç gelen bitişi yenisini bitmiş saydırmasın.
     */
    fun onTransmitted(tx: RelayTx, nowMs: Long) {
        val current = inFlight ?: return
        if (current.tx !== tx) return
        inFlight = null
        if (current.cycle.attemptsStarted < config.retransmissions) {
            current.cycle.startAtMs = nowMs + jitter()
        } else {
            cycles.remove(current.cycle)
        }
    }

    /**
     * Uçuşta olmayan öğelerin en erken planlanan başlangıcı; öyle bir öğe yoksa null.
     *
     * Bir yayın uçuştayken geçmişte kalmış bir an dönebilir (sıradaki öğe yuvanın boşalmasını bekliyordur).
     * Motor bu durumda zamanlayıcıyı kurmadan ÖNCE [onTransmitted]'ı beklemelidir, yoksa boşa döner.
     */
    fun nextWakeAtMs(): Long? = cycles.filter { it !== inFlight?.cycle }.minOfOrNull { it.startAtMs }

    /**
     * Elde tutulan bütün döngüler: bekleyen + yayınları arasında olan + uçuştaki. `maxPending` de bunu sınırlar;
     * yalnızca bekleyenler sayılsaydı başlamış döngüler sınırsız birikebilirdi (NFR-SEC-07).
     */
    fun pendingCount(): Int = cycles.size

    /**
     * Kuyruğu, uçuştaki yayını ve hız sınırı geçmişini siler. Aktarım durdurulup aynı nesneyle yeniden
     * başlatılacaksa çağrılması ŞARTTIR, yoksa yuva dolu kalabilir; [RelayDedupCache.clear] ile birlikte kullanılır.
     */
    fun clear() {
        cycles.clear()
        inFlight = null
        lastCycleStart.clear()
    }

    /** [config] aralığından (iki uç dahil) düzgün dağılımlı gecikme; testler dağılımı bununla ölçer. */
    internal fun jitter(): Long = random.nextLong(config.jitterMinMs, config.jitterMaxMs + 1)

    /** Hız sınırı geçmişinde tutulan oturum sayısı (bellek sınırını denetleyen test için). */
    internal fun trackedSessionCount(): Int = lastCycleStart.size

    /** Döngünün fiili başlangıcını kaydeder ve aynı oturumun bekleyen öteki segmentlerini ileri iter. */
    private fun recordCycleStart(started: Cycle, nowMs: Long) {
        val interval = config.perSessionMinIntervalMs
        // Aralığı dolmuş kayıtlar artık kimseyi sınırlamaz; ayıklanmazsa harita görülen her oturumla büyürdü.
        // remove + put sayesinde en eski kayıt hep baştadır, ilk dolmamış kayıtta durulur.
        val entries = lastCycleStart.entries.iterator()
        while (entries.hasNext() && nowMs - entries.next().value >= interval) entries.remove()

        val sessionId = started.key.sessionId
        lastCycleStart.remove(sessionId)
        lastCycleStart[sessionId] = nowMs
        for (other in cycles) {
            if (other !== started && other.waiting && other.key.sessionId == sessionId) {
                other.startAtMs = maxOf(other.startAtMs, nowMs + interval)
            }
        }
    }

    private companion object {
        const val SEQ_MASK = 0xFFFF
        const val SEQ_HALF_RANGE = 0x7FFF

        /** 16 bitlik seri aritmetik: seq 65535'ten 0'a sarar, o yüzden düz `a > b` yanlış olurdu. */
        fun isNewer(a: Int, b: Int): Boolean = ((a - b) and SEQ_MASK) in 1..SEQ_HALF_RANGE
    }
}
