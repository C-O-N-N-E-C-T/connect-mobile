package com.connect.mobile.experiment

import com.connect.mobile.readiness.RadioState
import com.connect.mobile.sos.SosState
import com.connect.mobile.sos.broadcast.BluetoothStateSource
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge

/** OSP-103 (OSP-108 düzeltmesi): çalışan sentetik üretecin süresi dolmadan durma nedeni. */
enum class SyntheticAbort {
    /** Arka arkaya [SyntheticSchedule.MAX_CONSECUTIVE_FAILURES] setData başarısız. */
    SET_DATA_FAILED,
    BLUETOOTH_OFF,

    /** Telefonun kendi SOS'u geri sayıma geçti ya da başladı (S6-9 madde 7: tek yayıncı kullanıcısı). */
    SOS_STARTED,

    /** Aynı telefonda aktarıcı motoru çalışmaya başladı. */
    RELAY_STARTED,
}

/** Başlangıçtaki [SyntheticStartGate] ile aynı kurallar, çalışma sürerken. */
fun syntheticAbortSignals(sos: Flow<SosState>, relayRunning: Flow<Boolean>, radio: Flow<RadioState>): Flow<SyntheticAbort> =
    merge(
        sos.mapNotNull { state ->
            SyntheticAbort.SOS_STARTED.takeIf { state is SosState.Countdown || state is SosState.SosActive }
        },
        relayRunning.mapNotNull { running -> SyntheticAbort.RELAY_STARTED.takeIf { running } },
        radio.mapNotNull { state ->
            SyntheticAbort.BLUETOOTH_OFF.takeIf {
                state == RadioState.OFF || state == RadioState.TURNING_OFF || state == RadioState.NO_ADAPTER
            }
        },
    )

/** Önce alıcı kaydedilir, sonra güncel durum okunur: arada kapanan Bluetooth kaçmaz. */
fun BluetoothStateSource.states(): Flow<RadioState> = callbackFlow {
    val receiver = observe { trySend(it) }
    trySend(current())
    awaitClose { receiver.close() }
}
