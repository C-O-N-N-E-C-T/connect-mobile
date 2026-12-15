package com.connect.mobile.relay

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

/**
 * OSP-101 (S6-2, FR-RL-04/06, AC-09, AC-18): gönderim zamanlayıcısı, tamamen sanal zamanda. Test adları Jira
 * OSP-101 kartının T-2.x numaralarıdır.
 */
class RelaySchedulerTest {
    /** Jitter'ı 0 olan ayar: zamanlar elle hesaplanabilir. */
    private val noJitter = RelayConfig(jitterMinMs = 0, jitterMaxMs = 0)

    private fun scheduler(config: RelayConfig = noJitter, random: Random = FixedRandom(0)) = RelayScheduler(config, random)

    /** Bir yayının fiili başlangıcı. */
    private data class Start(val atMs: Long, val session: Long, val seq: Int, val attempt: Int)

    /**
     * Motorun yapacağı işi sanal zamanda yapar: yayını başlatır, txWindowMs sonra bitirir, sıradaki uyanmaya
     * atlar. Aynı ana denk gelirse sıra: biten yayın, gelen öğeler, yeni yayın. [untilMs] dahildir.
     */
    private fun drive(
        scheduler: RelayScheduler,
        config: RelayConfig,
        offers: List<Pair<Long, RelayItem>>,
        untilMs: Long = Long.MAX_VALUE,
        offer: (RelayItem, Long) -> Unit = { item, now -> scheduler.offer(item, now) },
        afterStep: (inFlight: Boolean) -> Unit = {},
    ): List<Start> {
        val clock = ManualClock()
        val queue = ArrayDeque(offers.sortedBy { it.first })
        val starts = mutableListOf<Start>()
        var flying: RelayTx? = null
        var endsAt = 0L
        while (true) {
            val next = listOfNotNull(
                queue.firstOrNull()?.first,
                if (flying != null) endsAt else scheduler.nextWakeAtMs(),
            ).minOrNull() ?: break
            if (next > untilMs) break
            clock.advanceTo(maxOf(next, clock.nowMs))
            val now = clock.nowMs
            flying?.let { if (endsAt <= now) { scheduler.onTransmitted(it, now); flying = null } }
            while (queue.isNotEmpty() && queue.first().first <= now) offer(queue.removeFirst().second, now)
            scheduler.due(now)?.let {
                flying = it
                endsAt = now + config.txWindowMs
                starts += Start(now, it.key.sessionId, it.key.seq, it.attempt)
            }
            afterStep(flying != null)
        }
        return starts
    }

    private fun accepted(result: OfferResult) = assertEquals(OfferResult.Accepted, result)

    private fun dropped(why: DropReason, result: OfferResult) = assertEquals(OfferResult.Dropped(why), result)

    // --- Döngü ve jitter ---

    /** T-2.3, T-2.6, T-2.7: kopya yeni döngü başlatmaz; 50 kopya tek döngü, tam 3 yayın, sonunda pendingCount 0. */
    @Test fun t2_3_duplicatesNeverStartAnotherCycle() {
        val config = RelayConfig()
        val scheduler = scheduler(config, FixedRandom(100))
        val dedup = RelayDedupCache(config.dedupCapacity, config.dedupExpiryMs)
        var offered = 0
        val copies = (0..50).map { i -> i * 200L to relayItem(seq = 7, hop = 1 + i % 5) }
        val starts = drive(scheduler, config, copies, offer = { item, now ->
            if (dedup.firstSeen(item.key, now)) {
                offered++
                scheduler.offer(item, now)
            }
        })
        assertEquals(1, offered)
        assertEquals(listOf(1, 2, 3), starts.map { it.attempt })
        assertEquals(0, scheduler.pendingCount())
        assertNull(scheduler.nextWakeAtMs())
    }

    /** T-2.8: yayın sayısı = retransmissions. */
    @Test fun t2_8_exactlyConfiguredNumberOfTransmissions() {
        for (n in listOf(1, 2, 5)) {
            val config = noJitter.copy(retransmissions = n)
            val scheduler = scheduler(config)
            val starts = drive(scheduler, config, listOf(0L to relayItem()))
            assertEquals((1..n).toList(), starts.map { it.attempt })
            assertEquals(0, scheduler.pendingCount())
            assertNull(scheduler.due(1_000_000))
        }
    }

    /** T-2.9: 1. yayın kabul + jitter'da, sonrakiler önceki yayının bitişi + jitter'da. */
    @Test fun t2_9_everyAttemptIsJittered() {
        val scheduler = scheduler(RelayConfig(), FixedRandom(100, 1_000, 550))
        accepted(scheduler.offer(relayItem(), 0))
        assertNull(scheduler.due(99))
        val first = scheduler.due(100)!!
        assertEquals(1, first.attempt)
        scheduler.onTransmitted(first, 2_100)

        assertEquals(3_100L, scheduler.nextWakeAtMs())
        assertNull(scheduler.due(3_099))
        val second = scheduler.due(3_100)!!
        assertEquals(2, second.attempt)
        scheduler.onTransmitted(second, 5_100)

        assertNull(scheduler.due(5_649))
        val third = scheduler.due(5_650)!!
        assertEquals(3, third.attempt)
        scheduler.onTransmitted(third, 7_650)
        assertEquals(0, scheduler.pendingCount())
    }

    /** T-2.10: 10 000 çekilişte iki uç da görülür, ortalama 550 ± 15. */
    @Test fun t2_10_jitterIsUniformAndInclusive() {
        val scheduler = scheduler(RelayConfig(), Random(1))
        val draws = List(10_000) { scheduler.jitter() }
        assertEquals(100L, draws.min())
        assertEquals(1_000L, draws.max())
        assertEquals(550.0, draws.average(), 15.0)
    }

    /** T-2.11: jitter 0 ise hemen. */
    @Test fun t2_11_zeroJitterIsImmediatelyDue() {
        val scheduler = scheduler()
        accepted(scheduler.offer(relayItem(), 0))
        assertEquals(1, scheduler.due(0)?.attempt)
    }

    // --- Oturum hız sınırı ---

    /** T-2.12: sınır tam lastCycleStart + aralık. */
    @Test fun t2_12_rateWindowBoundaryIsExact() {
        val scheduler = scheduler(noJitter.copy(retransmissions = 1))
        accepted(scheduler.offer(relayItem(seq = 1), 0))
        val first = scheduler.due(0)!!
        accepted(scheduler.offer(relayItem(seq = 2), 1_000))
        assertEquals(5_000L, scheduler.nextWakeAtMs())
        scheduler.onTransmitted(first, 2_000)
        assertNull(scheduler.due(4_999))
        val tx = scheduler.due(5_000)!!
        assertEquals(2 to 1, tx.key.seq to tx.attempt)
    }

    /** T-2.13: başka oturum sınırdan etkilenmez, yalnızca tek yuvayı bekler. */
    @Test fun t2_13_otherSessionIsNotRateLimited() {
        val scheduler = scheduler()
        scheduler.offer(relayItem(sessionId = 1), 0)
        val first = scheduler.due(0)!!
        accepted(scheduler.offer(relayItem(sessionId = 2), 1_000))
        assertEquals(1_000L, scheduler.nextWakeAtMs())
        assertNull(scheduler.due(1_000))
        scheduler.onTransmitted(first, 2_000)
        assertEquals(2L, scheduler.due(2_000)?.key?.sessionId)
    }

    /** T-2.14: 60 sn boyunca 100 ms'de bir yeni seq; tam 13 başlangıç, aralar tam 5000 ms. */
    @Test fun t2_14_floodFromOneSession() {
        val config = noJitter.copy(retransmissions = 1)
        val scheduler = scheduler(config)
        val offers = (0 until 600).map { it * 100L to relayItem(seq = it) }
        var maxWaiting = 0
        val starts = drive(scheduler, config, offers, untilMs = 60_000, afterStep = { inFlight ->
            // pendingCount uçuştakini de sayar; "bekleyen en çok 1" koşulu henüz başlamamış öğe içindir.
            maxWaiting = maxOf(maxWaiting, scheduler.pendingCount() - if (inFlight) 1 else 0)
        })
        assertEquals(13, starts.size)
        assertEquals(List(12) { 5_000L }, starts.zipWithNext { a, b -> b.atMs - a.atMs })
        assertEquals("son durum iletilmeli", 599, starts.last().seq)
        assertEquals(1, maxWaiting)
    }

    /** T-2.15: 10 sn'de bir güncelleme varsayılan ayarlarla hiç engellenmez (AC-07). */
    @Test fun t2_15_defaultsDoNotBlockNormalRate() {
        val config = RelayConfig()
        val scheduler = scheduler(config, Random(3))
        val starts = drive(scheduler, config, (0 until 60).map { it * 10_000L to relayItem(seq = it) })
        val cycleStarts = starts.filter { it.attempt == 1 }
        assertEquals((0 until 60).toList(), cycleStarts.map { it.seq })
        for (minute in 0L until 10L) {
            val count = cycleStarts.count { it.atMs / 60_000 == minute }
            assertTrue("$minute. dakikada $count başlangıç", count >= 5)
        }
        assertEquals(180, starts.size)
    }

    /** Aynı oturumun iki segmenti birlikte beklerken biri başlayınca diğeri başlangıç + aralığa itilir. */
    @Test fun twoSegmentsOfOneSessionShareTheRateLimit() {
        val config = noJitter.copy(retransmissions = 1)
        val scheduler = scheduler(config)
        accepted(scheduler.offer(relayItem(segIdx = 0), 0))
        accepted(scheduler.offer(relayItem(segIdx = 1), 0))
        // Planlanan an 0 olsa da 1. yayın fiilen 300'de veriliyor; aralık 300'den sayılmalı.
        val first = scheduler.due(300)!!
        assertEquals(0, first.key.segIdx)
        assertEquals(5_300L, scheduler.nextWakeAtMs())
        scheduler.onTransmitted(first, 2_300)
        assertNull(scheduler.due(5_299))
        assertEquals(1, scheduler.due(5_300)?.key?.segIdx)
    }

    /** Hız sınırı döngünün planlanan değil fiili başlangıcından sayılır (yuva doluyken ya da motor geç uyanınca). */
    @Test fun rateLimitCountsFromActualStart() {
        val scheduler = scheduler()
        scheduler.offer(relayItem(seq = 1), 0)
        assertNotNull(scheduler.due(700))
        accepted(scheduler.offer(relayItem(seq = 2), 1_000))
        assertEquals(5_700L, scheduler.nextWakeAtMs())
    }

    /**
     * Sonraki döngülerin başlangıcı max(teklif + jitter, son başlangıç + aralık): aralık çoktan dolmuşsa jitter
     * yine uygulanır (a); aralık belirleyiciyse jitter üstüne ayrıca eklenmez (b).
     */
    @Test fun laterCyclesUseTheLaterOfJitterAndRateBound() {
        fun startedAt300(): Pair<RelayScheduler, RelayTx> {
            val scheduler = scheduler(RelayConfig(retransmissions = 1), FixedRandom(300))
            accepted(scheduler.offer(relayItem(seq = 1), 0))
            return scheduler to scheduler.due(300)!!
        }
        val (idle, finished) = startedAt300()
        idle.onTransmitted(finished, 2_300)
        accepted(idle.offer(relayItem(seq = 2), 10_000))
        assertEquals(10_300L, idle.nextWakeAtMs())

        val (limited, _) = startedAt300()
        accepted(limited.offer(relayItem(seq = 2), 1_000))
        assertEquals(5_300L, limited.nextWakeAtMs())
    }

    /** Hız sınırı yalnızca döngü başlangıcını iter; başlamış döngünün sonraki denemesi ertelenmez. */
    @Test fun startedCycleIsNotDelayedByOtherSegmentStarting() {
        val scheduler = scheduler(noJitter.copy(retransmissions = 5))
        scheduler.offer(relayItem(segIdx = 0), 0)
        scheduler.offer(relayItem(segIdx = 1), 0)
        for (now in listOf(0L, 2_000L, 4_000L)) {
            val tx = scheduler.due(now)!!
            assertEquals(0, tx.key.segIdx)
            scheduler.onTransmitted(tx, now + 2_000)
        }
        // 6000'de: segment 1 (planı 5000) başlar, segment 0'ın 4. denemesi (planı 6000) yuvayı bekler.
        val other = scheduler.due(6_000)!!
        assertEquals(1 to 1, other.key.segIdx to other.attempt)
        assertEquals("11 000'e itilmemeli", 6_000L, scheduler.nextWakeAtMs())
        scheduler.onTransmitted(other, 8_000)
        assertEquals(0 to 4, scheduler.due(8_000)?.let { it.key.segIdx to it.attempt })
    }

    /** Jitter aralıktan uzunsa itme, öteki segmentin zaten daha geç olan zamanını öne çekmez. */
    @Test fun rateLimitPushNeverMovesAStartEarlier() {
        val config = RelayConfig(jitterMinMs = 0, jitterMaxMs = 5_000, perSessionMinIntervalMs = 1_000)
        val scheduler = scheduler(config, FixedRandom(0, 5_000))
        scheduler.offer(relayItem(segIdx = 0), 0)
        scheduler.offer(relayItem(segIdx = 1), 0)
        assertEquals(0, scheduler.due(0)?.key?.segIdx)
        assertEquals(5_000L, scheduler.nextWakeAtMs())
    }

    /** Hız sınırı haritası görülen her oturumla büyümez; aralığı dolanlar ayıklanır. */
    @Test fun rateHistoryIsPruned() {
        val config = noJitter.copy(retransmissions = 1)
        val scheduler = scheduler(config)
        var maxTracked = 0
        drive(scheduler, config, (1L..200L).map { it * 2_000 to relayItem(sessionId = it) }, afterStep = {
            maxTracked = maxOf(maxTracked, scheduler.trackedSessionCount())
        })
        // 5000 ms'lik aralığa 2000 ms arayla en çok 3 başlangıç sığar.
        assertEquals(3, maxTracked)
    }

    // --- Yer değiştirme ve STALE ---

    /** T-2.16: yeni seq bekleyenin yerine geçer, eski seq düşer, yalnızca 11 iletilir. */
    @Test fun t2_16_newerReplacesOlderIsStale() {
        val scheduler = scheduler(noJitter.copy(retransmissions = 1))
        scheduler.offer(relayItem(seq = 5), 0)
        scheduler.onTransmitted(scheduler.due(0)!!, 2_000)
        accepted(scheduler.offer(relayItem(seq = 10), 2_000))
        val newest = relayItem(seq = 11, data = ByteArray(20) { 11 })
        assertEquals(OfferResult.Replaced(10), scheduler.offer(newest, 2_100))
        dropped(DropReason.STALE, scheduler.offer(relayItem(seq = 9), 2_200))
        assertEquals(1, scheduler.pendingCount())

        val tx = scheduler.due(5_000)!!
        assertEquals(11, tx.key.seq)
        assertSame("yeni öğenin baytları gitmeli", newest.data, tx.data)
        scheduler.onTransmitted(tx, 7_000)
        assertEquals(0, scheduler.pendingCount())
    }

    /** T-2.17: 16 bitlik seri aritmetiğin sarma ve yarı aralık sınırları. */
    @Test fun t2_17_sequenceWrapAround() {
        fun offerOver(waiting: Int, incoming: Int): OfferResult {
            val scheduler = scheduler()
            accepted(scheduler.offer(relayItem(seq = waiting), 0))
            return scheduler.offer(relayItem(seq = incoming), 0)
        }
        assertEquals(OfferResult.Replaced(65_535), offerOver(waiting = 65_535, incoming = 0))
        dropped(DropReason.STALE, offerOver(waiting = 32_767, incoming = 0))
        dropped(DropReason.STALE, offerOver(waiting = 0, incoming = 32_768))
        assertEquals(OfferResult.Replaced(0), offerOver(waiting = 0, incoming = 32_767))
    }

    /** Aynı seq "daha yeni" değildir (normalde dedup zaten eler). */
    @Test fun sameSeqAsWaitingIsStale() {
        val scheduler = scheduler()
        scheduler.offer(relayItem(seq = 10), 0)
        dropped(DropReason.STALE, scheduler.offer(relayItem(seq = 10), 0))
    }

    /** T-2.18: başlamış döngü yeni seq geldi diye kesilmez. */
    @Test fun t2_18_startedCycleIsNotCut() {
        val scheduler = scheduler()
        val results = mutableListOf<OfferResult>()
        val starts = drive(
            scheduler, noJitter, listOf(0L to relayItem(seq = 10), 1_000L to relayItem(seq = 11)),
            offer = { item, now -> results += scheduler.offer(item, now) },
        )
        assertEquals(listOf(OfferResult.Accepted, OfferResult.Accepted), results)
        assertEquals(
            listOf(
                Start(0, 1, 10, 1), Start(2_000, 1, 10, 2), Start(4_000, 1, 10, 3),
                Start(6_000, 1, 11, 1), Start(8_000, 1, 11, 2), Start(10_000, 1, 11, 3),
            ),
            starts,
        )
    }

    /**
     * Jitter'ın alt sınırından (100 ms) daha sık güncelleme gelse de gönderim ertelenmez: yerine geçen öğe ilk
     * planlanan zamanı devralır ve yeni jitter çekilmez.
     */
    @Test fun frequentUpdatesDoNotStarveTheSession() {
        val random = FixedRandom(1_000)
        val scheduler = scheduler(RelayConfig(), random)
        accepted(scheduler.offer(relayItem(seq = 0), 0))
        for (i in 1..19) {
            assertEquals(OfferResult.Replaced(i - 1), scheduler.offer(relayItem(seq = i), i * 50L))
            assertEquals(1_000L, scheduler.nextWakeAtMs())
        }
        assertEquals(1, random.draws)
        assertEquals(19, scheduler.due(1_000)?.key?.seq)
    }

    /** Yerine geçen öğe kabul sırasını da devralır: aynı ana planlı başka oturumun arkasına düşmez. */
    @Test fun replacementKeepsAcceptanceOrder() {
        val scheduler = scheduler()
        scheduler.offer(relayItem(sessionId = 1, seq = 1), 0)
        scheduler.offer(relayItem(sessionId = 2, seq = 1), 0)
        assertEquals(OfferResult.Replaced(1), scheduler.offer(relayItem(sessionId = 1, seq = 2), 0))
        assertEquals(RelayKey(1, 2, 0), scheduler.due(0)?.key)
    }

    // --- Sınırlı kuyruk ---

    /** T-2.19: dolu kuyruk yeni öğeyi reddeder, eldekileri atmaz; yer değiştirme doluyken de olur. */
    @Test fun t2_19_fullQueueRejectsNewButAllowsReplacement() {
        val config = noJitter.copy(maxPending = 2, retransmissions = 1)
        val scheduler = scheduler(config)
        accepted(scheduler.offer(relayItem(sessionId = 1, seq = 5), 0))
        accepted(scheduler.offer(relayItem(sessionId = 2, seq = 5), 0))
        dropped(DropReason.QUEUE_FULL, scheduler.offer(relayItem(sessionId = 3, seq = 5), 0))
        assertEquals(2, scheduler.pendingCount())
        // Doluyken bile önce STALE bakılır: neden QUEUE_FULL değil STALE'dir.
        dropped(DropReason.STALE, scheduler.offer(relayItem(sessionId = 1, seq = 4), 0))
        assertEquals(OfferResult.Replaced(5), scheduler.offer(relayItem(sessionId = 1, seq = 6), 0))

        val starts = drive(scheduler, config, emptyList())
        assertEquals(listOf(1L to 6, 2L to 5), starts.map { it.session to it.seq })
    }

    /** Uçuştaki ve yayınları arasındaki döngüler de kotaya sayılır; yer ancak döngü tamamlanınca açılır. */
    @Test fun startedCyclesCountTowardsTheLimit() {
        val scheduler = scheduler(noJitter.copy(maxPending = 1, retransmissions = 2))
        scheduler.offer(relayItem(sessionId = 1), 0)
        val first = scheduler.due(0)!!
        assertEquals(1, scheduler.pendingCount())
        dropped(DropReason.QUEUE_FULL, scheduler.offer(relayItem(sessionId = 2), 1_000))
        scheduler.onTransmitted(first, 2_000)
        assertEquals(1, scheduler.pendingCount())
        dropped(DropReason.QUEUE_FULL, scheduler.offer(relayItem(sessionId = 2), 2_000))
        scheduler.onTransmitted(scheduler.due(2_000)!!, 4_000)
        assertEquals(0, scheduler.pendingCount())
        accepted(scheduler.offer(relayItem(sessionId = 2), 4_000))
    }

    // --- Eşit öncelik ---

    /** Gövdesi [body] ile, routing baytı ttl/hop ile doldurulmuş ham paket; ilk 9 bayt hep aynı. */
    private fun content(ttl: Int, hop: Int, vararg body: Int): Triple<Int, Int, ByteArray> {
        val data = ByteArray(20)
        data[9] = ((ttl shl 4) or hop).toByte()
        body.forEachIndexed { i, b -> data[10 + i] = b.toByte() }
        return Triple(ttl, hop, data)
    }

    /** İçerik çiftleri: (1) yalnızca gövde, (2) yalnızca hop/ttl farklı. Gövde sırası §6.1 (indeks 10..19). */
    private val contentPairs = listOf(
        // kişi sayısı, pil, süre(2), basınç(2), bayraklar, rıza maskesi, sağlık(2)
        content(4, 1, 1, 5, 0, 1, 0, 0, 0x00, 0x00, 0x00, 0x00) to
            content(4, 1, 255, 100, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF),
        content(5, 0, 7, 42) to content(1, 4, 7, 42),
    )

    private fun itemOf(session: Long, content: Triple<Int, Int, ByteArray>) =
        relayItem(sessionId = session, ttl = content.first, hop = content.second, data = content.third)

    /**
     * T-2.20 (a). Karttaki "iletim sırası = teklif sırası" yalnızca başlangıç zamanları eşitken geçerlidir:
     * asıl kural "önce başlangıç zamanı, sonra kabul sırası"dır ve rastgele jitter iki öğeye farklı gecikme
     * çekince sonra gelen doğal olarak öne geçebilir. Bu yüzden iki bölüm var; burada jitter sabit (min == max)
     * ve hangi içerik önce teklif edilirse edilsin sıra teklif sırasıdır.
     */
    @Test fun t2_20a_orderIsOfferOrderWhenJitterIsFixed() {
        val config = RelayConfig(jitterMinMs = 300, jitterMaxMs = 300)
        for (seed in 0 until 1_000) for ((x, y) in contentPairs) {
            fun run(first: RelayItem, second: RelayItem): List<Start> =
                drive(scheduler(config, Random(seed)), config, listOf(0L to first, 0L to second))

            val xFirst = run(itemOf(1, x), itemOf(2, y))
            val yFirst = run(itemOf(2, y), itemOf(1, x))
            assertEquals(listOf(1L, 2L, 1L, 2L, 1L, 2L), xFirst.map { it.session })
            assertEquals(listOf(2L, 1L, 2L, 1L, 2L, 1L), yFirst.map { it.session })
            assertEquals(xFirst.map { it.atMs }, yFirst.map { it.atMs })
        }
    }

    /**
     * T-2.20 (b). Jitter'lı halde sıra tohumdan tohuma değişebilir ama İÇERİKTEN bağımsız olmalıdır: aynı tohumla
     * iki oturumun gövdeleri (ya da hop/ttl'leri) yer değiştirince her yayının zamanı ve oturumu birebir aynıdır.
     */
    @Test fun t2_20b_contentNeverChangesOrderOrTiming() {
        val config = RelayConfig()
        var overtakes = 0
        for (seed in 0 until 1_000) for ((x, y) in contentPairs) {
            fun run(c1: Triple<Int, Int, ByteArray>, c2: Triple<Int, Int, ByteArray>): List<Start> =
                drive(scheduler(config, Random(seed)), config, listOf(0L to itemOf(1, c1), 0L to itemOf(2, c2)))

            val original = run(x, y)
            assertEquals(6, original.size)
            assertEquals("seed=$seed", original, run(y, x))
            if (original.first().session == 2L) overtakes++
        }
        // Yukarıdaki açıklamanın kanıtı: jitter bazı tohumlarda gerçekten ikinci teklifi öne geçirir.
        assertTrue(overtakes in 1 until 2_000)
    }

    /**
     * T-2.21. ByteArray final'dır, okumayı yakalayan bir sarmalayıcı yazılamaz. Yerine üç kanıt:
     * (1) yayına aynı dizi nesnesi geçer ve içeriği önceden alınan kopyayla aynı kalır;
     * (2) boş bir dizi bütün döngüyü sorunsuz tamamlar — herhangi bir indeks okunsaydı istisna fırlardı;
     * (3) kaynakta data yalnızca aktarılır: indeksleme, üye çağrısı, döngü ya da item.hop/item.ttl yoktur.
     */
    @Test fun schedulerNeverReadsPacketBytes() {
        val data = distinctivePacket().bytes()
        val before = data.copyOf()
        for (payload in listOf(data, ByteArray(0))) {
            val scheduler = scheduler()
            scheduler.offer(relayItem(seq = 1), 0)
            scheduler.offer(relayItem(seq = 2, data = payload), 0)
            var now = 0L
            repeat(3) {
                val tx = scheduler.due(now)!!
                assertSame(payload, tx.data)
                now += 2_000
                scheduler.onTransmitted(tx, now)
            }
            assertEquals(0, scheduler.pendingCount())
        }
        assertArrayEquals(before, data)

        val source = File("src/main/java/com/connect/mobile/relay/RelayScheduler.kt").readText()
        val code = source.replace(Regex("""/\*[\s\S]*?\*/"""), "").replace(Regex("""//.*"""), "")
        assertTrue("kaynak okunamadı", code.contains("class RelayScheduler"))
        val reads = Regex("""\bdata\s*(\[|\??\.|!!)|\bin\s+[\w.]*\bdata\b|\([\w.]*\bdata\)|\.(hop|ttl)\b|SosCodec|RelayHeaderParser""")
        assertNull(reads.find(code)?.value)
        // Desenin gerçekten yakaladığı gösterilir.
        for (bad in listOf("item.data[10]", "data.size", "for (b in item.data)", "hash(item.data)", "item.hop")) {
            assertTrue(bad, reads.containsMatchIn(bad))
        }
    }

    /** Sağlık/pil baytları yanlışlıkla loga yazılmasın: toString gövdeyi içermez. */
    @Test fun toStringDoesNotExposeBody() {
        val item = relayItem(data = ByteArray(20) { 77 })
        val scheduler = scheduler()
        scheduler.offer(item, 0)
        assertFalse(item.toString().contains("77"))
        assertFalse(scheduler.due(0).toString().contains("77"))
    }

    // --- Tek yuva ---

    /** T-2.22: uçuşta tek yayın; aynı ana planlılar kabul sırasıyla. */
    @Test fun t2_22_singleSlotFifo() {
        val scheduler = scheduler()
        for (s in 1L..3L) scheduler.offer(relayItem(sessionId = s), 0)
        val first = scheduler.due(0)!!
        assertEquals(1L, first.key.sessionId)
        assertNull(scheduler.due(0))
        assertNull(scheduler.due(0))
        scheduler.onTransmitted(first, 2_000)
        val second = scheduler.due(2_000)!!
        assertEquals(2L, second.key.sessionId)
        scheduler.onTransmitted(second, 4_000)
        assertEquals(3L, scheduler.due(4_000)?.key?.sessionId)
    }

    /** Yinelenen bitiş çağrısı fazladan ilerletmez; uçuş sürerken gelen yabancı yayın yuvayı boşaltmaz. */
    @Test fun unmatchedOnTransmittedIsIgnored() {
        val scheduler = scheduler()
        scheduler.offer(relayItem(sessionId = 1), 0)
        scheduler.offer(relayItem(sessionId = 2), 0)
        val first = scheduler.due(0)!!
        scheduler.onTransmitted(first, 2_000)
        scheduler.onTransmitted(first, 2_000)
        val second = scheduler.due(2_000)!!
        assertEquals(2L, second.key.sessionId)
        scheduler.onTransmitted(first, 2_500)
        assertNull("yuva hâlâ dolu olmalı", scheduler.due(2_500))
        scheduler.onTransmitted(second, 4_000)
        assertEquals(1L to 2, scheduler.due(4_000)?.let { it.key.sessionId to it.attempt })
    }

    // --- clear ---

    /** T-2.23: clear her şeyi siler; uçuştaki yayının geç gelen bitişi etkisizdir. */
    @Test fun t2_23_clearResetsEverything() {
        val scheduler = scheduler()
        val item = relayItem(sessionId = 1, seq = 1)
        scheduler.offer(item, 0)
        scheduler.offer(relayItem(sessionId = 2), 0)
        val old = scheduler.due(0)!!
        scheduler.clear()
        assertEquals(0, scheduler.pendingCount())
        assertNull(scheduler.nextWakeAtMs())
        assertNull(scheduler.due(1_000_000))
        scheduler.onTransmitted(old, 100)
        assertEquals(0, scheduler.pendingCount())

        // Hız sınırı geçmişi de silindi: aynı oturum beklemeden başlar. Eski yayın eşit görünse bile eşleşmez.
        accepted(scheduler.offer(item, 100))
        val fresh = scheduler.due(100)
        assertNotNull(fresh)
        assertEquals(old, fresh)
        scheduler.onTransmitted(old, 200)
        assertNull("geç gelen eski bitiş yeni yayını bitirmemeli", scheduler.due(10_000))
    }
}
