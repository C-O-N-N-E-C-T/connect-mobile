package com.connect.mobile.relay

import com.connect.mobile.ble.scan.BleScannerPort
import com.connect.mobile.ble.scan.ScanStartThrottle
import com.connect.mobile.protocol.SosProtocol
import com.connect.mobile.sos.broadcast.BleStatus
import com.connect.mobile.sos.broadcast.FakeBleAdvertiser
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlin.coroutines.CoroutineContext
import kotlin.random.Random

// OSP-102 (S6-3): RelayEngine / RelayRunner testlerinin sahteleri (tasarım §7.1). Kerem'in RelayTestDoubles.kt
// dosyasına dokunulmadı; oradaki FixedRandom ve distinctivePacket burada yeniden kullanılır.

/** Paylaşılan tarayıcı portunun sahtesi: çerçeveyi ve hatayı test verir. */
internal class FakeRelayScanner : BleScannerPort {
    var starts = 0
        private set
    var stops = 0
        private set

    /** Sıradaki start çağrılarının sonucu (boşsa true). */
    val startResults = ArrayDeque<Boolean>()

    private var onFrame: ((Int, ByteArray?, Int) -> Unit)? = null
    private var onError: ((Int) -> Unit)? = null

    /** Tarama şu an açık mı (başarılı start, ardından stop yok). */
    val scanning: Boolean get() = onFrame != null

    override fun start(
        onFrame: (companyId: Int, manufacturerData: ByteArray?, rssi: Int) -> Unit,
        onError: (errorCode: Int) -> Unit,
    ): Boolean {
        starts++
        val ok = startResults.removeFirstOrNull() ?: true
        if (ok) {
            this.onFrame = onFrame
            this.onError = onError
        }
        return ok
    }

    override fun stop() {
        stops++
        onFrame = null
        onError = null
    }

    /** Tarama sonucunu teslim eder (gerçek tarayıcı gibi ana/binder iş parçacığından gelir sayılır). */
    fun emit(data: ByteArray?, companyId: Int = SosProtocol.COMPANY_ID, rssi: Int = -60) {
        val cb = checkNotNull(onFrame) { "tarama açık değil" }
        cb(companyId, data, rssi)
    }

    /** onScanFailed(code). */
    fun fail(code: Int) {
        val cb = checkNotNull(onError) { "tarama açık değil" }
        cb(code)
    }
}

/**
 * Gerçek motor + sahteler, sanal saatle. Saat `testScheduler.currentTime`'dır: `delay` ile aynı tabanda ilerler
 * (ManualClock burada kullanılamaz). Yayıncı varsayılan olarak her start'ta onStarted(SUCCESS) üretir.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class EngineRig(
    private val scope: TestScope,
    val config: RelayConfig = RelayConfig.DEFAULT,
    random: Random = FixedRandom(100),
    val throttle: ScanStartThrottle = ScanStartThrottle(),
    autoStart: BleStatus? = BleStatus.SUCCESS,
    nextGeneration: (() -> Int)? = null,
    relayAccepts: ((Int) -> Boolean)? = null,
    listener: ((RelayEngineEvent) -> Unit)? = null,
) {
    val clock: () -> Long = { scope.testScheduler.currentTime }
    val scanner = FakeRelayScanner()
    val advertiser = FakeBleAdvertiser().apply {
        now = clock
        autoStartStatus = autoStart
    }
    val dedup = RelayDedupCache(config.dedupCapacity, config.dedupExpiryMs)
    val scheduler = RelayScheduler(config, random)
    val events = mutableListOf<RelayEngineEvent>()

    /** Varsayılan dinleyicide her olayın sanal anı ([events] ile aynı sırada). */
    val eventTimes = mutableListOf<Long>()

    val engine = RelayEngine(
        config = config,
        scanner = scanner,
        advertiser = advertiser,
        dedup = dedup,
        scheduler = scheduler,
        clock = clock,
        scanThrottle = throttle,
        nextGeneration = nextGeneration ?: localGenerationCounter(),
        relayAccepts = relayAccepts ?: { true },
        listener = listener ?: {
            events += it
            eventTimes += clock()
        },
    )

    /** Motoru arka planda başlatır (test bitince kendiliğinden iptal edilir). */
    fun start(): Job = scope.backgroundScope.launch { engine.run() }

    inline fun <reified T : RelayEngineEvent> of(): List<T> = events.filterIsInstance<T>()
}

/** RelayRunner testleri: yayıncı ve tarayıcı sahteleri bütün motorlarda ortaktır (üretimdeki tek örnekler gibi). */
@OptIn(ExperimentalCoroutinesApi::class)
internal class RunnerRig(
    scope: TestScope,
    stopCallsBack: Boolean = false,
    config: () -> RelayConfig = { RelayConfig.DEFAULT },
    onEvent: (Int, RelayEngineEvent) -> Unit = { _, _ -> },
) {
    val clock: () -> Long = { scope.testScheduler.currentTime }
    val scanner = FakeRelayScanner()
    val advertiser = FakeBleAdvertiser().apply {
        now = clock
        autoStartStatus = BleStatus.SUCCESS
        this.stopCallsBack = stopCallsBack
    }
    val throttle = ScanStartThrottle()
    var enginesMade = 0
    val runner = RelayRunner(onEvent = onEvent, engineFactory = { listener, nextGeneration ->
        enginesMade++
        val config = config()
        RelayEngine(
            config = config,
            scanner = scanner,
            advertiser = advertiser,
            dedup = RelayDedupCache(config.dedupCapacity, config.dedupExpiryMs),
            scheduler = RelayScheduler(config, FixedRandom(100)),
            clock = clock,
            scanThrottle = throttle,
            nextGeneration = nextGeneration,
            listener = listener,
        )
    })
}

/** Elle boşaltılan dağıtıcı: bir işin (ör. iptal edilmiş motorun finally'si) ne zaman çalışacağını test seçer. */
internal class ManualDispatcher : CoroutineDispatcher() {
    private val queue = ArrayDeque<Runnable>()

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        queue.addLast(block)
    }

    fun drain() {
        while (queue.isNotEmpty()) queue.removeFirst().run()
    }
}
