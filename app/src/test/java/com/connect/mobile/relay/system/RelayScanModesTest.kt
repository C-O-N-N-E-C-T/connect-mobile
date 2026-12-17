package com.connect.mobile.relay.system

import android.bluetooth.le.ScanSettings
import com.connect.mobile.relay.RelayConfig
import com.connect.mobile.relay.RelayScanMode
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * OSP-102 (S6-3, T-3.5 iii): aktarıcı tarama modu eşlemesi. ScanSettings sabitleri derleme zamanında gömülür,
 * bu yüzden JVM testinde android.jar çağrılmaz (BleStatusMappingTest emsali).
 */
class RelayScanModesTest {
    @Test fun everyModeMapsToTheMatchingAndroidConstant() {
        assertEquals(ScanSettings.SCAN_MODE_LOW_POWER, RelayScanMode.LOW_POWER.toAndroidScanMode())
        assertEquals(ScanSettings.SCAN_MODE_BALANCED, RelayScanMode.BALANCED.toAndroidScanMode())
        assertEquals(ScanSettings.SCAN_MODE_LOW_LATENCY, RelayScanMode.LOW_LATENCY.toAndroidScanMode())
        assertEquals(listOf(0, 1, 2), RelayScanMode.entries.map { it.toAndroidScanMode() })
    }

    @Test fun defaultConfigScansBalanced() {
        assertEquals(ScanSettings.SCAN_MODE_BALANCED, RelayConfig.DEFAULT.scanMode.toAndroidScanMode())
    }
}
