package com.connect.mobile.sos.broadcast

import com.connect.mobile.auth.grant.MonotonicClock
import com.connect.mobile.protocol.HealthInfo
import com.connect.mobile.readiness.RadioState
import com.connect.mobile.sos.AdvertisingError
import com.connect.mobile.sos.SosEvent
import com.connect.mobile.sos.SosState
import com.connect.mobile.sos.standby.SosBroadcaster
import com.connect.mobile.util.AppLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.EnumMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * OSP-88 (#9, D12): gerçek [SosBroadcaster]. Tek bir legacy, bağlanılamaz, taranamaz `AdvertisingSet`
 * sürer; 0xFFFF + "CN" + 18 baytlık #1 paketini yayınlar (tasarım §1.1).
 *
 * İş parçacığı modeli (tasarım §3.3–3.4): [start]/[update]/[stop] yalnızca sınırsız kanala `trySend` yapar
 * ve hemen döner; denetleyiciyi asla senkron çağırmaz. Tek aktör eşyordamı ([attach] ile başlar) komutları
 * sırayla işler; Android geri çağrıları, BT alıcısı ve zamanlayıcılar da komuta çevrilir. Durumu yalnızca
 * aktör değiştirir, kilit yoktur. Sonuçlar [attach]'a verilen havuza (= `controller::send`) olay olarak gider.
 *
 * Kurallar:
 * - K1: her yeni (sid, seq) aynı sette `setAdvertisingData` ile; evre değişimi aynı sette
 *   kapat → parametre → aç. Set yalnızca hata kurtarmada yeniden kurulur.
 * - K2: evre [IntervalPolicy] ile; çapa = başlangıçta duvar saati farkı, sonra yalnızca elapsedRealtime.
 * - E3: baytlar her (sid, seq) için BİR kez kurulur; her yeniden gönderim önbellekteki baytları kullanır.
 * - E4: kalp atışı son seq değişiminden 5 dk sonra; BT kapalıyken de sürer ve K5 yeniden deneme noktasıdır.
 * - K5: BT alıcısı yalnızca SosActive'de açık; hatalar [RetryPolicy] ile eşlenir ve merdivenle denenir.
 * - Her set bir kuşak (generation) numarası alır; eski kuşağın geri çağrısı ve zamanlayıcısı atılır.
 * - Q2 (c): aynı SOS ve aynı (sid, seq) ile gelen [start] "yayında olduğundan emin ol" demektir
 *   (sid/seq/çapa/kalp atışı değişmez).
 * - Review R1 (b): bir komut işlenirken ve bir Android işlemi (start, veri, evre değişiminin üç adımı)
 *   geri çağrısını beklerken [wakeLock] tutulur (her alış en çok 10 sn); işlem bitince, başarısız olunca,
 *   eskiyince ya da stop'ta bırakılır. İşlemler arasında (set Live ya da yok) kilit yoktur (D18, Q3 a).
 *   Tek istisna kalp atışı gidiş-dönüşüdür (re-review F1): Heartbeat olayından #4'ün Update(heartbeat=true)'suna
 *   (ve onun işlemine) kadar kilit sürer; Stop'ta, oturum bitince ya da en geç [WAKE_LOCK_MS] sonra bırakılır.
 * - Q3 takibi (§12.5): kalp atışı ve evre zamanlayıcılarının en erkeni için [wakeAlarm] kurulur (derin Doze'da
 *   `delay` ilerlemez). Alarm çalınca kilit alınır ve [Cmd.AlarmWake] vadesi gelmiş her zamanlayıcıyı
 *   TimerFired gibi (aynı belirteçle, çift ateşleme olmadan) ateşler; kilit yine [syncWake] ile bırakılır.
 */
class BleSosBroadcaster(
    private val scope: CoroutineScope,
    private val radio: BleAdvertiserPort,
    private val btState: BluetoothStateSource,
    private val battery: BatteryReader,
    private val inputs: PacketInputsSource,
    private val broadcastLog: BroadcastLog,
    private val clock: MonotonicClock,
    private val wallClock: () -> Long,
    private val log: AppLogger,
    private val wakeLock: BroadcastWakeLock,
    /** Q3 takibi: derin Doze'da kalp atışı/evre zamanlayıcısını uyandıran alarm (testlerde sahte). */
    private val wakeAlarm: BroadcastWakeAlarm = BroadcastWakeAlarm.NONE,
    private val txPowerLevel: Int = TX_POWER_HIGH_DBM,
    /** Paket kurucu (sid/seq, girdiler, pil, duvar saati → üretici verisi); testler hata ve boyut için değiştirir. */
    private val buildPacket: (SosState.SosActive, PacketInputs, Int, Long) -> ByteArray = { active, inputs, bat, wall ->
        PacketBuilder.build(active, inputs, bat, wall).manufacturerData
    },
    /**
     * OSP-103 (S6-4, K4): YENİ bir SOS yayına çıkmadan önce beklenir (aktarıcı yayından ve taramadan çekilsin). En çok
     * [GATE_TIMEOUT_MS]; süre dolsa ya da hata olsa da SOS yayını BAŞLAR. Aynı SOS'un güncellemelerinde çağrılmaz.
     */
    private val beforeSession: suspend () -> Unit = {},
) : SosBroadcaster {

    private sealed interface Cmd {
        data class Start(val active: SosState.SosActive) : Cmd
        data class Update(val active: SosState.SosActive, val heartbeat: Boolean) : Cmd
        data object Stop : Cmd
        data class Radio(val epoch: Int, val state: RadioState) : Cmd
        data class Started(val gen: Int, val status: BleStatus, val txDbm: Int) : Cmd
        data class DataSet(val gen: Int, val status: BleStatus) : Cmd
        data class ParamsUpdated(val gen: Int, val status: BleStatus) : Cmd
        data class Enabled(val gen: Int, val enabled: Boolean, val status: BleStatus) : Cmd
        data class Stopped(val gen: Int) : Cmd
        data class TimerFired(val kind: TimerKind, val token: Int) : Cmd

        /** R8: durdurulan setin onAdvertisingSetStopped'ı süresinde gelmedi. */
        data class StopUnconfirmed(val gen: Int) : Cmd

        /** Q3 takibi: uyandırma alarmı çaldı; vadesi gelmiş zamanlayıcılar elapsedRealtime ile yeniden denetlenir. */
        data object AlarmWake : Cmd
    }

    private enum class TimerKind { HEARTBEAT, PHASE, RETRY, WATCHDOG }

    /** Yayındaki içeriğin anahtarı. */
    private data class Key(val sid: Long, val seq: Int)

    private enum class OpKind { DATA, DISABLE, PARAMS, ENABLE }

    /** Set yaşam döngüsü; bir sette aynı anda en çok bir Android işlemi sürer (tasarım §3.6). */
    private sealed interface SetState {
        data object None : SetState
        data class Starting(val gen: Int, val key: Key, val phase: AdvPhase) : SetState
        data class Live(val gen: Int) : SetState
        data class Op(val gen: Int, val kind: OpKind, val key: Key?, val phase: AdvPhase?) : SetState
    }

    /** Kalp atışı nedeniyle gelen güncellemenin log bilgisi. */
    private data class UpdateNote(val heartbeat: Boolean, val lateMs: Long?, val bat: Int?)

    /** Aktöre özel oturum (yalnızca aktör yazar). */
    private class Session(val epoch: Int, val startedAtEpochMs: Long, val anchorElapsedMs: Long, var current: SosState.SosActive) {
        var bytes: ByteArray? = null
        var bytesKey: Key? = null
        var phase: AdvPhase = AdvPhase.LOW_LATENCY
        var latchedLow = false
        var policyBattery: Int? = null
        var lastGoodBattery: Int? = null
        var lastHeadcount: Int? = null
        var radio: RadioState = RadioState.UNKNOWN
        var receiver: AutoCloseable? = null
        var set: SetState = SetState.None
        var airKey: Key? = null
        var airPhase: AdvPhase? = null
        var pendingPhase: AdvPhase? = null
        var pendingNote: UpdateNote? = null
        var error: AdvertisingError? = null
        var failures = 0

        /** R6: [failures] hangi hata sınıfının ardışık sayısı; sınıf değişince sayaç sıfırlanır. */
        var failureClass: ErrorClass? = null

        /** R7: set ne zamandan beri Live (elapsedRealtime); null = Live değil. */
        var liveSince: Long? = null
        var everOnAir = false
        var heartbeatDue = 0L
        var heartbeatFired: Pair<Long, Long>? = null
        var disabledAt = 0L

        /** R3: son paket kurulamadı (kalıcı hata değil); sonraki başarılı yayın işlemi AdvertisingStarted gönderir. */
        var buildFailed = false

        /**
         * Re-review F1: Heartbeat olayı #4'e gönderildi, Update(heartbeat=true) bekleniyor (elapsedRealtime; o anda
         * kilit yenilendi). Doluyken işlem olmasa da kilit tutulur; Update, Stop, oturum sonu ya da [WAKE_LOCK_MS]
         * sonra (Android kilidi zaten kendiliğinden bırakmıştır) temizlenir.
         */
        var heartbeatWakeSince: Long? = null
    }

    private data class PendingStop(val gen: Int, val sid: Long)

    private val commands = Channel<Cmd>(Channel.UNLIMITED)
    private val attached = AtomicBoolean(false)
    private var sink: (SosEvent) -> Unit = {}

    private var session: Session? = null
    private var pendingStop: PendingStop? = null
    private var stopConfirmJob: Job? = null
    private var generation = 0
    private var epochSeq = 0
    private var tokenSeq = 0
    private val timerJobs = EnumMap<TimerKind, Job>(TimerKind::class.java)
    private val timerTokens = EnumMap<TimerKind, Int>(TimerKind::class.java)

    /** Kurulu zamanlayıcıların vadesi (elapsedRealtime); yalnızca belirteci olan türler için dolu. */
    private val timerDue = EnumMap<TimerKind, Long>(TimerKind::class.java)

    /** Q3 takibi: kurulu alarmın zamanı (null = alarm yok). */
    private var alarmAt: Long? = null

    /**
     * Q3 takibi: alarm kilidi aldı, [Cmd.AlarmWake] henüz işlenmedi. Bu arada aktör kilidi bırakmaz ([releaseWake]);
     * yoksa başka bir komutun bitişi alarmın aldığı kilidi düşürüp CPU'yu AlarmWake'ten önce uyutabilirdi.
     */
    private val alarmWakePending = AtomicBoolean(false)

    /** Alarm geri çağrısı (Android'de ana iş parçacığı): bayrak, kilit (en çok 10 sn), aktöre dürtme; başka iş yok. */
    private val onAlarm: () -> Unit = {
        alarmWakePending.set(true)
        try {
            wakeLock.acquire(WAKE_LOCK_MS)
        } catch (e: Exception) {
            log.debug("sos broadcast wake lock acquire failed: ${e.javaClass.simpleName}")
        }
        commands.trySend(Cmd.AlarmWake)
    }

    /** R1 (b): kilit şu an bizde mi ve hangi işlem için alındı (her yeni işlem süreyi yeniler). */
    private var wakeHeld = false
    private var wakeOp: SetState? = null

    private val callbacks = object : BleCallbacks {
        override fun onStarted(generation: Int, status: BleStatus, txDbm: Int) {
            commands.trySend(Cmd.Started(generation, status, txDbm))
        }

        override fun onDataSet(generation: Int, status: BleStatus) {
            commands.trySend(Cmd.DataSet(generation, status))
        }

        override fun onParamsUpdated(generation: Int, status: BleStatus) {
            commands.trySend(Cmd.ParamsUpdated(generation, status))
        }

        override fun onEnabled(generation: Int, enabled: Boolean, status: BleStatus) {
            commands.trySend(Cmd.Enabled(generation, enabled, status))
        }

        override fun onStopped(generation: Int) {
            commands.trySend(Cmd.Stopped(generation))
        }
    }

    /**
     * Tasarım §3.5: aktörü başlatır; olaylar [sink]'e (= `controller::send`) gider. O ana kadar gelen
     * komutlar kanalda bekler. İkinci çağrı yok sayılır.
     */
    fun attach(sink: (SosEvent) -> Unit) {
        if (!attached.compareAndSet(false, true)) return
        this.sink = sink
        scope.launch {
            for (cmd in commands) handle(cmd)
        }
    }

    override fun start(active: SosState.SosActive) {
        commands.trySend(Cmd.Start(active))
    }

    override fun update(active: SosState.SosActive) {
        commands.trySend(Cmd.Update(active, heartbeat = false))
    }

    /** R12: #4 kalp atışının güncellemesini ayrı bildirir; günlük etiketi yarışa bağlı kalmaz. */
    override fun heartbeatUpdate(active: SosState.SosActive) {
        commands.trySend(Cmd.Update(active, heartbeat = true))
    }

    override fun stop() {
        commands.trySend(Cmd.Stop)
    }

    private suspend fun handle(cmd: Cmd) {
        // F1: süresi dolmuş kalp atışı beklemesi bırakılır (Android kilidi kendiliğinden bırakmıştır; wakeHeld
        // true kalsaydı bu komut kendi kilidini almazdı).
        dropExpiredHeartbeatWake()
        // F1: kalp atışının Update'i geldi; bekleme biter, bu komut taze bir kilitle işlenir.
        if (cmd is Cmd.Update && cmd.heartbeat) session?.takeIf { it.heartbeatWakeSince != null }?.let {
            it.heartbeatWakeSince = null
            acquireWake()
        }
        // Q3 takibi: alarmın aldığı kilit artık aktörün; taze bir alışla (en çok 10 sn) sürdürülür.
        if (cmd == Cmd.AlarmWake) {
            alarmWakePending.set(false)
            acquireWake()
        }
        // R1 (b): komut işlenirken (girdi okuma, pil, paket kurma ve Android çağrısı dahil) CPU uyanık kalsın.
        if (!wakeHeld) acquireWake()
        try {
            when (cmd) {
                is Cmd.Start -> onStart(cmd.active)
                is Cmd.Update -> onUpdate(cmd.active, cmd.heartbeat)
                Cmd.Stop -> onStop()
                is Cmd.Radio -> onRadio(cmd.epoch, cmd.state)
                is Cmd.Started -> onSetStarted(cmd.gen, cmd.status, cmd.txDbm)
                is Cmd.DataSet -> onDataSet(cmd.gen, cmd.status)
                is Cmd.ParamsUpdated -> onParamsUpdated(cmd.gen, cmd.status)
                is Cmd.Enabled -> onEnabled(cmd.gen, cmd.enabled, cmd.status)
                is Cmd.Stopped -> onSetStopped(cmd.gen)
                is Cmd.TimerFired -> onTimer(cmd.kind, cmd.token)
                is Cmd.StopUnconfirmed -> pendingStop?.takeIf { it.gen == cmd.gen }?.let { stopped(it, confirmed = false) }
                Cmd.AlarmWake -> onAlarmWake()
            }
        } catch (e: CancellationException) {
            // R2: yalnızca aktörün KENDİ kapsamı iptal edildiyse yukarı atılır (ensureActive atar); başka bir
            // iptal (ör. kapının içindeki iç içe zaman aşımı) bir komut hatasıdır ve aktörü durdurmaz.
            currentCoroutineContext().ensureActive()
            log.debug("sos broadcast command failed: ${e.javaClass.simpleName}")
        } catch (e: Exception) {
            // Bir komutun beklenmeyen hatası aktörü durdurmaz.
            log.debug("sos broadcast command failed: ${e.javaClass.simpleName}")
        } finally {
            // Alarm Android çağrısı kilit bırakılmadan önce yapılır.
            syncAlarm()
            syncWake()
        }
    }

    // ---- WakeLock (R1 b) --------------------------------------------------------------------------

    /**
     * Tek kural: bir Android işlemi geri çağrısını bekliyorsa (Starting ya da Op) kilit tutulur, yoksa
     * bırakılır. Her yeni işlem kilidi yeniden alır (süre yenilenir, en çok 10 sn; işlem bekçisi 5 sn).
     * F1: işlem yokken de kalp atışının Update'i bekleniyorsa ([Session.heartbeatWakeSince]) kilit tutulur.
     */
    private fun syncWake() {
        dropExpiredHeartbeatWake()
        val s = session
        val set = s?.set
        if (set !is SetState.Starting && set !is SetState.Op) {
            wakeOp = null
            if (s?.heartbeatWakeSince == null) releaseWake()
            return
        }
        if (set !== wakeOp) {
            wakeOp = set
            acquireWake()
        }
    }

    /**
     * F1: kalp atışı beklemesi [WAKE_LOCK_MS]'yi aştıysa temizlenir; işlem de yoksa kilit bırakılmış sayılır
     * (Android'de süre dolmuştur; release zararsızdır) ki sonraki komut kendi kilidini yeniden alsın.
     */
    private fun dropExpiredHeartbeatWake() {
        val s = session ?: return
        val since = s.heartbeatWakeSince ?: return
        if (now() - since < WAKE_LOCK_MS) return
        s.heartbeatWakeSince = null
        log.debug("sos broadcast heartbeat update not seen within ${WAKE_LOCK_MS}ms")
        if (s.set !is SetState.Starting && s.set !is SetState.Op) {
            wakeOp = null
            releaseWake()
        }
    }

    private fun acquireWake() {
        wakeHeld = true
        try {
            wakeLock.acquire(WAKE_LOCK_MS)
        } catch (e: Exception) {
            log.debug("sos broadcast wake lock acquire failed: ${e.javaClass.simpleName}")
        }
    }

    private fun releaseWake() {
        if (!wakeHeld) return
        // Q3 takibi: alarm kilidi aldı ve AlarmWake kuyrukta; onu işleyen komut bırakır.
        if (alarmWakePending.get()) return
        wakeHeld = false
        try {
            wakeLock.release()
        } catch (e: Exception) {
            log.debug("sos broadcast wake lock release failed: ${e.javaClass.simpleName}")
        }
    }

    // ---- start / update / stop -------------------------------------------------------------------

    private suspend fun onStart(active: SosState.SosActive) {
        val s = session
        if (s != null && s.startedAtEpochMs == active.startedAtEpochMs) {
            // Q2 (c): aynı SOS. Aynı (sid, seq) ise yalnızca "yayında olduğundan emin ol".
            if (s.current.sessionId != active.sessionId || s.current.seq != active.seq) onUpdate(active, heartbeat = false)
            ensureOnAir(s)
            return
        }
        // Farklı başlangıç zamanı = yeni SOS (arada stop gelmediyse): tam sıfırlama.
        if (s != null) endSession(s)
        awaitBeforeSession()
        beginSession(active)
    }

    /** K4 kapısı: SOS'u asla engellemez (yalnızca aktörün kendi iptali yukarı atılır). */
    private suspend fun awaitBeforeSession() {
        try {
            val passed = withTimeoutOrNull(GATE_TIMEOUT_MS) {
                beforeSession()
                true
            }
            if (passed == null) log.debug("sos broadcast gate timed out; starting anyway")
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            log.debug("sos broadcast gate failed: ${e.javaClass.simpleName}")
        } catch (e: Exception) {
            log.debug("sos broadcast gate failed: ${e.javaClass.simpleName}")
        }
    }

    private suspend fun beginSession(active: SosState.SosActive) {
        val el = now()
        log.debug("AC01 broadcaster.start=$el")
        val anchor = el - (wallClock() - active.startedAtEpochMs).coerceAtLeast(0L)
        val s = Session(++epochSeq, active.startedAtEpochMs, anchor, active)
        session = s
        s.receiver = try {
            btState.observe { state -> commands.trySend(Cmd.Radio(s.epoch, state)) }
        } catch (e: Exception) {
            log.debug("sos broadcast bt receiver failed: ${e.javaClass.simpleName}")
            null
        }
        s.radio = readRadio()
        val bat = readBattery(s)
        decidePhase(s, bat)
        broadcastLog.start(active.sessionId, active.seq, s.phase, bat)
        // R2: kalp atışı paket kurulmadan ÖNCE kurulur; kurma ne olursa olsun K5 temposu sürer.
        armHeartbeat(s, degraded = false)
        if (el - anchor < IntervalPolicy.FIRST_PHASE_MS) arm(TimerKind.PHASE, anchor + IntervalPolicy.FIRST_PHASE_MS)
        val degraded = buildBytes(s, active, bat)
        log.debug("sos broadcast start sid=${active.sessionId} seq=${active.seq} phase=${s.phase} radio=${s.radio}")
        if (degraded) armHeartbeat(s, degraded = true)
        if (s.bytes == null || isPermanent(s)) return
        if (mayAttempt(s.radio)) attemptStart(s) else recordError(s, AdvertisingError.BLUETOOTH_OFF, LogOp.START)
    }

    private suspend fun onUpdate(active: SosState.SosActive, heartbeat: Boolean) {
        val s = session ?: run {
            log.debug("sos broadcast update ignored: idle")
            return
        }
        val previous = s.current
        if (previous.sessionId == active.sessionId && previous.seq == active.seq) return
        s.current = active
        if (previous.sessionId != active.sessionId) broadcastLog.rotate(active.sessionId, previous.sessionId, active.seq)
        // R12: gecikme yalnızca kalp atışının KENDİ güncellemesine yazılır (araya giren profil güncellemesine değil).
        val hb = if (heartbeat) s.heartbeatFired else null
        if (heartbeat) s.heartbeatFired = null
        val bat = readBattery(s)
        armHeartbeat(s, degraded = false)
        val degraded = buildBytes(s, active, bat)
        if (degraded) armHeartbeat(s, degraded = true)
        decidePhase(s, bat)
        val note = UpdateNote(heartbeat = heartbeat, lateMs = hb?.let { it.second - it.first }, bat = bat)
        when (s.set) {
            SetState.None -> {
                broadcastLog.update(active.sessionId, active.seq, s.phase, bat, onAir = false, note.heartbeat, note.lateMs)
                if (heartbeat) heartbeatRetryPoint(s)
            }
            else -> {
                s.pendingPhase = s.phase
                s.pendingNote = merge(s.pendingNote, note)
                if (s.set is SetState.Live) continuePending(s)
            }
        }
    }

    private fun onStop() {
        val s = session ?: run {
            log.debug("sos broadcast stop ignored: idle")
            return
        }
        val el = now()
        log.debug("AC01 broadcaster.stop=$el")
        broadcastLog.stop(s.current.sessionId, s.current.seq)
        // R8: önceki bir durdurmanın onayı hâlâ bekleniyorsa şimdi yazılır (her stop'un bir `stopped` kaydı olur).
        pendingStop?.let { stopped(it, confirmed = false) }
        val wasStarting = s.set is SetState.Starting
        val gen = endSession(s)
        val stop = PendingStop(gen ?: 0, s.current.sessionId)
        when {
            // Set yoktu: hemen.
            gen == null -> stopped(stop, confirmed = true)
            // R8: başlatılırken durdurulan set için AOSP'nin hiçbir geri çağrı vermediği düşünülür [doğrulanmadı];
            // ona güvenilmez: istek yapıldı, yayında hiç olmadı → hemen yazılır (geç başarı yine durdurulur).
            wasStarting -> stopped(stop, confirmed = true)
            // Yayındaki set: onAdvertisingSetStopped ya da en geç STOP_CONFIRM_MS sonra.
            else -> {
                pendingStop = stop
                armStopConfirm(gen)
            }
        }
    }

    /** R8: `stopped` JSONL kaydı ve `AC01 stopped` satırı; her stop yolunda tam bir kez. */
    private fun stopped(stop: PendingStop, confirmed: Boolean) {
        if (pendingStop == stop) {
            pendingStop = null
            stopConfirmJob?.cancel()
            stopConfirmJob = null
        }
        if (!confirmed) log.debug("sos broadcast stop gen=${stop.gen} not confirmed by callback")
        log.debug("AC01 stopped=${now()}")
        broadcastLog.stopped(stop.sid)
    }

    /** Oturumdan bağımsız sınırlı bekleme (endSession tüm oturum zamanlayıcılarını iptal eder). */
    private fun armStopConfirm(gen: Int) {
        stopConfirmJob?.cancel()
        val due = now() + STOP_CONFIRM_MS
        stopConfirmJob = scope.launch {
            while (true) {
                val left = due - now()
                if (left <= 0) break
                delay(minOf(left, TICK_MS))
            }
            commands.trySend(Cmd.StopUnconfirmed(gen))
        }
    }

    /** Zamanlayıcılar, alıcı ve set kapanır. Dönen değer: durdurulması istenen setin kuşağı (yoksa null). */
    private fun endSession(s: Session): Int? {
        TimerKind.entries.forEach { cancel(it) }
        try {
            s.receiver?.close()
        } catch (e: Exception) {
            log.debug("sos broadcast bt receiver close failed: ${e.javaClass.simpleName}")
        }
        s.receiver = null
        session = null
        // Q3 takibi: biten (ya da yerini yeni SOS'a bırakan) oturumun alarmı kalmaz.
        syncAlarm()
        val gen = genOf(s.set) ?: return null
        radio.stop(gen)
        s.set = SetState.None
        return gen
    }

    // ---- radyo ------------------------------------------------------------------------------------

    private fun onRadio(epoch: Int, state: RadioState) {
        val s = session ?: return
        if (s.epoch != epoch) return
        s.radio = state
        when (state) {
            RadioState.TURNING_OFF, RadioState.OFF -> onRadioOff(s)
            RadioState.ON -> onRadioOn(s)
            else -> Unit
        }
    }

    private fun onRadioOff(s: Session) {
        if (isPermanent(s)) return
        if (s.set == SetState.None && s.error == AdvertisingError.BLUETOOTH_OFF) return
        tearDown(s)
        cancel(TimerKind.RETRY)
        recordError(s, AdvertisingError.BLUETOOTH_OFF, LogOp.START)
    }

    private fun onRadioOn(s: Session) {
        if (s.set != SetState.None || isPermanent(s)) return
        s.failures = 0
        attemptStart(s)
    }

    // ---- set işlemleri ----------------------------------------------------------------------------

    /** Önbellekteki baytlarla yeni set (yeni kuşak). Evre şimdiki zaman ve pile göre seçilir. */
    private fun attemptStart(s: Session) {
        val bytes = s.bytes ?: return
        val key = s.bytesKey ?: return
        cancel(TimerKind.RETRY)
        decidePhase(s, readBattery(s))
        val gen = ++generation
        s.pendingPhase = null
        val failure = radio.start(gen, AdvParams(s.phase, txPowerLevel), bytes.copyOf(), callbacks)
        if (failure != null) {
            fail(s, RetryPolicy.map(failure), LogOp.START, stopSet = false)
            return
        }
        s.set = SetState.Starting(gen, key, s.phase)
        arm(TimerKind.WATCHDOG, now() + OP_TIMEOUT_MS)
    }

    private fun onSetStarted(gen: Int, status: BleStatus, txDbm: Int) {
        val s = session
        val set = s?.set
        if (s == null || set !is SetState.Starting || set.gen != gen) {
            // Durdurulmuş ya da eski kuşağın geç gelen başarısı: yetim set yayında kalmasın. Yaşayan setin
            // yinelenen geri çağrısı ise yok sayılır.
            if (status == BleStatus.SUCCESS && (s == null || genOf(s.set) != gen)) {
                log.debug("sos broadcast stray set gen=$gen stopped")
                radio.stop(gen)
            }
            return
        }
        cancel(TimerKind.WATCHDOG)
        if (status != BleStatus.SUCCESS) {
            fail(s, RetryPolicy.map(BleFailure.Status(status)), LogOp.START, stopSet = true)
            return
        }
        s.set = SetState.Live(gen)
        s.airKey = set.key
        s.airPhase = set.phase
        // R7: merdiven burada sıfırlanmaz; set en az LADDER_RESET_LIVE_MS yayında kalırsa sonraki hatada sıfırlanır.
        s.liveSince = now()
        s.error = null
        s.buildFailed = false
        cancel(TimerKind.RETRY)
        sink(SosEvent.AdvertisingStarted)
        if (!s.everOnAir) {
            s.everOnAir = true
            log.debug("AC01 onair=${now()}")
            broadcastLog.onAir(set.key.sid, set.key.seq, set.phase, txDbm)
        } else {
            log.debug("sos broadcast resumed gen=$gen")
            broadcastLog.resumed(set.key.sid, set.key.seq, set.phase)
        }
        continuePending(s)
    }

    /** Set Live iken bekleyen işler: önce evre, sonra yeni veri (her seferinde tek işlem). */
    private fun continuePending(s: Session) {
        val live = s.set as? SetState.Live ?: return
        val target = s.pendingPhase
        s.pendingPhase = null
        if (target != null && target != s.airPhase) {
            beginOp(s, live.gen, OpKind.DISABLE, key = null, phase = target)
            return
        }
        val bytes = s.bytes
        val key = s.bytesKey
        if (bytes != null && key != null && key != s.airKey) {
            beginOp(s, live.gen, OpKind.DATA, key = key, phase = null, data = bytes)
        }
    }

    private fun beginOp(s: Session, gen: Int, kind: OpKind, key: Key?, phase: AdvPhase?, data: ByteArray? = null) {
        val failure = when (kind) {
            OpKind.DATA -> radio.setData(gen, data!!.copyOf())
            OpKind.DISABLE -> radio.setEnabled(gen, false)
            OpKind.PARAMS -> radio.setParams(gen, AdvParams(phase!!, txPowerLevel))
            OpKind.ENABLE -> radio.setEnabled(gen, true)
        }
        if (failure != null) {
            fail(s, RetryPolicy.map(failure), logOp(kind), stopSet = true)
            return
        }
        s.set = SetState.Op(gen, kind, key, phase)
        arm(TimerKind.WATCHDOG, now() + OP_TIMEOUT_MS)
    }

    private fun currentOp(gen: Int, kind: OpKind): Pair<Session, SetState.Op>? {
        val s = session ?: return null
        val op = s.set as? SetState.Op ?: return null
        return if (op.gen == gen && op.kind == kind) s to op else null
    }

    private fun onDataSet(gen: Int, status: BleStatus) {
        val (s, op) = currentOp(gen, OpKind.DATA) ?: return
        cancel(TimerKind.WATCHDOG)
        if (status != BleStatus.SUCCESS) {
            fail(s, RetryPolicy.map(BleFailure.Status(status)), LogOp.DATA, stopSet = true)
            return
        }
        val key = op.key!!
        s.set = SetState.Live(gen)
        s.airKey = key
        val note = s.pendingNote
        s.pendingNote = null
        broadcastLog.update(key.sid, key.seq, s.airPhase ?: s.phase, note?.bat, onAir = true, note?.heartbeat == true, note?.lateMs)
        if (s.buildFailed) {
            // R3: kurulamayan paketten sonra güncel paket yayında; arayüzdeki hata kalkar.
            s.buildFailed = false
            sink(SosEvent.AdvertisingStarted)
        }
        continuePending(s)
    }

    private fun onEnabled(gen: Int, enabled: Boolean, status: BleStatus) {
        val kind = if (enabled) OpKind.ENABLE else OpKind.DISABLE
        val (s, op) = currentOp(gen, kind) ?: return
        cancel(TimerKind.WATCHDOG)
        if (status != BleStatus.SUCCESS) {
            fail(s, RetryPolicy.map(BleFailure.Status(status)), LogOp.ENABLE, stopSet = true)
            return
        }
        val target = op.phase!!
        if (!enabled) {
            s.disabledAt = now()
            beginOp(s, gen, OpKind.PARAMS, key = null, phase = target)
            return
        }
        val from = s.airPhase
        s.set = SetState.Live(gen)
        s.airPhase = target
        log.debug("sos broadcast phase $from -> $target offair=${now() - s.disabledAt}ms")
        if (from != null) broadcastLog.phase(from, target, s.policyBattery)
        continuePending(s)
    }

    private fun onParamsUpdated(gen: Int, status: BleStatus) {
        val (s, op) = currentOp(gen, OpKind.PARAMS) ?: return
        cancel(TimerKind.WATCHDOG)
        if (status != BleStatus.SUCCESS) {
            fail(s, RetryPolicy.map(BleFailure.Status(status)), LogOp.PARAMS, stopSet = true)
            return
        }
        beginOp(s, gen, OpKind.ENABLE, key = null, phase = op.phase)
    }

    private fun onSetStopped(gen: Int) {
        val stop = pendingStop
        if (stop != null && stop.gen == gen) {
            stopped(stop, confirmed = true)
            return
        }
        val s = session ?: return
        if (genOf(s.set) != gen) return
        // Bizim istemediğimiz durma (ör. BT kapanırken yığın seti kaldırdı).
        cancel(TimerKind.WATCHDOG)
        s.set = SetState.None
        s.airKey = null
        s.airPhase = null
        s.radio = readRadio()
        val err = if (s.radio == RadioState.ON) AdvertisingError.INTERNAL_ERROR else AdvertisingError.BLUETOOTH_OFF
        fail(s, err, LogOp.START, stopSet = false)
    }

    // ---- hata ve yeniden deneme -------------------------------------------------------------------

    /** Başarısız deneme ya da işlem: set kaldırılır (varsa), hata bildirilir ve sınıfına göre beklenir. */
    private fun fail(s: Session, err: AdvertisingError, op: LogOp, stopSet: Boolean) {
        if (stopSet) tearDown(s) else clearSet(s)
        var error = err
        if (error == AdvertisingError.BLUETOOTH_OFF) {
            s.radio = readRadio()
            // R5: radyo aslında açık (ör. başka nedenli IllegalStateException): ON yayını hiç gelmeyeceği için
            // beklemek yerine geçici hata merdiveni.
            if (s.radio == RadioState.ON) error = AdvertisingError.INTERNAL_ERROR
        }
        recordError(s, error, op)
    }

    private fun recordError(s: Session, err: AdvertisingError, op: LogOp) {
        s.error = err
        sink(SosEvent.AdvertisingFailed(err))
        val sid = s.current.sessionId
        val seq = s.current.seq
        if (err == AdvertisingError.BLUETOOTH_OFF) broadcastLog.interrupted(sid, seq) else broadcastLog.error(sid, seq, err, op)
        log.debug("sos broadcast failed: $err op=${op.key}")
        val cls = RetryPolicy.classify(err)
        if (cls != s.failureClass) {
            // R6: ardışık sayı sınıf başınadır (ör. uzun PERMISSION_MISSING'ten sonra ilk geçici hata 5 sn'den başlar).
            s.failureClass = cls
            s.failures = 0
        }
        when (cls) {
            ErrorClass.TRANSIENT -> {
                s.failures++
                RetryPolicy.ladderDelayMs(ErrorClass.TRANSIENT, s.failures)?.let { arm(TimerKind.RETRY, now() + it) }
            }
            ErrorClass.PERMISSION -> s.failures++
            ErrorClass.WAIT_FOR_RADIO, ErrorClass.PERMANENT -> Unit
        }
    }

    /** Set varsa durdurulur (adaptör istisna atmaz); kuşak düşer, eski geri çağrılar atılır. */
    private fun tearDown(s: Session) {
        genOf(s.set)?.let { radio.stop(it) }
        clearSet(s)
    }

    private fun clearSet(s: Session) {
        // R7: yalnızca uzun süre (≥ 60 sn) yayında kalmış bir setin kaybı merdiveni baştan başlatır; hemen düşürülen
        // set (OEM yığını) 5/15/60 sn'den sonra kalp atışına iner, 5 sn'de sonsuz döngüye girmez.
        s.liveSince?.let { if (now() - it >= LADDER_RESET_LIVE_MS) s.failures = 0 }
        s.liveSince = null
        cancel(TimerKind.WATCHDOG)
        s.set = SetState.None
        s.airKey = null
        s.airPhase = null
        s.pendingPhase = null
    }

    /**
     * Kalp atışının yol açtığı güncelleme, yayında set yokken: hata yeniden bildirilir (#4 arada silmiş ya da
     * değiştirmiş olabilir, tasarım §3.4) ve K5'e göre bir deneme yapılır.
     */
    private fun heartbeatRetryPoint(s: Session) {
        s.error?.let { sink(SosEvent.AdvertisingFailed(it)) }
        if (isPermanent(s) || timerTokens.containsKey(TimerKind.RETRY)) return
        if (s.error == AdvertisingError.BLUETOOTH_OFF) s.failures = 0
        tryIfRadioOn(s)
    }

    /** Q2 (c): servis yeniden başladı; set yoksa hemen denenir (merdiven baştan), varsa hiçbir şey yapılmaz. */
    private fun ensureOnAir(s: Session) {
        if (s.set != SetState.None) return
        log.debug("sos broadcast ensure on air")
        s.error?.let { sink(SosEvent.AdvertisingFailed(it)) }
        if (isPermanent(s)) return
        s.failures = 0
        tryIfRadioOn(s)
    }

    /** Alıcı izin eksikliği ya da kaçan olay yüzünden eski kalmış olabilir: radyo yeniden okunur. */
    private fun tryIfRadioOn(s: Session) {
        s.radio = readRadio()
        if (mayAttempt(s.radio)) {
            attemptStart(s)
        } else if (s.error != AdvertisingError.BLUETOOTH_OFF) {
            cancel(TimerKind.RETRY)
            recordError(s, AdvertisingError.BLUETOOTH_OFF, LogOp.START)
        }
    }

    /**
     * Deneme yapılır mı: ON; NO_ADAPTER (Q5: sonuç kalıcı NOT_SUPPORTED olur); UNKNOWN (R5: okuma başarısız ya da
     * tanınmayan durum; karar bağdaştırıcının kendi radyo denetimine bırakılır, kapalıysa BLUETOOTH_OFF döner).
     */
    private fun mayAttempt(radio: RadioState): Boolean =
        radio == RadioState.ON || radio == RadioState.NO_ADAPTER || radio == RadioState.UNKNOWN

    private fun isPermanent(s: Session): Boolean = s.error?.let { RetryPolicy.classify(it) == ErrorClass.PERMANENT } == true

    // ---- zamanlayıcılar ---------------------------------------------------------------------------

    private fun onTimer(kind: TimerKind, token: Int) {
        if (timerTokens[kind] != token) return
        timerTokens.remove(kind)
        timerJobs.remove(kind)
        timerDue.remove(kind)
        val s = session ?: return
        when (kind) {
            TimerKind.HEARTBEAT -> {
                val fired = now()
                s.heartbeatFired = s.heartbeatDue to fired
                log.debug("sos heartbeat late=${fired - s.heartbeatDue}ms")
                // F1: #4'ün yeni seq'i kalıcı yazıp Update(heartbeat=true) göndermesi kilitle sürsün; kilit şimdi
                // yenilenir (en çok 10 sn), böylece süre bu andan sayılır (bir işlem kilidi daha eski olabilir).
                s.heartbeatWakeSince = fired
                acquireWake()
                sink(SosEvent.Heartbeat)
                // Olay kaybolsa ya da yok sayılsa da tempo sürsün.
                s.heartbeatDue = fired + HEARTBEAT_MS
                arm(TimerKind.HEARTBEAT, s.heartbeatDue)
            }
            TimerKind.PHASE -> {
                decidePhase(s, readBattery(s))
                if (s.set != SetState.None) {
                    s.pendingPhase = s.phase
                    continuePending(s)
                }
            }
            TimerKind.RETRY -> if (s.set == SetState.None && !isPermanent(s)) tryIfRadioOn(s)
            TimerKind.WATCHDOG -> if (s.set != SetState.None) {
                val op = when (val set = s.set) {
                    is SetState.Op -> logOp(set.kind)
                    else -> LogOp.START
                }
                log.debug("sos broadcast watchdog: no callback for ${op.key}")
                fail(s, RetryPolicy.map(BleFailure.Watchdog), LogOp.WATCHDOG, stopSet = true)
            }
        }
    }

    private fun armHeartbeat(s: Session, degraded: Boolean) {
        s.heartbeatDue = now() + if (degraded) DEGRADED_HEARTBEAT_MS else HEARTBEAT_MS
        arm(TimerKind.HEARTBEAT, s.heartbeatDue)
    }

    /**
     * elapsedRealtime'ı en çok [TICK_MS] arayla okuyan döngü (Q3 a): CPU uykudayken `delay` ilerlemeyebilir;
     * döngü ilk uyanışta gecikmeyi fark eder. Zamanlayıcı beklerken WakeLock yok (D18); yalnızca bir işlemin
     * geri çağrısı beklenirken (bekçi dahil) ve kalp atışı gidiş-dönüşünde (F1) R1 (b) kilidi tutulur.
     * Q3 takibi: kalp atışı ve evre için [syncAlarm] ayrıca bir allow-while-idle alarmı kurar; hangisi önce
     * uyanırsa o ateşler (belirteç ikincisini atar).
     */
    private fun arm(kind: TimerKind, dueElapsedMs: Long) {
        cancel(kind)
        val token = ++tokenSeq
        timerTokens[kind] = token
        timerDue[kind] = dueElapsedMs
        timerJobs[kind] = scope.launch {
            while (true) {
                val left = dueElapsedMs - now()
                if (left <= 0) break
                delay(minOf(left, TICK_MS))
            }
            commands.trySend(Cmd.TimerFired(kind, token))
        }
    }

    private fun cancel(kind: TimerKind) {
        timerJobs.remove(kind)?.cancel()
        timerTokens.remove(kind)
        timerDue.remove(kind)
    }

    // ---- Q3 takibi: allow-while-idle alarmı (§12.5) ------------------------------------------------

    /**
     * Alarm yalnızca kalp atışı ve evre zamanlayıcılarının en erken vadesine kurulur (yeniden deneme merdiveni,
     * işlem bekçisi ve durdurma onayı için değil). İkisi de yoksa (oturum bitti) iptal edilir. Vade değişmediyse
     * Android çağrılmaz. 30 sn'lik bozuk kalp atışı da kurulur; Android sıklığı kendisi kısar (§12.5).
     */
    private fun syncAlarm() {
        val want = if (session == null) null else listOfNotNull(timerDue[TimerKind.HEARTBEAT], timerDue[TimerKind.PHASE]).minOrNull()
        if (want == alarmAt) return
        alarmAt = want
        try {
            if (want == null) wakeAlarm.cancel() else wakeAlarm.schedule(want, onAlarm)
        } catch (e: Exception) {
            log.debug("sos broadcast alarm ${if (want == null) "cancel" else "schedule"} failed: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Alarm çaldı: vadesi gelmiş her zamanlayıcı (vade sırasıyla) TimerFired gibi, güncel belirteciyle ateşlenir;
     * sayaç işi iptal edilir. Sayaç sonra yetişse ya da TimerFired'ı zaten kuyruğa koymuş olsa bile belirteç artık
     * geçersizdir, çift ateşleme olmaz. Ardından [syncAlarm] sonraki vadeye yeniden kurar.
     */
    private fun onAlarmWake() {
        val el = now()
        val at = alarmAt
        alarmAt = null
        if (at != null) log.debug("sos broadcast alarm wake late=${el - at}ms") else log.debug("sos broadcast alarm wake stale")
        val due = timerDue.entries.filter { it.value <= el }.sortedBy { it.value }.map { it.key }
        for (kind in due) {
            // Önceki ateşleme bu türü yeniden kurmuş ya da iptal etmiş olabilir: yeniden denetlenir.
            val token = timerTokens[kind] ?: continue
            if ((timerDue[kind] ?: continue) > el) continue
            timerJobs[kind]?.cancel()
            onTimer(kind, token)
        }
    }

    // ---- girdiler ---------------------------------------------------------------------------------

    private fun decidePhase(s: Session, bat: Int?) {
        val d = IntervalPolicy.decide(now() - s.anchorElapsedMs, bat, s.latchedLow)
        s.phase = d.phase
        s.latchedLow = d.latchedLow
        s.policyBattery = bat
    }

    /**
     * E3: (sid, seq) için baytlar bir kez kurulur. K3 kapısı en çok 1 sn beklenir; zaman aşımı ya da hata
     * sağlığı HİÇ göndermez (AC-27) ve kişi sayısı için son bilineni kullanır. Dönen değer: girdi alınamadı ya
     * da paket kurulamadı (kalp atışı 30 sn'ye iner; her kalp atışı yeni seq ile yeniden kurar).
     *
     * R2: kapının fırlattığı iptal (ör. iç içe `withTimeout`) aktörün kendisi iptal edilmedikçe girdi hatasıdır.
     * R3: kurma hatası (her istisna) kalıcı hata yapılmaz; [onBuildFailed]. R4: Android'den önce boyut denetimi;
     * 31 baytı aşan veri kalıcı DATA_TOO_LARGE'dır.
     */
    private suspend fun buildBytes(s: Session, active: SosState.SosActive, bat: Int?): Boolean {
        val read = try {
            withTimeoutOrNull(INPUTS_TIMEOUT_MS) { inputs.current() }
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            null
        } catch (e: Exception) {
            null
        }
        val degraded = read == null
        val packetInputs = if (read != null) {
            s.lastHeadcount = read.headcount
            read
        } else {
            log.debug("sos broadcast inputs unavailable; health omitted")
            PacketInputs(headcount = s.lastHeadcount ?: 1, health = HealthInfo.NONE)
        }
        val data = try {
            // Q4: okunamayan pil = bu oturumdaki son iyi değer, yoksa 0.
            buildPacket(active, packetInputs, bat ?: s.lastGoodBattery ?: 0, wallClock())
        } catch (e: Exception) {
            onBuildFailed(s, e)
            return true
        }
        if (!LegacyAdvertisement.fits(data)) {
            // R4: Android'e hiç gitmez; kalıcı. Set (varsa) kaldırılır, oturum tutarlı biçimde kalıcı hatadadır.
            log.debug("sos broadcast packet too large: ${data.size} bytes")
            fail(s, AdvertisingError.DATA_TOO_LARGE, LogOp.BUILD, stopSet = true)
            return degraded
        }
        s.bytes = data
        s.bytesKey = Key(active.sessionId, active.seq)
        return degraded
    }

    /**
     * R3: programlama hatası (ör. geçersiz sid/seq). Önceki baytlar (varsa) yayında/önbellekte kalır; oturum
     * kalıcı hataya geçmez, merdiven kurulmaz (yeniden kurma yalnızca yeni (sid, seq) ile olur: kalp atışı).
     * Başka bir hata gösterilmiyorsa INTERNAL_ERROR bildirilir; sessiz oturum kalmaz.
     */
    private fun onBuildFailed(s: Session, e: Exception) {
        log.debug("sos broadcast packet build failed: ${e.javaClass.simpleName}")
        s.buildFailed = true
        broadcastLog.error(s.current.sessionId, s.current.seq, AdvertisingError.INTERNAL_ERROR, LogOp.BUILD)
        if (s.error == null) sink(SosEvent.AdvertisingFailed(AdvertisingError.INTERNAL_ERROR))
    }

    private fun readBattery(s: Session): Int? {
        val value = try {
            battery.percent()
        } catch (e: Exception) {
            null
        }?.takeIf { it in 0..100 }
        if (value != null) s.lastGoodBattery = value
        return value
    }

    private fun readRadio(): RadioState = try {
        btState.current()
    } catch (e: Exception) {
        RadioState.UNKNOWN
    }

    private fun now(): Long = clock.elapsedRealtimeMillis()

    private fun genOf(set: SetState): Int? = when (set) {
        SetState.None -> null
        is SetState.Starting -> set.gen
        is SetState.Live -> set.gen
        is SetState.Op -> set.gen
    }

    private fun logOp(kind: OpKind): LogOp = when (kind) {
        OpKind.DATA -> LogOp.DATA
        OpKind.PARAMS -> LogOp.PARAMS
        OpKind.DISABLE, OpKind.ENABLE -> LogOp.ENABLE
    }

    private fun merge(old: UpdateNote?, new: UpdateNote): UpdateNote =
        if (old == null) new else UpdateNote(old.heartbeat || new.heartbeat, new.lateMs ?: old.lateMs, new.bat)

    companion object {
        const val HEARTBEAT_MS = 300_000L
        const val DEGRADED_HEARTBEAT_MS = 30_000L
        const val TICK_MS = 10_000L
        const val OP_TIMEOUT_MS = 5_000L
        const val INPUTS_TIMEOUT_MS = 1_000L

        /** R8: durdurulan Live setin onAdvertisingSetStopped'ı en çok bu kadar beklenir (AC-01 durdurma ≤ 5 sn). */
        const val STOP_CONFIRM_MS = 2_000L

        /** R7: bu kadar süre yayında kalan setin kaybında merdiven baştan (5 sn) başlar. */
        const val LADDER_RESET_LIVE_MS = 60_000L

        /**
         * OSP-103: [beforeSession] en çok bu kadar bekletir. Aktarıcının durması en çok ~2 sn sürer; AC-01'in 5 sn'si ve
         * komutun 10 sn'lik kilidi içinde kalır.
         */
        const val GATE_TIMEOUT_MS = 3_000L

        /** R1 (b): bir işlem için alınan kilidin süresi (üst sınır, işlem bekçisi 5 sn'den uzun). */
        const val WAKE_LOCK_MS = BroadcastWakeLock.MAX_TIMEOUT_MS

        /** = `AdvertisingSetParameters.TX_POWER_HIGH` (Q1: her evrede); IntervalPolicyTest denetler. */
        const val TX_POWER_HIGH_DBM = 1
    }
}
