package com.connect.mobile.readiness.system

import android.bluetooth.BluetoothAdapter
import com.connect.mobile.readiness.RadioState

/**
 * OSP-88 (K5): `BluetoothAdapter.STATE_*` → [RadioState] eşlemesinin tek kopyası. Hem hazırlık okuması
 * ([AndroidReadinessProbe]) hem SOS yayıncısının `ACTION_STATE_CHANGED` alıcısı bunu kullanır.
 * Sabitler derleme zamanında gömülür; bu yüzden işlev JVM'de test edilebilir.
 */
internal fun radioStateOf(adapterState: Int): RadioState = when (adapterState) {
    BluetoothAdapter.STATE_ON -> RadioState.ON
    BluetoothAdapter.STATE_OFF -> RadioState.OFF
    BluetoothAdapter.STATE_TURNING_ON -> RadioState.TURNING_ON
    BluetoothAdapter.STATE_TURNING_OFF -> RadioState.TURNING_OFF
    else -> RadioState.UNKNOWN
}
