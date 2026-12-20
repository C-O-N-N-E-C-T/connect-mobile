package com.connect.mobile.relay

import com.connect.mobile.mode.AppMode
import com.connect.mobile.sos.SosState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * OSP-103 (S6-4, FR-RL-01/02, AC-08, K4): gerçek [RelayController]; aktarımın NE ZAMAN çalışacağına karar verir. Motor ve
 * servis OSP-102'nindir ([launcher]).
 *
 * **İş parçacığı.** Tek bir aktör eşyordamı komutları sırayla işler; aşağıdaki değişkenlere yalnızca o yazar. [scope] tek
 * iş parçacıklı olmalıdır (üretimde `Dispatchers.Default.limitedParallelism(1)`). [send] ve [onEngineEvent] yalnızca
 * kuyruğa ekler. [RelayServiceLauncher.stop] en çok ~2 sn askıda kalır; arada gelen olaylar sırada bekler.
 *
 * **Onay (AC-S6-4.1).** Depo HER [RelayServiceLauncher.start]'tan hemen önce yeniden okunur ([tryStart], tek başlatma
 * yeri): geçerli onay ya da açık anahtar yoksa başlatılmaz. Okunamayan depo "onay yok" sayılır.
 *
 * **Yeniden değerlendirme.** Her olay [facts]'i günceller, sonra [evaluate] tek yerden karar verir. Sistem başlatmayı
 * reddederse (Android 12+ arka plan yasağı) durum değişmez; koşullar uygun kaldıkça sonraki her olay yeniden dener (D7).
 *
 * @param sosState telefonun kendi SOS'u; hem izlenir hem karar anında taze okunur.
 * @param activeRun çalışan motor ([RelayRunner.activeRun]).
 * @param batteryPollMs pil örnekleme aralığı (pil yayınları ayrıca dinlenir).
 * @param debug logcat satırı (kişisel veri yok).
 */
class DefaultRelayController(
    private val scope: CoroutineScope,
    private val store: RelayConsentStore,
    private val environment: RelayEnvironment,
    private val sosState: StateFlow<SosState>,
    private val launcher: RelayServiceLauncher,
    private val activeRun: StateFlow<ActiveRun?>,
    private val log: RelayLog,
    private val batteryPollMs: Long = RelayConfig.DEFAULT.batteryPollMs,
    private val debug: (String) -> Unit = {},
) : RelayController {

    private sealed interface Command {
        data class Event(val event: RelayEvent) : Command
        data object SosChanged : Command
        data object RunChanged : Command
        data object Poll : Command
        data object Foreground : Command
        data object CountersChanged : Command
        data class EngineFatal(val runId: Int, val reason: SuspendReason) : Command
        data class StartTimeout(val token: Int) : Command
        data class RetryDue(val token: Int) : Command
        data class Healthy(val runId: Int) : Command
        data class OwnSosGate(val done: CompletableDeferred<Unit>) : Command
        data class ServiceRestarted(val proceed: CompletableDeferred<Boolean>) : Command
    }

    private enum class Phase { OFF, STARTING, ACTIVE, SUSPENDED }

    private val commands = Channel<Command>(Channel.UNLIMITED)
    private val counterSignal = Channel<Unit>(Channel.CONFLATED)
    private val recorder = RelayEventRecorder(log, onCountersChanged = { counterSignal.trySend(Unit) })

    private val _state = MutableStateFlow<RelayState>(RelayState.Off)
    override val state: StateFlow<RelayState> = _state.asStateFlow()

    // --- yalnızca aktör yazar ---

    private var phase = Phase.OFF
    private var facts = RelayFacts()

    /** Kullanıcı aktarımı açık bıraktı ve onay geçerli (depodan). */
    private var wanted = false
    private var rescuer = false

    /** Bu oturumda (Off'tan beri) relay_on yazıldı mı: sonraki Active'ler `resume` yazar. */
    private var onLogged = false
    private var runId: Int? = null

    /** STARTING zaman aşımında dönülecek durum. */
    private var beforeStart: Pair<Phase, RelayState> = Phase.OFF to RelayState.Off

    /** Ölümcül hatadan sonraki TEK otomatik deneme hakkı. Enable, Bluetooth kapat-aç ya da [HEALTHY_MS] yeniler. */
    private var retryAvailable = true
    private var startToken = 0
    private var retryToken = 0
    private var startTimeout: Job? = null
    private var retry: Job? = null

    /** Active süresince: boşaltma, sayaç yenileme ve sağlıklı süre. */
    private val activeJobs = mutableListOf<Job>()
    private var poll: Job? = null
    private var observer: AutoCloseable? = null

    init {
        scope.launch {
            guarded { onInit() }
            for (command in commands) guarded { handle(command) }
        }
        scope.launch { sosState.collect { commands.trySend(Command.SosChanged) } }
        scope.launch { activeRun.collect { commands.trySend(Command.RunChanged) } }
    }

    override fun send(event: RelayEvent) {
        commands.trySend(Command.Event(event))
    }

    /** [RelayRunner]'ın eşzamanlı olay kancası: günlük ve sayaçlar burada, ölümcül hata aktörde işlenir. */
    fun onEngineEvent(runId: Int, event: RelayEngineEvent) {
        recorder.onEvent(event)
        val fatal = when (event) {
            is RelayEngineEvent.AdvertiserFailed -> SuspendReason.ADVERTISER_ERROR.takeIf { event.fatal }
            is RelayEngineEvent.ScannerFailed -> SuspendReason.SCANNER_ERROR.takeIf { event.fatal }
            else -> null
        }
        if (fatal != null) commands.trySend(Command.EngineFatal(runId, fatal))
    }

    /** Uygulama ön plana geldi: izinler dahil her şey taze okunur ve reddedilmiş başlatma yeniden denenir (D7). */
    fun onAppForeground() {
        commands.trySend(Command.Foreground)
    }

    /**
     * K4 kapısı: kurbanın yayını başlamadan hemen önce çağrılır; aktarım yayından ve taramadan çekilince döner
     * (çalışmıyorsa hemen). SOS'u bekletmemek için süre sınırını ÇAĞIRAN koyar.
     */
    suspend fun yieldToOwnSos() {
        val done = CompletableDeferred<Unit>()
        commands.trySend(Command.OwnSosGate(done))
        done.await()
    }

    /**
     * Süreç öldükten sonra sistem servisi yeniden başlattı (yapışkan, null intent). true: servis ön plana geçip motoru
     * bağlamalı; false: kendini durdurmalı.
     */
    suspend fun onServiceRestarted(): Boolean {
        val proceed = CompletableDeferred<Boolean>()
        commands.trySend(Command.ServiceRestarted(proceed))
        return proceed.await()
    }

    /** Bir komutun beklenmeyen hatası aktörü durdurmaz. */
    private suspend fun guarded(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            // Yalnızca aktörün KENDİ iptali yukarı atılır; bir kapının iç iptali (ör. zaman aşımı) aktörü durdurmaz.
            currentCoroutineContext().ensureActive()
            debug("relay command failed: ${e.javaClass.simpleName}")
        } catch (e: Exception) {
            debug("relay command failed: ${e.javaClass.simpleName}")
        }
    }

    private suspend fun handle(command: Command) {
        when (command) {
            is Command.Event -> onEvent(command.event)
            Command.SosChanged -> onSos(isBusy(sosState.value))
            Command.RunChanged -> onRunChanged()
            Command.Poll, Command.Foreground -> if (watching()) {
                readEnvironment()
                evaluate()
            }
            Command.CountersChanged -> if (phase == Phase.ACTIVE) _state.value = active()
            is Command.EngineFatal -> onEngineFatal(command)
            is Command.StartTimeout -> if (command.token == startToken && phase == Phase.STARTING) startFailed("timeout")
            is Command.RetryDue -> if (command.token == retryToken && facts.error != null) {
                facts = facts.copy(error = null)
                evaluate()
            }
            is Command.Healthy -> if (phase == Phase.ACTIVE && command.runId == runId) retryAvailable = true
            is Command.OwnSosGate -> try {
                onSos(isBusy(sosState.value))
            } finally {
                command.done.complete(Unit)
            }
            is Command.ServiceRestarted -> {
                var proceed = false
                try {
                    proceed = serviceRestarted()
                } finally {
                    command.proceed.complete(proceed)
                }
            }
        }
    }

    /** Uygulama açılışı (T-4.18): onaylı ve açık bırakılmış aktarım yeniden değerlendirilir. */
    private suspend fun onInit() {
        facts = facts.copy(ownSos = isBusy(sosState.value))
        wanted = readSettings().let { it.hasConsent && it.enabled }
        if (wanted) resumeWatching()
    }

    private suspend fun onEvent(event: RelayEvent) {
        when (event) {
            RelayEvent.Enable -> onEnable()
            RelayEvent.Disable -> turnOff(RelayOffWhy.USER)
            RelayEvent.ConsentWithdrawn -> turnOff(RelayOffWhy.CONSENT_WITHDRAWN)
            is RelayEvent.Battery -> {
                facts = facts.copy(batteryPct = event.pct)
                evaluate()
            }
            is RelayEvent.Bluetooth -> {
                // Bluetooth'un kapanması hatayı siler: kapat-aç yeni bir başlangıçtır (Jira durum tablosu).
                if (!event.on) clearError()
                facts = facts.copy(bluetoothOn = event.on)
                evaluate()
            }
            is RelayEvent.Permissions -> {
                facts = facts.copy(permissionsGranted = event.granted)
                evaluate()
            }
            // Kuyrukta bekleyen eski bir "Off", o arada başlamış SOS'u gizlemesin: güncel değer de sayılır.
            is RelayEvent.Sos -> onSos(isBusy(event.state) || isBusy(sosState.value))
            is RelayEvent.ModeChanged -> onMode(event.mode)
        }
    }

    private suspend fun onEnable() {
        if (!readSettings().hasConsent) {
            // Onay yok: hiçbir şey başlamaz; ekran onay istemelidir (AC-08: %0).
            wanted = false
            goOff(RelayOffWhy.CONSENT_WITHDRAWN)
            return
        }
        // Ekran da yazar; burada da yazılır ki hızlı kapat-aç'ta sıradaki Disable'ın geç "false"u kalıcı olmasın.
        persistEnabled(true)
        wanted = true
        clearError()
        if (!rescuer) resumeWatching(fromEnable = true)
    }

    private suspend fun turnOff(why: RelayOffWhy) {
        wanted = false
        // Yazma durdurmayı (en çok ~2 sn), durdurma da yazmayı beklemez: arada ölen süreç aktarımı açık bırakmasın.
        coroutineScope {
            launch(start = CoroutineStart.UNDISPATCHED) { persistEnabled(false) }
            goOff(why)
        }
    }

    private suspend fun onSos(busy: Boolean) {
        facts = facts.copy(ownSos = busy)
        evaluate()
    }

    private suspend fun onMode(mode: AppMode) {
        val wasRescuer = rescuer
        rescuer = mode == AppMode.RESCUER
        if (rescuer) {
            goOff(RelayOffWhy.MODE_CHANGE) // anahtar açık kalır (K3)
        } else if (wasRescuer && wanted) {
            resumeWatching()
        }
    }

    private suspend fun onRunChanged() {
        // Değer komuttan değil akıştan okunur: kuyrukta bekleyen eski çalıştırma yenisi sanılmasın.
        val run = activeRun.value
        when {
            phase == Phase.STARTING && run != null -> becomeActive(run)
            phase == Phase.ACTIVE && run == null -> engineEnded()
            phase == Phase.ACTIVE -> runId = run?.id
        }
    }

    /** Motor biz durdurmadan bitti (servis yok edildi): günlüğe yazılır, sonraki olayda yeniden denenir. */
    private suspend fun engineEnded() {
        phase = Phase.OFF
        _state.value = RelayState.Off
        stopEngine()
        log.relayOff(RelayOffWhy.SERVICE_KILLED)
        onLogged = false
    }

    private suspend fun onEngineFatal(command: Command.EngineFatal) {
        // Yalnızca ŞU AN çalışan motorun hatası sayılır; durdurulmuş motorun geç olayı yenisini durduramaz.
        if (!isRunning() || activeRun.value?.id != command.runId) return
        // Asıl neden Bluetooth ya da izinse o gösterilir (OSP-102 R7).
        facts = facts.copy(bluetoothOn = environment.bluetoothOn(), permissionsGranted = environment.permissionsGranted())
        if (RelayDecider.block(facts, running = true) != null) {
            evaluate()
            return
        }
        facts = facts.copy(error = command.reason)
        evaluate()
        if (retryAvailable) {
            retryAvailable = false
            retry = after(ERROR_RETRY_MS, Command.RetryDue(++retryToken))
        }
    }

    private suspend fun serviceRestarted(): Boolean {
        val settings = readSettings()
        wanted = settings.hasConsent && settings.enabled
        if (!watching()) return false
        // Ölen süreç kendi sonunu yazamadı; `ts` bu yüzden yeniden başlama anıdır.
        if (!onLogged) log.relayOff(RelayOffWhy.SERVICE_KILLED)
        if (isRunning()) return true // açılış değerlendirmesi ([onInit]) servisi zaten istedi
        startWatching()
        readEnvironment()
        val block = if (isBusy(sosState.value)) SuspendReason.OWN_SOS else RelayDecider.block(facts, running = false)
        if (block != null) {
            showSuspended(block)
            return false
        }
        launcher.adoptRestartedService()
        starting()
        return true
    }

    // --- karar ---

    /** Anahtar açık, onay var ve kurtarıcı modunda değil: telefon olayları izlenir. */
    private fun watching() = wanted && !rescuer

    private fun isRunning() = phase == Phase.STARTING || phase == Phase.ACTIVE

    private suspend fun resumeWatching(fromEnable: Boolean = false) {
        startWatching()
        readEnvironment()
        evaluate(fromEnable)
    }

    private suspend fun evaluate(fromEnable: Boolean = false) {
        if (!watching()) return
        val running = isRunning()
        val block = RelayDecider.block(facts, running)
        when {
            block != null && running -> suspendRun(block)
            block != null -> {
                // Tablo: Off'tan Enable'da yalnız pil nedeni `suspend` yazar.
                val logIt = fromEnable && phase == Phase.OFF &&
                    (block == SuspendReason.BATTERY_LOW || block == SuspendReason.BATTERY_UNKNOWN)
                showSuspended(block)
                if (logIt) logSuspend(block)
            }
            !running -> tryStart()
        }
    }

    /** Tek başlatma yeri. */
    private suspend fun tryStart() {
        val settings = readSettings()
        if (!settings.hasConsent || !settings.enabled) {
            wanted = false
            goOff(if (settings.hasConsent) RelayOffWhy.USER else RelayOffWhy.CONSENT_WITHDRAWN)
            return
        }
        // K4: depo okuması uzun sürdüyse arada SOS başlamış, kapının süresi dolmuş olabilir. facts'e dokunulmaz:
        // kuyruktaki SosChanged onu günceller.
        if (isBusy(sosState.value)) {
            showSuspended(SuspendReason.OWN_SOS)
            return
        }
        val started = try {
            launcher.start()
        } catch (e: RuntimeException) {
            if (e is CancellationException) throw e
            false
        }
        if (!started) {
            debug("relay start refused; retry on the next event")
            return
        }
        starting()
        onRunChanged() // motor zaten çalışıyorsa akış yeni değer yaymaz
    }

    private fun starting() {
        beforeStart = phase to _state.value
        phase = Phase.STARTING
        _state.value = RelayState.Starting
        if (!onLogged) recorder.resetCounters()
        startTimeout?.cancel()
        startTimeout = after(START_TIMEOUT_MS, Command.StartTimeout(++startToken))
    }

    private suspend fun startFailed(why: String) {
        debug("relay start failed: $why")
        phase = beforeStart.first
        _state.value = beforeStart.second
        stopEngine()
    }

    private fun becomeActive(run: ActiveRun) {
        startTimeout?.cancel()
        phase = Phase.ACTIVE
        runId = run.id
        _state.value = active()
        if (onLogged) {
            log.resumed(facts.batteryPct)
        } else {
            log.relayOn(facts.batteryPct, run.config)
            onLogged = true
        }
        activeJobs += scope.launch { recorder.flushLoop() }
        activeJobs += scope.launch {
            for (signal in counterSignal) {
                commands.trySend(Command.CountersChanged)
                delay(COUNTER_REFRESH_MS)
            }
        }
        activeJobs += after(HEALTHY_MS, Command.Healthy(run.id))
    }

    /** Çalışırken bir koşul bozuldu. Durum hemen değişir; günlük satırı motor gerçekten durunca yazılır. */
    private suspend fun suspendRun(reason: SuspendReason) {
        val wasActive = phase == Phase.ACTIVE
        showSuspended(reason)
        stopEngine()
        if (wasActive) logSuspend(reason)
    }

    private fun showSuspended(reason: SuspendReason) {
        phase = Phase.SUSPENDED
        _state.value = RelayState.Suspended(reason, facts.batteryPct)
    }

    /** §6.4'te kendi SOS'unun `suspend` nedeni yoktur: relay_off{sos} yazılır, dönüş `resume`dur (D5). */
    private fun logSuspend(reason: SuspendReason) {
        val why = RelaySuspendWhy.of(reason)
        if (why == null) log.relayOff(RelayOffWhy.SOS) else log.suspended(why, facts.batteryPct)
    }

    private suspend fun goOff(why: RelayOffWhy) {
        val wasOn = phase == Phase.ACTIVE || phase == Phase.SUSPENDED || (phase == Phase.STARTING && onLogged)
        val wasRunning = isRunning()
        phase = Phase.OFF
        _state.value = RelayState.Off
        if (wasRunning) stopEngine()
        if (wasOn) log.relayOff(why)
        onLogged = false
        clearError()
        stopWatching()
    }

    /** Motoru EŞZAMANLI durdurur; döndüğünde son olay da sayılmış ve pencere yazılmıştır. */
    private suspend fun stopEngine() {
        startTimeout?.cancel()
        activeJobs.forEach { it.cancel() }
        activeJobs.clear()
        runId = null
        try {
            launcher.stop()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            debug("relay stop failed: ${e.javaClass.simpleName}")
        }
        recorder.flush()
    }

    private fun clearError() {
        retry?.cancel()
        retryAvailable = true
        facts = facts.copy(error = null)
    }

    // --- girdiler ---

    private fun readEnvironment() {
        facts = facts.copy(
            batteryPct = environment.batteryPct(),
            bluetoothOn = environment.bluetoothOn(),
            permissionsGranted = environment.permissionsGranted(),
        )
        if (!facts.bluetoothOn) clearError() // kapanma yayınından önce buradan görüldüyse de aynı kural
    }

    private fun startWatching() {
        if (observer != null) return
        observer = environment.observe(
            onBattery = { send(RelayEvent.Battery(it)) },
            onBluetooth = { send(RelayEvent.Bluetooth(it)) },
        )
        poll = scope.launch {
            while (true) {
                delay(batteryPollMs)
                commands.trySend(Command.Poll)
            }
        }
    }

    private fun stopWatching() {
        observer?.close()
        observer = null
        poll?.cancel()
    }

    private suspend fun readSettings(): RelaySettings = try {
        store.settings.first()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        RelaySettings.DEFAULT
    }

    private suspend fun persistEnabled(enabled: Boolean) {
        try {
            store.setEnabled(enabled)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Başlatma yine de depodaki değere bakar ([tryStart]).
            debug("relay enabled=$enabled not saved: ${e.javaClass.simpleName}")
        }
    }

    private fun active(): RelayState.Active =
        recorder.counters.let { RelayState.Active(it.forwardedCycles, it.duplicates, it.dropped) }

    private fun after(ms: Long, command: Command): Job = scope.launch {
        delay(ms)
        commands.trySend(command)
    }

    private fun isBusy(sos: SosState) = sos is SosState.Countdown || sos is SosState.SosActive

    companion object {
        /** Ölümcül hatadan sonraki tek otomatik deneme (Jira durum tablosu). */
        const val ERROR_RETRY_MS = 60_000L

        /** Bu kadar hatasız çalışınca deneme hakkı yenilenir (kullanıcı kararı Q1, 2026-12-20). */
        const val HEALTHY_MS = 600_000L

        /** Servis bu sürede motoru çalıştırmazsa başlatma reddedilmiş sayılır. */
        const val START_TIMEOUT_MS = 10_000L

        /** Ekrandaki sayaçlar en çok bu sıklıkta yenilenir. */
        const val COUNTER_REFRESH_MS = 1_000L
    }
}
