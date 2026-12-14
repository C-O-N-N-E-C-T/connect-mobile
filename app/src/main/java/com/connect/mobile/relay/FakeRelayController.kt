package com.connect.mobile.relay

import com.connect.mobile.mode.AppMode
import com.connect.mobile.sos.SosState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * OSP-100 (S6-1): bellek içi sahte [RelayController] (FakeSosController deseni). S6-5 ekranları, gerçek
 * denetleyici (S6-4) gelene kadar buna bağlanır; Compose önizlemelerinde de parametresiz kurulabilir.
 *
 * Bu sınıf tarama/yayın başlatmaz, kalıcılık yapmaz ve sayaçları hep 0 tutar; yalnızca durum geçişlerini taklit
 * eder ve gelen olayları sırayla [events] listesine kaydeder (testler "hangi olay gönderildi" diye bakar).
 *
 * Geçişler (story S6-1):
 * - Enable → Active(0,0,0); Disable / ConsentWithdrawn → Off.
 * - Battery(p): p < 15 → Suspended(BATTERY_LOW, p); null → Suspended(BATTERY_UNKNOWN, null).
 * - Bluetooth(false) → Suspended(BLUETOOTH_OFF); Permissions(false) → Suspended(PERMISSION_MISSING).
 * - Sos(Countdown | SosActive) → Suspended(OWN_SOS).
 * Ek olarak (önizlemede gerçekçi akış için): ModeChanged(RESCUER) → Off (K3); askı nedeni ortadan kalkınca
 * (pil ≥ %20 [K5], Bluetooth açık, izin verildi, kendi SOS'u bitti) → Active(0,0,0). Askıya alma olayları
 * yalnızca aktarım açıkken (Starting/Active/Suspended) etkilidir; Off'ta kullanıcı açmadan hiçbir şey başlamaz.
 * Sahte sınıf aynı anda birden çok askı koşulunu izlemez (gerçek kural S6-4'ün işidir).
 *
 * UYARI: Bu sınıf yalnızca TEK bir askı nedeni tutar ve gerçek iş kurallarını TEMSİL ETMEZ: K4 (kendi SOS'unun
 * önceliği ve bittiğinde koşullu devam), K5/K15/K17 (pil histerezisi, %20 giriş eşiği, bilinmeyen pilde
 * başlamama) ve FR-RL-01 (aktarımı başlatma ön koşulları) burada yalnızca kaba taklittir. S6-5 ekran ve görünüm
 * testlerinde kullanılabilir; ancak iş kuralı testleri bu sahteye değil, gerçek denetleyiciye (S6-4) yazılmalıdır.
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

    /** Saf geçiş tablosu (kilit altında çağrılır). Geçersiz geçişte mevcut durum aynen döner. */
    private fun reduce(current: RelayState, event: RelayEvent): RelayState {
        val on = current != RelayState.Off
        return when (event) {
            RelayEvent.Enable -> ACTIVE_ZERO
            RelayEvent.Disable, RelayEvent.ConsentWithdrawn -> RelayState.Off
            is RelayEvent.ModeChanged -> if (event.mode == AppMode.RESCUER) RelayState.Off else current
            is RelayEvent.Battery -> when {
                !on -> current
                event.pct == null -> RelayState.Suspended(SuspendReason.BATTERY_UNKNOWN, null)
                event.pct < SUSPEND_BELOW_PCT -> RelayState.Suspended(SuspendReason.BATTERY_LOW, event.pct)
                event.pct >= RESUME_AT_PCT && current.isSuspendedBy(BATTERY_REASONS) -> ACTIVE_ZERO
                else -> current // %15–%19 arası: histerezis, durum değişmez (K5).
            }
            is RelayEvent.Bluetooth -> when {
                !on -> current
                !event.on -> RelayState.Suspended(SuspendReason.BLUETOOTH_OFF, lastBatteryPct)
                current.isSuspendedBy(setOf(SuspendReason.BLUETOOTH_OFF)) -> ACTIVE_ZERO
                else -> current
            }
            is RelayEvent.Permissions -> when {
                !on -> current
                !event.granted -> RelayState.Suspended(SuspendReason.PERMISSION_MISSING, lastBatteryPct)
                current.isSuspendedBy(setOf(SuspendReason.PERMISSION_MISSING)) -> ACTIVE_ZERO
                else -> current
            }
            is RelayEvent.Sos -> when {
                !on -> current
                event.state is SosState.Countdown || event.state is SosState.SosActive ->
                    RelayState.Suspended(SuspendReason.OWN_SOS, lastBatteryPct)
                current.isSuspendedBy(setOf(SuspendReason.OWN_SOS)) -> ACTIVE_ZERO
                else -> current
            }
        }
    }

    private fun RelayState.isSuspendedBy(reasons: Set<SuspendReason>): Boolean =
        this is RelayState.Suspended && reason in reasons

    private companion object {
        /** Sahte sınıfın tek Active değeri: sayaçlar sıfır. */
        val ACTIVE_ZERO = RelayState.Active(forwardedCycles = 0, duplicates = 0, dropped = 0)

        /** FR-RL-02: %15'in altında askı. SOW'da sabittir, bilerek RelayConfig'e konmadı (§6.3). */
        const val SUSPEND_BELOW_PCT = 15

        /** K5/K15: askıdan dönüş eşiği %20 (giriş eşiğiyle aynı, histerezis). */
        const val RESUME_AT_PCT = 20

        val BATTERY_REASONS = setOf(SuspendReason.BATTERY_LOW, SuspendReason.BATTERY_UNKNOWN)
    }
}
