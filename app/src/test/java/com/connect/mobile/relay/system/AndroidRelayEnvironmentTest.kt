package com.connect.mobile.relay.system

import com.connect.mobile.readiness.RadioState
import org.junit.Assert.assertEquals
import org.junit.Test

/** OSP-103: Android değerlerinin saf eşlemeleri. */
class AndroidRelayEnvironmentTest {
    @Test fun batteryPercent() {
        assertEquals(15, batteryPercentOf(15, 100))
        assertEquals(19, batteryPercentOf(39, 200)) // aşağı yuvarlanır: %19,5 giriş eşiğini geçmez
        assertEquals(100, batteryPercentOf(101, 100))
        assertEquals(null, batteryPercentOf(-1, 100))
        assertEquals(null, batteryPercentOf(50, 0))
        assertEquals(null, batteryPercentOf(-1, -1))
    }

    @Test fun onlyOnAndUnknownCountAsOn() {
        assertEquals(setOf(RadioState.ON, RadioState.UNKNOWN), RadioState.entries.filter(::relayBluetoothOn).toSet())
    }
}
