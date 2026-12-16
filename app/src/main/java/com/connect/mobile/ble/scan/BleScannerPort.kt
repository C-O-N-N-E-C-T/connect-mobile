package com.connect.mobile.ble.scan

/**
 * OSP-89 / OSP-107: Ortak BLE tarayıcı donanım soyutlaması (`android.*` bağımlılığı yoktur).
 * Gerçek cihazda [com.connect.mobile.ble.scan.system.AndroidBleScanner] tarafından
 * uygulanır; JVM testlerinde sahte tarayıcı ile değiştirilir.
 */
interface BleScannerPort {
    fun start(
        onFrame: (companyId: Int, manufacturerData: ByteArray?, rssi: Int) -> Unit,
        onError: (errorCode: Int) -> Unit,
    ): Boolean

    fun stop()
}
