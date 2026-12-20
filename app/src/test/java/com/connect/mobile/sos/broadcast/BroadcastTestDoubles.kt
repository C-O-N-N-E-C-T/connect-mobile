package com.connect.mobile.sos.broadcast

import com.connect.mobile.auth.grant.MonotonicClock
import com.connect.mobile.readiness.RadioState
import com.connect.mobile.sos.AdvertisingError
import com.connect.mobile.sos.SosEvent
import com.connect.mobile.sos.SosState
import com.connect.mobile.util.AppLogger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope

// OSP-88: BleSosBroadcaster testlerinin sahteleri (tasarım §7.1).

/** Sanal zamanla ilerleyen monoton saat; [jump] CPU uykusunu (zamanlayıcı ilerlemeden saat ilerler) taklit eder. */
@OptIn(ExperimentalCoroutinesApi::class)
class JumpClock(private val scheduler: TestCoroutineScheduler, private val base: Long = 3_600_000L) : MonotonicClock {
    var jump = 0L
    override fun elapsedRealtimeMillis(): Long = base + scheduler.currentTime + jump
    override fun bootCount(): Int = 1
}

/** AdvertisingSet sahtesi: her çağrıyı kuşağıyla kaydeder; geri çağrıları test verir. */
class FakeBleAdvertiser : BleAdvertiserPort {
    data class StartCall(val gen: Int, val params: AdvParams, val data: ByteArray)

    val calls = mutableListOf<String>()
    val starts = mutableListOf<StartCall>()
    val dataSets = mutableListOf<Pair<Int, ByteArray>>()
    val stops = mutableListOf<Int>()
    private var callbacks: BleCallbacks? = null

    /** Sıradaki start çağrılarının eşzamanlı sonucu (boşsa null = istendi). */
    val startFailures = ArrayDeque<BleFailure?>()
    var setDataFailure: BleFailure? = null

    /**
     * R11: AOSP benzeri durdurma. true ise başarıyla başlamış bir kuşağın stop()'u onStopped geri çağrısını hemen
     * üretir; başlarken (geri çağrı gelmeden) durdurulan kuşak için hiçbir geri çağrı gelmez (R8).
     */
    var stopCallsBack = false
    private val liveGens = mutableSetOf<Int>()

    /** Evre değişimi adımlarının eşzamanlı sonucu (R4/R11: Android'in IAE'si vb.). */
    var setEnabledFailure: BleFailure? = null
    var setParamsFailure: BleFailure? = null

    val lastGen: Int get() = starts.last().gen

    // OSP-102 (S6-3) eklentisi; varsayılanlar OSP-88 testlerinin davranışını değiştirmez.

    /** Başlatma/durdurma anlarını kaydetmek için saat (aktarıcı testleri sanal saati verir). */
    var now: () -> Long = { 0L }

    /** (kuşak, an) çiftleri: her start ve stop çağrısı. */
    val startTimes = mutableListOf<Pair<Int, Long>>()
    val stopTimes = mutableListOf<Pair<Int, Long>>()

    /**
     * start null dönünce onStarted'ı eşzamanlı üreten durum: önce [autoStartStatuses] sırası tüketilir, boşsa
     * [autoStartStatus] kullanılır; ikisi de yoksa (varsayılan) geri çağrı yine testin elindedir ([completeStart]).
     */
    var autoStartStatus: BleStatus? = null
    val autoStartStatuses = ArrayDeque<BleStatus>()

    override fun start(generation: Int, params: AdvParams, manufacturerData: ByteArray, callbacks: BleCallbacks): BleFailure? {
        this.callbacks = callbacks
        calls += "start:$generation:${params.phase}:tx=${params.txPowerLevel}"
        starts += StartCall(generation, params, manufacturerData)
        startTimes += generation to now()
        val failure = startFailures.removeFirstOrNull()
        if (failure == null) {
            val status = autoStartStatuses.removeFirstOrNull() ?: autoStartStatus
            if (status != null) completeStart(generation, status)
        }
        return failure
    }

    override fun setData(generation: Int, manufacturerData: ByteArray): BleFailure? {
        calls += "data:$generation"
        dataSets += generation to manufacturerData
        return setDataFailure
    }

    override fun setEnabled(generation: Int, enabled: Boolean): BleFailure? {
        calls += "enable:$generation:$enabled"
        return setEnabledFailure
    }

    /** Evre değişiminde istenen parametreler (Q1: her evrede TX_POWER_HIGH). */
    val paramsSets = mutableListOf<AdvParams>()

    override fun setParams(generation: Int, params: AdvParams): BleFailure? {
        paramsSets += params
        calls += "params:$generation:${params.phase}"
        return setParamsFailure
    }

    override fun stop(generation: Int): BleFailure? {
        calls += "stop:$generation"
        stops += generation
        stopTimes += generation to now()
        if (stopCallsBack && liveGens.remove(generation)) callbacks?.onStopped(generation)
        return null
    }

    fun completeStart(gen: Int = lastGen, status: BleStatus = BleStatus.SUCCESS, tx: Int = 1) {
        if (status == BleStatus.SUCCESS) liveGens += gen
        callbacks!!.onStarted(gen, status, tx)
    }

    fun completeData(gen: Int = lastGen, status: BleStatus = BleStatus.SUCCESS) = callbacks!!.onDataSet(gen, status)
    fun completeEnabled(enabled: Boolean, gen: Int = lastGen, status: BleStatus = BleStatus.SUCCESS) =
        callbacks!!.onEnabled(gen, enabled, status)

    fun completeParams(gen: Int = lastGen, status: BleStatus = BleStatus.SUCCESS) = callbacks!!.onParamsUpdated(gen, status)
    fun completeStopped(gen: Int = lastGen) = callbacks!!.onStopped(gen)
}

/** Radyo durumu sahtesi; [observe] dinleyiciyi yakalar. */
class FakeBtState(var state: RadioState = RadioState.ON) : BluetoothStateSource {
    var listener: ((RadioState) -> Unit)? = null
    var opened = 0
    var closed = 0

    override fun current(): RadioState = state

    override fun observe(listener: (RadioState) -> Unit): AutoCloseable {
        opened++
        this.listener = listener
        return AutoCloseable {
            closed++
            this.listener = null
        }
    }

    val isObserving: Boolean get() = listener != null

    /** Alıcının teslim ettiği yayın. */
    fun emit(newState: RadioState) {
        state = newState
        listener?.invoke(newState)
    }
}

class FakeBattery(var value: Int? = 80) : BatteryReader {
    override fun percent(): Int? = value
}

/** K3 kapısı sahtesi: değer, gecikme ve hata betiklenebilir. */
class FakeInputs(var inputs: PacketInputs = PacketInputs.NO_PROFILE) : PacketInputsSource {
    var delayMs = 0L
    var fail = false
    var reads = 0

    /** R2: kapı, aktör iptal edilmeden CancellationException atar (ör. iptal edilmiş bir DataStore kapsamı). */
    var throwCancellation = false

    /** R2: kapının içinde iç içe `withTimeout` (dıştaki 1 sn'den kısa) dolar. */
    var nestedTimeoutMs: Long? = null

    override suspend fun current(): PacketInputs {
        reads++
        if (delayMs > 0) delay(delayMs)
        if (fail) throw IllegalStateException("profile store broken")
        if (throwCancellation) throw CancellationException("profile scope cancelled")
        nestedTimeoutMs?.let { withTimeout(it) { delay(Long.MAX_VALUE) } }
        return inputs
    }
}

/**
 * R1 (b) kilidi sahtesi: her alışın süresini ve tutma aralıklarını (sanal saatle) kaydeder. Referans sayımsız:
 * yeniden almak yeni bir aralık başlatır (Android'de süre yenilenir). Android gibi süreli: alıştan
 * `timeoutMs` sonra kilit kendiliğinden bırakılmış sayılır ([held] false olur; re-review F1).
 */
class FakeBroadcastWakeLock(private val now: () -> Long) : BroadcastWakeLock {
    /** Android'in gördüğü durum: alındı, bırakılmadı ve süresi dolmadı. */
    val held: Boolean get() = acquired && now() < until
    val timeouts = mutableListOf<Long>()
    var releases = 0

    /** Süresi kendiliğinden dolmuş bir kilide yapılan release sayısı (Android'de zararsız). */
    var releasesAfterExpiry = 0

    /** Bir alıştan sonraki alışa, bırakmaya ya da süre dolumuna kadar geçen en uzun (gerçek) tutma süresi. */
    var longestHoldMs = 0L
    private var acquired = false
    private var since = 0L
    private var until = 0L

    private fun closeInterval() {
        if (acquired) longestHoldMs = maxOf(longestHoldMs, minOf(now(), until) - since)
    }

    override fun acquire(timeoutMs: Long) {
        closeInterval()
        timeouts += timeoutMs
        acquired = true
        since = now()
        until = since + timeoutMs
    }

    override fun release() {
        closeInterval()
        if (acquired && now() >= until) releasesAfterExpiry++
        acquired = false
        releases++
    }
}

/**
 * Q3 takibi: allow-while-idle alarmı sahtesi. Sanal zamanla kendiliğinden ÇALMAZ; test [fire] ile Android'in
 * teslimini (ana iş parçacığında onReceive) taklit eder. Android gibi tek alarm: [schedule] öncekinin yerini alır.
 */
class FakeBroadcastWakeAlarm : BroadcastWakeAlarm {
    /** Her schedule çağrısının zamanı (sırayla). */
    val schedules = mutableListOf<Long>()
    var cancels = 0

    /** Bekleyen alarmın zamanı (null = yok). */
    var pending: Long? = null
        private set
    private var onWake: (() -> Unit)? = null

    /** Son kurulan alarmın geri çağrısı (iptalden sonra da: geç gelen yayını taklit etmek için). */
    private var lastOnWake: (() -> Unit)? = null

    override fun schedule(atElapsedMs: Long, onWake: () -> Unit) {
        schedules += atElapsedMs
        pending = atElapsedMs
        this.onWake = onWake
        lastOnWake = onWake
    }

    override fun cancel() {
        cancels++
        pending = null
        onWake = null
    }

    /** Bekleyen alarm teslim edilir (tüketilir). */
    fun fire() {
        val cb = onWake ?: error("no pending alarm")
        pending = null
        onWake = null
        cb()
    }

    /** İptal ile yarışan teslim: iptal edilmiş alarmın onReceive'i yine de çalışır. */
    fun fireStale() = lastOnWake!!.invoke()
}

/** Yayın günlüğü kaydı: olay adı + ilkel argümanlar. */
class RecordingBroadcastLog : BroadcastLog {
    val events = mutableListOf<String>()

    override fun start(sid: Long, seq: Int, phase: AdvPhase, bat: Int?) {
        events += "start sid=$sid seq=$seq ph=$phase bat=$bat"
    }

    override fun onAir(sid: Long, seq: Int, phase: AdvPhase, txDbm: Int) {
        events += "on_air sid=$sid seq=$seq ph=$phase tx=$txDbm"
    }

    override fun update(sid: Long, seq: Int, phase: AdvPhase, bat: Int?, onAir: Boolean, heartbeat: Boolean, lateMs: Long?) {
        events += "update sid=$sid seq=$seq ph=$phase bat=$bat air=$onAir hb=$heartbeat late=$lateMs"
    }

    override fun rotate(sid: Long, previousSid: Long, seq: Int) {
        events += "rotate sid=$sid psid=$previousSid seq=$seq"
    }

    override fun phase(from: AdvPhase, to: AdvPhase, bat: Int?) {
        events += "phase from=$from ph=$to bat=$bat"
    }

    override fun interrupted(sid: Long, seq: Int) {
        events += "interrupted sid=$sid seq=$seq"
    }

    override fun error(sid: Long, seq: Int, err: AdvertisingError, op: LogOp) {
        events += "error sid=$sid seq=$seq err=$err op=${op.key}"
    }

    override fun resumed(sid: Long, seq: Int, phase: AdvPhase) {
        events += "resumed sid=$sid seq=$seq ph=$phase"
    }

    override fun stop(sid: Long, seq: Int) {
        events += "stop sid=$sid seq=$seq"
    }

    override fun stopped(sid: Long) {
        events += "stopped sid=$sid"
    }

    fun named(ev: String) = events.filter { it.startsWith("$ev ") }
}

/**
 * #4'ün yayıncıya bakan kısmının sahtesi: olayları kaydeder; Heartbeat'te seq + 1 yapıp update() çağırır
 * (D9). [echoHeartbeat] false ise yalnızca kaydeder.
 */
class EchoController(var active: SosState.SosActive, var echoHeartbeat: Boolean = true) {
    val events = mutableListOf<SosEvent>()
    lateinit var broadcaster: BleSosBroadcaster

    fun send(e: SosEvent) {
        events += e
        if (e == SosEvent.Heartbeat && echoHeartbeat) {
            active = active.copy(seq = active.seq + 1)
            broadcaster.heartbeatUpdate(active)
        }
    }

    fun failures(): List<AdvertisingError> = events.filterIsInstance<SosEvent.AdvertisingFailed>().map { it.error }
    fun count(e: SosEvent) = events.count { it == e }
}

/** Gerçek yayıncı + sahteler; [TestScope.backgroundScope] ve sanal saatle. */
@OptIn(ExperimentalCoroutinesApi::class)
class BRig(
    scope: TestScope,
    val active: SosState.SosActive = DEFAULT_ACTIVE,
    radioState: RadioState = RadioState.ON,
    batteryPct: Int? = 80,
    var wall: Long = DEFAULT_ACTIVE.startedAtEpochMs,
    attach: Boolean = true,
    broadcastLog: BroadcastLog? = null,
    buildPacket: ((SosState.SosActive, PacketInputs, Int, Long) -> ByteArray)? = null,
    beforeSession: suspend () -> Unit = {},
) {
    val clock = JumpClock(scope.testScheduler)
    val radio = FakeBleAdvertiser()
    val bt = FakeBtState(radioState)
    val battery = FakeBattery(batteryPct)
    val inputs = FakeInputs()
    val log = RecordingBroadcastLog()
    val logs = mutableListOf<String>()
    val controller = EchoController(active)
    val wake = FakeBroadcastWakeLock { scope.testScheduler.currentTime }
    val alarm = FakeBroadcastWakeAlarm()
    val broadcaster = BleSosBroadcaster(
        scope = scope.backgroundScope,
        radio = radio,
        btState = bt,
        battery = battery,
        inputs = inputs,
        broadcastLog = broadcastLog ?: log,
        clock = clock,
        wallClock = { wall },
        log = AppLogger { logs += it },
        wakeLock = wake,
        wakeAlarm = alarm,
        buildPacket = buildPacket ?: { a, i, b, w -> PacketBuilder.build(a, i, b, w).manufacturerData },
        beforeSession = beforeSession,
    )

    init {
        controller.broadcaster = broadcaster
        if (attach) attach()
    }

    fun attach() = broadcaster.attach(controller::send)

    companion object {
        val DEFAULT_ACTIVE = SosState.SosActive(sessionId = 0xA1B2_C3D4L, seq = 0, startedAtEpochMs = 1_764_400_000_000L)
    }
}
