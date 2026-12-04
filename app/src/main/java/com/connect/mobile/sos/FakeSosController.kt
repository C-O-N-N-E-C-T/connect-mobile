package com.connect.mobile.sos

import com.connect.mobile.auth.grant.MonotonicClock
import com.connect.mobile.protocol.SosProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.security.SecureRandom
import java.util.Random

/**
 * OSP-84 (#1): bellek içi sahte [SosController]. Cansu (#6, #7) gerçek servis gelmeden ekranları buna
 * bağlar; durum makinesi kuralları gerçek servisin uyacağı sözleşmeyle aynıdır.
 *
 * TODO(#4): Eren'in nöbetçi ön plan servisi bunun yerini alacak (DataStore'da kalıcı sessionId/seq ve
 * başlangıç zamanı, WakeLock ile geri sayım, START_STICKY). Bu sınıf kalıcılık yapmaz, BLE yayını
 * başlatmaz; süreç ölünce durum Off'a döner.
 *
 * @param scope geri sayım zamanlayıcısının çalıştığı kapsam (uygulamada appScope).
 * @param monotonicClock geri sayım bitişi elapsedRealtime cinsinden hesaplanır (saat değişse de kaymaz).
 * @param wallClock SOS başlangıç zamanı (epoch ms) için duvar saati.
 * @param countdownMs geri sayım süresi; varsayılan 45 sn.
 * @param random sessionId üreteci; varsayılan SecureRandom (NFR-SEC-01), testte sabit tohum verilebilir.
 */
class FakeSosController(
    private val scope: CoroutineScope,
    private val monotonicClock: MonotonicClock,
    private val wallClock: () -> Long,
    private val countdownMs: Long = SosDefaults.COUNTDOWN_DEFAULT_MS,
    private val random: Random = SecureRandom(),
) : SosController {

    private val lock = Any()
    private val _state = MutableStateFlow<SosState>(SosState.Off)
    override val state: StateFlow<SosState> = _state.asStateFlow()

    /** SOS durdurulunca Standby'a mı Off'a mı dönüleceğini belirler (nöbetçi önceden açık mıydı). */
    private var standbyEnabled = false

    /** Çalışan geri sayım zamanlayıcısı; aynı anda en fazla bir tane. */
    private var countdownJob: Job? = null

    override fun send(event: SosEvent) {
        // Tüm geçişler tek kilit altında: farklı iş parçacıklarından gelen olaylar sırayla işlenir.
        synchronized(lock) { _state.value = reduce(_state.value, event) }
    }

    /**
     * Önizleme/test yardımcısı: durumu doğrudan ayarlar. Countdown verilirse zamanlayıcı o bitişe göre
     * kurulur; Standby veya Countdown, nöbetçiyi açık sayar.
     */
    fun forceState(state: SosState) {
        synchronized(lock) {
            cancelCountdown()
            standbyEnabled = state is SosState.Standby || state is SosState.Countdown
            if (state is SosState.Countdown) {
                startCountdownTimer(state, state.deadlineElapsedMs - monotonicClock.elapsedRealtimeMillis())
            }
            _state.value = state
        }
    }

    /** Saf geçiş tablosu (kilit altında çağrılır). Geçersiz geçişte mevcut durum aynen döner. */
    private fun reduce(current: SosState, event: SosEvent): SosState = when (event) {
        SosEvent.StartStandby -> {
            standbyEnabled = true
            if (current is SosState.Off) SosState.Standby else current
        }
        SosEvent.StopStandby -> {
            standbyEnabled = false
            when (current) {
                SosState.Standby -> SosState.Off
                is SosState.Countdown -> {
                    cancelCountdown()
                    SosState.Off
                }
                else -> current // SosActive: yayın sürer; durdurulunca Off'a döner.
            }
        }
        is SosEvent.Trigger -> if (current is SosState.Standby) {
            // Yalnızca Standby'da: tekrarlanan tetikleyici çalışan sayacı sıfırlamaz (kart #4).
            val countdown = SosState.Countdown(event.source, monotonicClock.elapsedRealtimeMillis() + countdownMs)
            startCountdownTimer(countdown, countdownMs)
            countdown
        } else {
            current
        }
        SosEvent.ImOk -> if (current is SosState.Countdown) {
            cancelCountdown()
            SosState.Standby
        } else {
            current
        }
        SosEvent.NeedHelp, SosEvent.CountdownExpired -> if (current is SosState.Countdown) activate() else current
        SosEvent.ManualSos -> if (current is SosState.SosActive) current else activate()
        SosEvent.StopSos -> if (current is SosState.SosActive) {
            if (standbyEnabled) SosState.Standby else SosState.Off
        } else {
            current
        }
        SosEvent.ProfileChanged, SosEvent.Heartbeat -> if (current is SosState.SosActive) nextSeq(current) else current
        SosEvent.AdvertisingStarted ->
            if (current is SosState.SosActive) current.copy(advertisingError = null) else current
        is SosEvent.AdvertisingFailed ->
            if (current is SosState.SosActive) current.copy(advertisingError = event.error) else current
    }

    /** Yeni SOS oturumu: sıfırdan farklı rastgele sessionId, seq 0, başlangıç zamanı şimdi. */
    private fun activate(): SosState.SosActive {
        cancelCountdown()
        return SosState.SosActive(sessionId = newSessionId(), seq = INITIAL_SEQ, startedAtEpochMs = wallClock())
    }

    /** K2: seq + 1; 65535'e ulaşmış oturumda yeni sessionId üretilir ve seq baştan başlar. */
    private fun nextSeq(current: SosState.SosActive): SosState.SosActive =
        if (current.seq >= SosProtocol.UINT16_MAX) {
            current.copy(sessionId = newSessionId(), seq = INITIAL_SEQ)
        } else {
            current.copy(seq = current.seq + 1)
        }

    private fun newSessionId(): Long {
        var id: Long
        do {
            id = random.nextInt().toLong() and SosProtocol.UINT32_MAX
        } while (id == 0L)
        return id
    }

    private fun startCountdownTimer(countdown: SosState.Countdown, delayMs: Long) {
        cancelCountdown()
        countdownJob = scope.launch {
            delay(delayMs.coerceAtLeast(0L))
            // Yalnızca hâlâ aynı geri sayımdaysak süre dolmuş sayılır (arada ImOk/yeni sayaç gelmiş olabilir).
            synchronized(lock) {
                if (_state.value == countdown) _state.value = reduce(countdown, SosEvent.CountdownExpired)
            }
        }
    }

    private fun cancelCountdown() {
        countdownJob?.cancel()
        countdownJob = null
    }

    private companion object {
        /** Yeni oturumun ilk seqNum değeri. */
        const val INITIAL_SEQ = 0
    }
}
