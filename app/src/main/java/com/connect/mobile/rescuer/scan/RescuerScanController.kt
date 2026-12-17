package com.connect.mobile.rescuer.scan

import com.connect.mobile.ble.scan.BleScannerPort
import com.connect.mobile.ble.scan.ScanRestartPolicy
import com.connect.mobile.ble.scan.ScanStartThrottle
import com.connect.mobile.util.AppLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/**
 * OSP-89: Ön plan servisini başlatıp durduran port (`android.*` import'u yok).
 */
interface RescuerScanHost {
    fun startService(): Boolean
    fun stopService()
}

/**
 * OSP-89: Kurtarıcı BLE tarama yaşam döngüsü yöneticisi.
 *
 * - Başlatma öncesi sürüm bazlı [RescuerScanGate] kontrolü yapar.
 * - Android'in 30 sn'de 5 başlatma kısıtına ([ScanStartThrottle]) ve 30 dk düşük güç
 *   kısıtına karşı 20 dk'lık periyodik yenilemeye ([ScanRestartPolicy]) uyar.
 * - Gelen ham çerçeveleri sınırlı kanal üzerinden [ScanPacketProcessor]'a taşır; ana/binder
 *   iş parçacığını bloklamaz.
 * - Oturum durumunu ([sessionActive], ör. `sessionStore.grant != null`) UI yaşam döngüsünden
 *   bağımsız olarak doğrudan izler; ekran kapalıyken yetki iptal edilirse (`403 DEVICE_REVOKED` /
 *   `ACCOUNT_DISABLED`) veya çıkış yapılırsa taramayı ve ön plan servisini anında durdurur.
 * - Tamamı saf Kotlin'dir; JVM birim testlerinde sahte host/probe/scanner ile test edilebilir.
 */
class RescuerScanController(
    private val probe: RescuerScanProbe,
    private val host: RescuerScanHost,
    private val scanner: BleScannerPort,
    private val processor: ScanPacketProcessor,
    private val throttle: ScanStartThrottle = ScanStartThrottle(),
    private val restartPolicy: ScanRestartPolicy = ScanRestartPolicy(),
    private val elapsedClockMs: () -> Long,
    private val logger: AppLogger = AppLogger.NONE,
    private val workerDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val sessionActive: Flow<Boolean> = flowOf(true),
) {
    private val _state = MutableStateFlow<RescuerScanState>(RescuerScanState.Idle)
    val state: StateFlow<RescuerScanState> = _state.asStateFlow()

    private val stateLock = Any()
    private val loopWake = Channel<Unit>(capacity = Channel.CONFLATED)

    @Volatile
    private var desiredActive: Boolean = false

    @Volatile
    private var activeJob: Job? = null

    @Volatile
    private var acceptedCount: Int = 0

    @Volatile
    private var rejectedCount: Int = 0

    @Volatile
    private var suppressedCount: Int = 0

    fun isDesiredActive(): Boolean = desiredActive

    fun startScanning(): RescuerScanGateResult {
        val gate = RescuerScanGate.check(probe.snapshot(), ScanGatePurpose.USER_START)
        if (gate is RescuerScanGateResult.Blocked) {
            _state.value = RescuerScanState.Error(gate.reason)
            return gate
        }

        synchronized(stateLock) {
            acceptedCount = 0
            rejectedCount = 0
            suppressedCount = 0
        }
        desiredActive = true
        if (!host.startService()) {
            desiredActive = false
            _state.value = RescuerScanState.Error(RescuerScanError.SCAN_START_FAILED)
            return RescuerScanGateResult.Blocked(RescuerScanError.SCAN_START_FAILED)
        }
        return RescuerScanGateResult.Allowed
    }

    fun stopScanning() {
        desiredActive = false
        activeJob?.cancel()
        activeJob = null
        scanner.stop()
        host.stopService()
        synchronized(stateLock) {
            acceptedCount = 0
            rejectedCount = 0
            suppressedCount = 0
        }
        _state.value = RescuerScanState.Idle
    }

    fun onServiceBlocked(reason: RescuerScanError) {
        desiredActive = false
        activeJob?.cancel()
        activeJob = null
        scanner.stop()
        _state.value = RescuerScanState.Error(reason)
    }

    fun onServiceStarted(serviceScope: CoroutineScope) {
        if (!desiredActive || activeJob?.isActive == true) return

        val frames = Channel<RawFrame>(
            capacity = FRAME_CHANNEL_CAPACITY,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )

        activeJob = serviceScope.launch {
            val safeSessionActive = sessionActive.catch { e ->
                if (e is CancellationException) throw e
                logger.debug("OSP-89 session state unreadable; fail-closed stop: ${e.javaClass.simpleName}")
                emit(false)
            }
            if (!safeSessionActive.first()) {
                logger.debug("OSP-89 rescuer session inactive at service start; stopping scan")
                stopScanning()
                return@launch
            }

            val sessionGuardJob = launch {
                safeSessionActive
                    .distinctUntilChanged()
                    .collect { active ->
                        if (!active) {
                            logger.debug("OSP-89 rescuer session revoked or cleared; stopping scan")
                            stopScanning()
                        }
                    }
            }

            val consumerJob = launch(workerDispatcher) {
                for (frame in frames) {
                    try {
                        when (processor.process(frame.companyId, frame.manufacturerData, frame.rssi)) {
                            is ScanFrameResult.AcceptedFirstSight,
                            is ScanFrameResult.AcceptedRssiSample,
                            -> incrementCounter(accepted = 1)
                            is ScanFrameResult.Rejected -> incrementCounter(rejected = 1)
                            is ScanFrameResult.SuppressedDuplicate -> incrementCounter(suppressed = 1)
                            // OSP-108 (S6-9): deney süzgeci; sayacı debug ekranındadır, kurtarıcı sayaçlarına girmez.
                            is ScanFrameResult.FilteredHop -> Unit
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logger.debug("OSP-89 frame processing error: ${e.javaClass.simpleName}")
                    }
                }
            }

            try {
                runScanLoop(frames)
            } finally {
                scanner.stop()
                frames.close()
                consumerJob.cancel()
                sessionGuardJob.cancel()
            }
        }
    }

    fun onBluetoothStateChanged(enabled: Boolean) {
        if (!enabled) {
            scanner.stop()
            if (desiredActive) {
                _state.value = RescuerScanState.Error(RescuerScanError.BLUETOOTH_OFF)
            }
        }
        loopWake.trySend(Unit)
    }

    fun onServiceDestroyed() {
        desiredActive = false
        activeJob?.cancel()
        activeJob = null
        scanner.stop()
        synchronized(stateLock) {
            if (_state.value is RescuerScanState.Scanning) {
                _state.value = RescuerScanState.Idle
            }
        }
    }

    private suspend fun runScanLoop(frames: Channel<RawFrame>) {
        var consecutiveFailures = 0

        while (desiredActive && currentCoroutineContext().isActive) {
            val gate = RescuerScanGate.check(probe.snapshot(), ScanGatePurpose.USER_START)
            if (gate is RescuerScanGateResult.Blocked) {
                scanner.stop()
                when (gate.reason) {
                    RescuerScanError.BLUETOOTH_OFF,
                    RescuerScanError.LOCATION_OFF,
                    -> {
                        _state.value = RescuerScanState.Error(gate.reason)
                        drainWakeSignals()
                        withTimeoutOrNull(BLOCKED_POLL_INTERVAL_MS) { loopWake.receive() }
                        continue
                    }

                    RescuerScanError.PERMISSION_MISSING,
                    RescuerScanError.SCANNER_UNAVAILABLE,
                    RescuerScanError.SCAN_START_FAILED,
                    -> {
                        desiredActive = false
                        _state.value = RescuerScanState.Error(gate.reason)
                        host.stopService()
                        return
                    }
                }
            }

            val nowElapsed = elapsedClockMs()
            if (!throttle.tryAcquire(nowElapsed)) {
                val waitMs = throttle.nextAllowedDelayMs(nowElapsed)
                drainWakeSignals()
                if (waitMs > 0L) {
                    withTimeoutOrNull(waitMs) { loopWake.receive() }
                }
                continue
            }

            drainWakeSignals()
            val cycleFailed = AtomicBoolean(false)
            val started = scanner.start(
                onFrame = { companyId, data, rssi ->
                    frames.trySend(RawFrame(companyId, data, rssi))
                },
                onError = { _ ->
                    cycleFailed.set(true)
                    loopWake.trySend(Unit)
                },
            )

            if (!started) {
                scanner.stop()
                consecutiveFailures++
                _state.value = RescuerScanState.Error(RescuerScanError.SCAN_START_FAILED)
                val retryMs = restartPolicy.nextFailureRetryDelayMs(
                    consecutiveFailures = consecutiveFailures,
                    throttleDelayMs = throttle.nextAllowedDelayMs(elapsedClockMs()),
                )
                withTimeoutOrNull(retryMs) { loopWake.receive() }
                continue
            }

            consecutiveFailures = 0
            publishScanningState()

            val periodicDelay = restartPolicy.nextPeriodicDelayMs(0L)
            withTimeoutOrNull(periodicDelay) { loopWake.receive() }
            scanner.stop()

            if (cycleFailed.get() && desiredActive) {
                consecutiveFailures++
                _state.value = RescuerScanState.Error(RescuerScanError.SCAN_START_FAILED)
                val retryMs = restartPolicy.nextFailureRetryDelayMs(
                    consecutiveFailures = consecutiveFailures,
                    throttleDelayMs = throttle.nextAllowedDelayMs(elapsedClockMs()),
                )
                withTimeoutOrNull(retryMs) { loopWake.receive() }
            }
        }
    }

    private fun incrementCounter(accepted: Int = 0, rejected: Int = 0, suppressed: Int = 0) {
        synchronized(stateLock) {
            acceptedCount += accepted
            rejectedCount += rejected
            suppressedCount += suppressed
            if (_state.value is RescuerScanState.Scanning) {
                _state.value = RescuerScanState.Scanning(
                    acceptedCount = acceptedCount,
                    rejectedCount = rejectedCount,
                    suppressedCount = suppressedCount,
                )
            }
        }
    }

    private fun publishScanningState() {
        synchronized(stateLock) {
            _state.value = RescuerScanState.Scanning(
                acceptedCount = acceptedCount,
                rejectedCount = rejectedCount,
                suppressedCount = suppressedCount,
            )
        }
    }

    private fun drainWakeSignals() {
        while (loopWake.tryReceive().isSuccess) {
            // Önceki döngüden kalan uyanma sinyallerini temizle.
        }
    }

    private data class RawFrame(
        val companyId: Int,
        val manufacturerData: ByteArray?,
        val rssi: Int,
    )

    private companion object {
        const val FRAME_CHANNEL_CAPACITY = 256
        const val BLOCKED_POLL_INTERVAL_MS = 10_000L
    }
}
