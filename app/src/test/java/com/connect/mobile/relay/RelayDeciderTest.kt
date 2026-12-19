package com.connect.mobile.relay

import org.junit.Assert.assertEquals
import org.junit.Test

/** OSP-103 (S6-4): koşul kuralı; pil histerezisi ve neden önceliği. */
class RelayDeciderTest {
    private val ok = RelayFacts(batteryPct = 50, bluetoothOn = true, permissionsGranted = true)

    @Test fun batteryHysteresis() {
        val cases = listOf(
            // pil, çalışmıyorken, çalışırken
            Triple(null, SuspendReason.BATTERY_UNKNOWN, SuspendReason.BATTERY_UNKNOWN),
            Triple(101, SuspendReason.BATTERY_UNKNOWN, SuspendReason.BATTERY_UNKNOWN),
            Triple(0, SuspendReason.BATTERY_LOW, SuspendReason.BATTERY_LOW),
            Triple(14, SuspendReason.BATTERY_LOW, SuspendReason.BATTERY_LOW),
            Triple(15, SuspendReason.BATTERY_LOW, null),
            Triple(19, SuspendReason.BATTERY_LOW, null),
            Triple(20, null, null),
            Triple(100, null, null),
        )
        cases.forEach { (pct, idle, running) ->
            assertEquals("$pct idle", idle, RelayDecider.block(ok.copy(batteryPct = pct), running = false))
            assertEquals("$pct running", running, RelayDecider.block(ok.copy(batteryPct = pct), running = true))
        }
    }

    @Test fun reasonPriority() {
        var f = RelayFacts(batteryPct = 5, ownSos = true, error = SuspendReason.SCANNER_ERROR)
        assertEquals(SuspendReason.OWN_SOS, RelayDecider.block(f, false))
        f = f.copy(ownSos = false)
        assertEquals(SuspendReason.PERMISSION_MISSING, RelayDecider.block(f, false))
        f = f.copy(permissionsGranted = true)
        assertEquals(SuspendReason.BLUETOOTH_OFF, RelayDecider.block(f, false))
        f = f.copy(bluetoothOn = true)
        assertEquals(SuspendReason.BATTERY_LOW, RelayDecider.block(f, false))
        f = f.copy(batteryPct = 50)
        assertEquals(SuspendReason.SCANNER_ERROR, RelayDecider.block(f, false))
        assertEquals(null, RelayDecider.block(f.copy(error = null), false))
    }
}
