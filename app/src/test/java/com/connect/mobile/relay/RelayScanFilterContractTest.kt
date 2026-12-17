package com.connect.mobile.relay

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * OSP-102 (S6-3, T-3.5 iv, AC-S6-3.3): aktarıcının kullandığı ortak tarayıcı donanım ScanFilter'ı (0xFFFF + "CN"
 * maskesi) ile tarar ve modu kurucudan alır. BleScannerPort süzgeç/mod taşımadığı için (Q6 (a)) bu sözleşme
 * Ömer'in dosyası OKUNARAK denetlenir; dosya değiştirilmez.
 */
class RelayScanFilterContractTest {
    private val source = File("src/main/java/com/connect/mobile/ble/scan/system/AndroidBleScanner.kt")

    /** Boşluk ve satır sonları atılmış kaynak (biçimlendirme değişse de test aynı kalsın). */
    private fun compact(): String {
        assertTrue("kaynak bulunamadı: ${source.absolutePath}", source.isFile)
        return source.readText().replace(Regex("""\s+"""), "")
    }

    @Test fun scannerUsesTheManufacturerDataHardwareFilter() {
        val code = compact()
        assertTrue(
            Regex("""setManufacturerData\(SosProtocol\.COMPANY_ID,SosProtocol\.magic\(\),SosProtocol\.magicMask\(\),?\)""")
                .containsMatchIn(code),
        )
        assertTrue(code.contains("startScan(listOf(filter),settings,callback)"))
        // Süzgeçsiz tarama (startScan(callback)) yok.
        assertFalse(Regex("""startScan\([A-Za-z_]+\)""").containsMatchIn(code))
    }

    @Test fun scanModeComesFromTheConstructor() {
        val code = compact()
        assertTrue(code.contains("privatevalscanMode:Int="))
        assertTrue(code.contains(".setScanMode(scanMode)"))
    }
}
