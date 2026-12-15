package com.connect.mobile.relay

import com.connect.mobile.sos.SosState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * OSP-100 (S6-1): bellek içi sahte [RelayController] (FakeSosController deseni). S6-5 ekranları, gerçek
 * denetleyici (S6-4) gelene kadar buna bağlanır; Compose önizlemelerinde de parametresiz kurulabilir.
 *
 * Tarama/yayın başlatmaz, kalıcılık yapmaz, sayaçları hep 0 tutar. Gelen her olayı sırayla [events] listesine
 * kaydeder ve yalnızca Jira v2 S6-1'deki geçişleri uygular:
 * - Enable → Active(0,0,0); Disable / ConsentWithdrawn → Off.
 * - Battery(p): p < 15 → Suspended(BATTERY_LOW, p); null → Suspended(BATTERY_UNKNOWN, null).
 * - Bluetooth(false) → Suspended(BLUETOOTH_OFF, son pil).
 * - Sos(Countdown | SosActive) → Suspended(OWN_SOS, son pil).
 * - Ticket listesine EK: Permissions(false) → Suspended(PERMISSION_MISSING, son pil) (SuspendReason'da var).
 * Diğer olaylar (Battery ≥ 15, Bluetooth(true), Permissions(true), diğer Sos durumları, ModeChanged) durumu
 * değiştirmez, yalnızca kaydedilir. Askıya alma olayları Off'ta etkisizdir: kullanıcı açmadan aktarım başlamaz.
 *
 * UYARI: Askıdan çıkış YALNIZCA Enable veya [setState] iledir; otomatik devam yoktur. Gerçek iş kuralları
 * (K4 kendi SOS önceliği ve sonrası devam, K5/K15/K17 pil histerezisi ve bilinmeyen pil, FR-RL-01 ön koşulları)
 * S6-4'teki gerçek denetleyicidedir; S6-5 iş kuralı testleri bu sahteye değil oraya yazılmalıdır.
 */
class FakeRelayController(initial: RelayState = RelayState.Off) : RelayController {

    private val lock = Any()
    private val _state = MutableStateFlow(initial)
    override val state: StateFlow<RelayState> = _state.asStateFlow()

    private val received = mutableListOf<RelayEvent>()

    /** Şimdiye kadar alınan olaylar, geliş sırasıyla (anlık kopya; çağıran değiştiremez). */
    val events: List<RelayEvent> get() = synchronized(lock) { received.toList() }

    /** En son bildirilen kendi pil yüzdesi; Suspended durumundaki batteryPct alanına yazılır. */
    private var lastBatteryPct: Int? = null

    override fun send(event: RelayEvent) {
        // Tek kilit: farklı iş parçacıklarından gelen olaylar sırayla işlenir ve listeye aynı sırayla yazılır.
        synchronized(lock) {
            received += event
            if (event is RelayEvent.Battery) lastBatteryPct = event.pct
            _state.value = reduce(_state.value, event)
        }
    }

    /** Önizleme/test yardımcısı: durumu doğrudan ayarlar (olay listesine yazılmaz). */
    fun setState(s: RelayState) {
        synchronized(lock) { _state.value = s }
    }

    /** Saf geçiş tablosu (kilit altında çağrılır). Tanımsız geçişte mevcut durum aynen döner. */
    private fun reduce(current: RelayState, event: RelayEvent): RelayState {
        // Off'ta yalnızca Enable etkilidir; askıya alma olayları kapalı aktarımı "açmaz".
        val on = current != RelayState.Off
        return when (event) {
            RelayEvent.Enable -> ACTIVE_ZERO
            RelayEvent.Disable, RelayEvent.ConsentWithdrawn -> RelayState.Off
            is RelayEvent.Battery -> when {
                !on -> current
                event.pct == null -> RelayState.Suspended(SuspendReason.BATTERY_UNKNOWN, null)
                event.pct < SUSPEND_BELOW_PCT -> RelayState.Suspended(SuspendReason.BATTERY_LOW, event.pct)
                else -> current
            }
            is RelayEvent.Bluetooth ->
                if (on && !event.on) RelayState.Suspended(SuspendReason.BLUETOOTH_OFF, lastBatteryPct) else current
            is RelayEvent.Permissions ->
                if (on && !event.granted) RelayState.Suspended(SuspendReason.PERMISSION_MISSING, lastBatteryPct) else current
            is RelayEvent.Sos ->
                if (on && (event.state is SosState.Countdown || event.state is SosState.SosActive)) {
                    RelayState.Suspended(SuspendReason.OWN_SOS, lastBatteryPct)
                } else {
                    current
                }
            is RelayEvent.ModeChanged -> current // Yalnızca kaydedilir; mod kuralı (K3) S6-4'ün işidir.
        }
    }

    private companion object {
        /** Sahte sınıfın tek Active değeri: sayaçlar sıfır. */
        val ACTIVE_ZERO = RelayState.Active(forwardedCycles = 0, duplicates = 0, dropped = 0)

        /** FR-RL-02: %15'in altında askı. SOW'da sabittir, bilerek RelayConfig'e konmadı (§6.3). */
        const val SUSPEND_BELOW_PCT = 15
    }
}
