package com.connect.mobile.rescuer.scan

/**
 * OSP-89: BLE tarayıcı donanım soyutlaması (`android.*` bağımlılığı yoktur).
 * Gerçek cihazda [com.connect.mobile.rescuer.scan.system.AndroidBleScanner] tarafından
 * uygulanır; JVM testlerinde sahte tarayıcı ile değiştirilir.
 */
interface BleScannerPort {
    fun start(
        onFrame: (companyId: Int, manufacturerData: ByteArray?, rssi: Int) -> Unit,
        onError: (errorCode: Int) -> Unit,
    ): Boolean

    fun stop()
}
