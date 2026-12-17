package com.connect.mobile.relay.system

import android.bluetooth.le.ScanSettings
import com.connect.mobile.relay.RelayScanMode

/**
 * OSP-102 (S6-3): saf [RelayScanMode] → Android `ScanSettings.SCAN_MODE_*` eşlemesi. Aktarıcı kendi
 * AndroidBleScanner örneğini bu modla kurar (D2); kurtarıcının örneği ve modu etkilenmez.
 */
internal fun RelayScanMode.toAndroidScanMode(): Int = when (this) {
    RelayScanMode.LOW_POWER -> ScanSettings.SCAN_MODE_LOW_POWER
    RelayScanMode.BALANCED -> ScanSettings.SCAN_MODE_BALANCED
    RelayScanMode.LOW_LATENCY -> ScanSettings.SCAN_MODE_LOW_LATENCY
}
