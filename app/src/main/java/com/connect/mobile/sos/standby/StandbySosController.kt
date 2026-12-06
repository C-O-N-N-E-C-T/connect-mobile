package com.connect.mobile.sos.standby

import com.connect.mobile.auth.grant.MonotonicClock
import com.connect.mobile.readiness.GatePurpose
import com.connect.mobile.readiness.ReadinessEvaluator
import com.connect.mobile.readiness.ReadinessProbe
import com.connect.mobile.sos.SosController
import com.connect.mobile.sos.SosEvent
import com.connect.mobile.sos.SosState
import com.connect.mobile.util.AppLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.security.SecureRandom
import java.util.Random

/**
 * OSP-87 (#4, D1): gerçek [SosController]. Süreç boyunca tek örnek (AppContainer), SosState makinesinin ve
 * seqNum ilerlemesinin tek sahibi (K2, K4). Nöbetçi ön plan servisi yalnızca süreci canlı tutar; bu sınıf
 * onu [StandbyHost] ile başlatır/durdurur.
 *
 * İş parçacığı modeli (tasarım §3.3): [send] bloklamaz (sınırsız kanal). Tek bir aktör eşyordamı olayları
 * sırayla işler: `indirge → yaz (D3) → yayınla → yan etkiler`. Geri sayım zamanlayıcısı elapsedRealtime'ı
 * en çok 1 sn arayla okuyan bir döngüdür ve bitişte aktöre `Expire(bitiş)` belirteci gönderir. [scope]
 * tek iş parçacıklı olmalıdır (üretimde `Dispatchers.Default.limitedParallelism(1)`, testte sanal zaman).
 *
 * D2: kayıt kurucuda en çok [firstReadTimeoutMs] beklenerek okunur ve GERÇEK durum ilk değer olarak
 * yayınlanır (geçici Off yok). Süre dolarsa önce Off, sonra geç gelen kayıt yayınlanır.
 *
 * @param batteryExemptNow D13 taban çizgisi: durum Off'tan çıkarken pil muafiyeti okunur ve kaydedilir.
 * @param healthAlerts D8 uyarısı yalnızca Off olmayan durum servisini kaybettiğinde; kullanıcı nöbeti
 *   kapatınca geçersiz nedenler kalkar.
 */
class StandbySosController(
    private val scope: CoroutineScope,
    private val store: SosStateStore,
    private val clock: MonotonicClock,
    private val wallClock: () -> Long,
    private val settings: CountdownSettings,
    private val host: StandbyHost,
    private val wakeLock: CountdownWakeLock,
    private val alert: CountdownAlert,
    private val broadcaster: SosBroadcaster,
    private val selfCheck: SelfCheckScheduler,
    private val log: AppLogger,
    private val random: Random = SecureRandom(),
    private val batteryExemptNow: () -> Boolean? = { null },
    private val healthAlerts: HealthAlerts = HealthAlerts.NONE,
    firstReadTimeoutMs: Long = FIRST_READ_TIMEOUT_MS,
) : SosController {

    private sealed interface Command {
        data class Event(val event: SosEvent) : Command
        data class Expire(val deadlineElapsedMs: Long) : Command
        data object HostStarted : Command
        data object AppForeground : Command
        data object StopHostIfOff : Command
        data class EnsureHost(val done: CompletableDeferred<HostStart?>) : Command
        data class HostFailed(val result: HostStart) : Command
        data class Barrier(val done: CompletableDeferred<Unit>) : Command
    }

    private val commands = Channel<Command>(Channel.UNLIMITED)
    private val _state: MutableStateFlow<SosState>
    override val state: StateFlow<SosState>

    // Yalnızca aktör (ve kurucu, aktör başlamadan önce) yazar.
    private var machine: SosMachine
    private var writePending = false
    private var timer: Job? = null

    /**
     * OSP-88 review R1 (a): süre dolduktan sonra geri sayım WakeLock'u hâlâ tutuluyor; yayıncının ilk
     * sonucunda ya da SosActive'den çıkışta bırakılır.
     */
    private var wakeUntilBroadcast = false

    /** D13: nöbet başlarken pil muafiyeti; Off'ta null. Öz denetim başka iş parçacığından okur. */
    @Volatile private var batteryBaseline: Boolean?

    init {
        val record = try {
            store.readBlocking(firstReadTimeoutMs)
        } catch (e: Exception) {
            null
        }
        val restore = SosRestore.restore(record, context())
        machine = restore.next
        batteryBaseline = if (restore.next.state == SosState.Off) null else record?.batteryExemptBaseline
        _state = MutableStateFlow(initialPublished(record, restore))
        state = _state.asStateFlow()
        scope.launch {
            if (record == null) restoreLate() else applyRestore(restore)
            for (command in commands) process(command)
        }
    }

    override fun send(event: SosEvent) {
        commands.trySend(Command.Event(event))
    }

    /** Servis `startForeground`'ı başarıyla çağırdı (§3.6). */
    fun onHostStarted() {
        commands.trySend(Command.HostStarted)
    }

    /** D8: servis başlatılamadı (kapı engelledi ya da sistem izin vermedi). */
    fun onHostStartFailed(result: HostStart) {
        commands.trySend(Command.HostFailed(result))
    }

    /**
     * Review M2: uygulamanın bir ekranı ön plana geldi. Durum Off değilse ve servis çalışmıyorsa servis
     * yeniden başlatılır (ön plandayken arka plan başlatma yasağı yoktur); başarısızsa D8.
     */
    fun onAppForeground() {
        commands.trySend(Command.AppForeground)
    }

    /**
     * Review L5: öz denetimin tek yeniden başlatma denemesi, tek yazar üzerinden. Başarısızlıkta D8 uygulanır,
     * çalışan servis bulunursa `PERMISSION_MISSING` kalkar. Durum Off ise hiçbir şey yapmaz ve null döner.
     */
    suspend fun ensureHost(): HostStart? {
        val done = CompletableDeferred<HostStart?>()
        commands.send(Command.EnsureHost(done))
        return done.await()
    }

    /**
     * Review N10: servis, geri yükleme sonrası durum Off ise durdurulsun. Karar tek yazarda verilir; "Off mu?"
     * okuması ile durdurma arasında başka bir geçiş araya giremez (aktör geri yüklemeyi önce bitirir).
     */
    fun stopHostIfOff() {
        commands.trySend(Command.StopHostIfOff)
    }

    /** Öz denetim girdisi (D13); bloklayan okuma yapar, ana iş parçacığında çağrılmamalı. */
    fun selfCheckInput(probe: ReadinessProbe): SelfCheckInput {
        val facts = probe.snapshot()
        return SelfCheckInput(
            expectedRunning = state.value != SosState.Off,
            serviceRunning = host.isRunning(),
            userStartBlockers = ReadinessEvaluator.evaluate(facts, emptySet()).blockers(GatePurpose.USER_START),
            batteryExempt = facts.ignoringBatteryOptimizations,
            batteryExemptBaseline = batteryBaseline,
        )
    }

    /** Kuyruktaki her şey (geri yükleme yan etkileri dahil) işlenene kadar bekler (öz denetim işçisi için). */
    suspend fun awaitIdle() {
        val done = CompletableDeferred<Unit>()
        commands.send(Command.Barrier(done))
        done.await()
    }

    private suspend fun process(command: Command) {
        when (command) {
            is Command.Event -> {
                applyTransition(SosReducer.reduce(machine, command.event, context()), command.event.name())
                val event = command.event
                if (event == SosEvent.AdvertisingStarted || event is SosEvent.AdvertisingFailed) {
                    releaseWakeUntilBroadcast("broadcast result")
                }
            }
            is Command.Expire -> {
                val t = SosReducer.expire(machine, command.deadlineElapsedMs, context())
                // AC-01 (§7.2): bitiş anı; BleSosBroadcaster başlangıç anını loglar (fark ≤ 5 sn).
                if (!t.ignored) log.debug("AC01 expire=${clock.elapsedRealtimeMillis()}")
                applyTransition(t, "Expire")
            }
            Command.HostStarted -> {
                log.debug("sos host started in ${machine.state.kind()}")
                hostStarted()
            }
            Command.AppForeground ->
                if (machine.state != SosState.Off && !host.isRunning()) ensureHostNow(d8OnNotAllowed = false)
            is Command.EnsureHost -> command.done.complete(ensureHostNow(d8OnNotAllowed = true))
            Command.StopHostIfOff -> if (machine.state == SosState.Off) {
                log.debug("sos host stop: state is Off after restore")
                host.stop()
            }
            is Command.HostFailed -> hostFailed(command.result)
            is Command.Barrier -> command.done.complete(Unit)
        }
    }

    /** D3: yaz → yayınla → yan etkiler. Yazma hatasında bellekte sürer, sonraki geçişte yeniden yazar. */
    private suspend fun applyTransition(t: Transition, label: String) {
        val from = machine.state
        machine = t.next
        val to = machine.state
        if (from == SosState.Off && to != SosState.Off) batteryBaseline = readBatteryExempt()
        if (to == SosState.Off) batteryBaseline = null
        if (t.persist || writePending) persist()
        _state.value = to
        if (!t.ignored && from.kind() != to.kind()) log.debug("sos $label: ${from.kind()} -> ${to.kind()}")
        runEffects(t.effects)
        if (to !is SosState.SosActive) releaseWakeUntilBroadcast("left SosActive")
        // Review N6: kullanıcı nöbeti/SOS'u kapattı (D8 değil): nöbetle ilgili uyarı nedenleri kalkar.
        if (from != SosState.Off && to == SosState.Off && label != HOST_FAILED) notifyAlerts { healthAlerts.standbyEnded() }
    }

    private suspend fun applyRestore(t: Transition) {
        log.debug("sos restored ${t.next.state.kind()}")
        if (t.persist) persist()
        _state.value = machine.state
        runEffects(t.effects)
    }

    /** D2: sınırlı okuma süresi dolduysa kayıt şimdi okunur; Off yayınlanmıştı, şimdi gerçek değer gelir. */
    private suspend fun restoreLate() {
        val record = try {
            store.read()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.debug("sos state read failed: ${e.javaClass.simpleName}")
            null
        } ?: return
        val t = SosRestore.restore(record, context())
        if (t.next.state == SosState.Off) return
        machine = t.next
        batteryBaseline = record.batteryExemptBaseline
        applyRestore(t)
    }

    private suspend fun persist() {
        try {
            store.write(PersistedSos.of(machine, clock.bootCount(), batteryBaseline))
            writePending = false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // D3 (i): depolama SOS'u asla engellemez.
            writePending = true
            log.debug("sos persist failed: ${e.javaClass.simpleName}; retry on next transition")
        }
    }

    private suspend fun hostFailed(result: HostStart) {
        val t = SosReducer.hostFailed(machine)
        log.debug("sos host start failed (${hostFailureKind(result)}) in ${machine.state.kind()}")
        if (t.ignored) return
        applyTransition(t, HOST_FAILED)
        // Review N4: Off'ta (ör. kullanıcı nöbeti kapattıktan sonra gelen sticky yeniden başlatma) uyarı yok.
        notifyAlerts { healthAlerts.hostFailed(result) }
    }

    private suspend fun hostStarted() {
        val t = SosReducer.hostStarted(machine)
        if (!t.ignored) applyTransition(t, "HostStarted")
    }

    /**
     * Off değilse servisi başlatır. Zaten çalışan servis bulunursa M2 hatası kalkar.
     *
     * @param d8OnNotAllowed false (ekran ön plana geldi, review L6): sistemin başlatmayı reddetmesi (ör. süreç
     *   henüz görünür sayılmadı) durumu değiştirmez; sonraki ekran açılışında yeniden denenir. Kapı engeli
     *   (Blocked, ör. BT izni geri alındı) her zaman D8'dir.
     */
    private suspend fun ensureHostNow(d8OnNotAllowed: Boolean): HostStart? {
        if (machine.state == SosState.Off) return null
        val result = try {
            host.ensureRunning()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            HostStart.NotAllowed(e.javaClass.simpleName)
        }
        if (result is HostStart.NotAllowed && !d8OnNotAllowed) {
            log.debug("sos host start not allowed on foreground (${result.reason}); retry on next screen")
        } else if (result !is HostStart.Started) {
            hostFailed(result)
        } else if (host.isRunning()) {
            // Yeni başlatmada onHostStarted servisten gelir; çalışan serviste o çağrı gelmez.
            hostStarted()
        }
        return result
    }

    private fun notifyAlerts(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            log.debug("sos health alert failed: ${e.javaClass.simpleName}")
        }
    }

    private suspend fun runEffects(effects: List<SosEffect>) {
        var failure: HostStart? = null
        for (effect in effects) {
            try {
                when (effect) {
                    SosEffect.EnsureHost -> host.ensureRunning().let { if (it !is HostStart.Started) failure = it }
                    SosEffect.StopHost -> host.stop()
                    SosEffect.EnsureAlertChannel -> alert.ensureChannel()
                    is SosEffect.ArmCountdown -> arm(effect.deadlineElapsedMs)
                    SosEffect.DisarmCountdown -> disarm()
                    SosEffect.DisarmCountdownKeepWakeLock -> disarmKeepWakeLock()
                    SosEffect.ShowAlert -> alert.show()
                    SosEffect.CancelAlert -> alert.cancel()
                    is SosEffect.BroadcastStart -> broadcaster.start(effect.active)
                    is SosEffect.BroadcastUpdate ->
                        if (effect.heartbeat) broadcaster.heartbeatUpdate(effect.active) else broadcaster.update(effect.active)
                    SosEffect.BroadcastStop -> broadcaster.stop()
                    SosEffect.ScheduleSelfCheck -> selfCheck.schedule()
                    SosEffect.CancelSelfCheck -> selfCheck.cancel()
                    is SosEffect.LogIgnored -> log.debug("sos ignored ${effect.event.name()} in ${effect.stateKind}")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Bir yan etkinin hatası diğerlerini ve aktörü durdurmaz.
                log.debug("sos effect ${effect.javaClass.simpleName} failed: ${e.javaClass.simpleName}")
            }
        }
        // D8, listenin geri kalanı bittikten sonra (ör. ScheduleSelfCheck'ten sonra CancelSelfCheck gelsin).
        failure?.let { hostFailed(it) }
    }

    /** Zamanlayıcı önce kurulur (WakeLock hatası SOS'u engellemesin), sonra kalan süre + 15 sn WakeLock (D18). */
    private fun arm(deadline: Long) {
        timer?.cancel()
        wakeUntilBroadcast = false
        timer = scope.launch {
            while (true) {
                val left = deadline - clock.elapsedRealtimeMillis()
                if (left <= 0) break
                delay(minOf(left, TICK_MS))
            }
            commands.trySend(Command.Expire(deadline))
        }
        val remaining = (deadline - clock.elapsedRealtimeMillis()).coerceAtLeast(0L)
        wakeLock.acquire(remaining + WAKE_LOCK_MARGIN_MS)
    }

    private fun disarm() {
        timer?.cancel()
        timer = null
        wakeUntilBroadcast = false
        wakeLock.release()
    }

    /**
     * R1 (a): zamanlayıcı kalkar, WakeLock kalır. Kilit `arm`daki süreli alınışla (kalan + 15 sn) sınırlıdır;
     * burada yeniden alınmaz ve uzatılmaz.
     */
    private fun disarmKeepWakeLock() {
        timer?.cancel()
        timer = null
        wakeUntilBroadcast = true
    }

    private fun releaseWakeUntilBroadcast(reason: String) {
        if (!wakeUntilBroadcast) return
        wakeUntilBroadcast = false
        try {
            wakeLock.release()
        } catch (e: Exception) {
            log.debug("sos wake lock release failed: ${e.javaClass.simpleName}")
        }
        log.debug("sos countdown wake lock released: $reason")
    }

    private fun readBatteryExempt(): Boolean? = try {
        batteryExemptNow()
    } catch (e: Exception) {
        null
    }

    private fun context() = ReduceContext(
        nowElapsedMs = clock.elapsedRealtimeMillis(),
        nowWallMs = wallClock(),
        bootCount = clock.bootCount(),
        countdownMs = clampCountdownMs(settings.countdownMs()),
        newSessionId = { SeqPolicy.newSessionId(random) },
        hostRunning = hostRunning(),
    )

    /** OSP-88 Q2 (c): okunamazsa çalışmıyor sayılır (D8 hatası korunur). */
    private fun hostRunning(): Boolean = try {
        host.isRunning()
    } catch (e: Exception) {
        false
    }

    /**
     * D2 + D3: kurucunun yayınladığı ilk değer. Kayıt değişmiyorsa geri yüklenen durumun kendisi. SosActive
     * geri yüklemesinde diskteki (önceden yayınlanmış) değer; seq + 1 aktörde yazıldıktan sonra yayınlanır.
     * Geri sayımdan türeyen yeni durum (taze sayaç ya da yeni oturum) hemen yayınlanır; diske ve yayına
     * (BroadcastStart) aktörün ilk adımında, yan etkilerden önce gider.
     */
    private fun initialPublished(record: PersistedSos?, restore: Transition): SosState {
        val next = restore.next.state
        if (!restore.persist || record?.kind != PersistedSos.Kind.SOS_ACTIVE) return next
        val sessionId = record.sessionId
        val seq = record.seq
        val startedAt = record.startedAtEpochMs
        return if (sessionId != null && seq != null && startedAt != null) {
            SosState.SosActive(sessionId, seq, startedAt)
        } else {
            next
        }
    }

    private fun hostFailureKind(result: HostStart): String = when (result) {
        HostStart.Started -> "started"
        is HostStart.Blocked -> "blocked"
        is HostStart.NotAllowed -> "not allowed: ${result.reason}"
    }

    companion object {
        /** D2: süreç başında kaydı en çok bu kadar bekle. */
        const val FIRST_READ_TIMEOUT_MS = 300L

        /** D18: WakeLock = kalan süre + 15 sn. */
        const val WAKE_LOCK_MARGIN_MS = 15_000L

        /** Zamanlayıcı elapsedRealtime'ı en çok bu aralıkla okur (§3.3). */
        const val TICK_MS = 1_000L

        private const val HOST_FAILED = "HostFailed"
    }
}
