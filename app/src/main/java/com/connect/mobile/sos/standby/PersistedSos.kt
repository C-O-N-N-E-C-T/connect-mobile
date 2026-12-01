package com.connect.mobile.sos.standby

import com.connect.mobile.sos.SosDefaults
import com.connect.mobile.sos.SosState
import com.connect.mobile.sos.TriggerSource

/**
 * OSP-87 (#4): DataStore'daki kalıcı kayıt (tasarım §3.7, D4). Sağlık verisi yoktur; sessionId zaten
 * açık yayınlanır. `advertisingError` kalıcı tutulmaz.
 *
 * @param countdownBootCount geri sayım bitişinin ait olduğu açılış sayacı (D5, D6).
 * @param countdownDurationMs D17 ayarı; null → [SosDefaults.COUNTDOWN_DEFAULT_MS]. Denetleyici bunu
 *   yazmaz (null verir); depo null'da kayıtlı ayarı olduğu gibi bırakır.
 * @param batteryExemptBaseline D13: nöbet başlarken pil optimizasyonu muafiyeti var mıydı.
 */
data class PersistedSos(
    val schemaVersion: Int,
    val kind: Kind,
    val standbyEnabled: Boolean,
    val countdownSource: TriggerSource?,
    val countdownDeadlineElapsedMs: Long?,
    val countdownBootCount: Int?,
    val sessionId: Long?,
    val seq: Int?,
    val startedAtEpochMs: Long?,
    val countdownDurationMs: Long?,
    val batteryExemptBaseline: Boolean?,
) {
    enum class Kind { OFF, STANDBY, COUNTDOWN, SOS_ACTIVE }

    companion object {
        const val SCHEMA_VERSION = 1

        /** Makine durumundan kayıt (countdownDurationMs yazılmaz: null). */
        fun of(machine: SosMachine, bootCount: Int, batteryExemptBaseline: Boolean?): PersistedSos {
            val s = machine.state
            return PersistedSos(
                schemaVersion = SCHEMA_VERSION,
                kind = when (s) {
                    SosState.Off -> Kind.OFF
                    SosState.Standby -> Kind.STANDBY
                    is SosState.Countdown -> Kind.COUNTDOWN
                    is SosState.SosActive -> Kind.SOS_ACTIVE
                },
                standbyEnabled = machine.standbyEnabled,
                countdownSource = (s as? SosState.Countdown)?.source,
                countdownDeadlineElapsedMs = (s as? SosState.Countdown)?.deadlineElapsedMs,
                // Bellekteki geri sayım her zaman bu açılışa aittir.
                countdownBootCount = if (s is SosState.Countdown) bootCount else null,
                sessionId = (s as? SosState.SosActive)?.sessionId,
                seq = (s as? SosState.SosActive)?.seq,
                startedAtEpochMs = (s as? SosState.SosActive)?.startedAtEpochMs,
                countdownDurationMs = null,
                batteryExemptBaseline = batteryExemptBaseline,
            )
        }
    }
}

/** D17: geri sayım ayarı 30–60 sn'ye kısılır; yoksa varsayılan 45 sn. */
fun clampCountdownMs(ms: Long?): Long =
    (ms ?: SosDefaults.COUNTDOWN_DEFAULT_MS).coerceIn(SosDefaults.COUNTDOWN_MIN_MS, SosDefaults.COUNTDOWN_MAX_MS)
