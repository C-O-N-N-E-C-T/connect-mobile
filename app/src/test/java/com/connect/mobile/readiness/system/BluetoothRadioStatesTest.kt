package com.connect.mobile.readiness.system

import android.bluetooth.BluetoothAdapter
import com.connect.mobile.readiness.RadioState
import org.junit.Assert.assertEquals
import org.junit.Test

/** OSP-88 (K5): ortak STATE_* eşlemesi (hazırlık okuması ve SOS yayıncısının alıcısı aynı işlevi kullanır). */
class BluetoothRadioStatesTest {
    @Test fun fourAdapterStatesMapToRadioState() {
        assertEquals(RadioState.ON, radioStateOf(BluetoothAdapter.STATE_ON))
        assertEquals(RadioState.OFF, radioStateOf(BluetoothAdapter.STATE_OFF))
        assertEquals(RadioState.TURNING_ON, radioStateOf(BluetoothAdapter.STATE_TURNING_ON))
        assertEquals(RadioState.TURNING_OFF, radioStateOf(BluetoothAdapter.STATE_TURNING_OFF))
    }

    @Test fun androidConstantValuesAreTheDocumentedOnes() {
        assertEquals(12, BluetoothAdapter.STATE_ON)
        assertEquals(10, BluetoothAdapter.STATE_OFF)
        assertEquals(11, BluetoothAdapter.STATE_TURNING_ON)
        assertEquals(13, BluetoothAdapter.STATE_TURNING_OFF)
    }

    @Test fun unknownValueMapsToUnknown() {
        assertEquals(RadioState.UNKNOWN, radioStateOf(-1))
        assertEquals(RadioState.UNKNOWN, radioStateOf(0))
        assertEquals(RadioState.UNKNOWN, radioStateOf(99))
    }
}
