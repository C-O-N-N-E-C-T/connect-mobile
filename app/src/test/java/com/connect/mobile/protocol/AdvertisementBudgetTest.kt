package com.connect.mobile.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * OSP-84 (#1, AC-18): tek paketin 31 baytlık legacy BLE reklamına sığdığının kanıtı.
 * Yayın biçimi: Flags AD (3) + Manufacturer AD başlığı (uzunluk, 0xFF, şirket kimliği: 4) + "CN" + 18 = 27.
 */
class AdvertisementBudgetTest {
    @Test fun totalFitsIntoLegacyAdvertisement() {
        assertEquals(27, SosProtocol.TOTAL_ADV_BYTES)
        assertTrue(SosProtocol.TOTAL_ADV_BYTES <= SosProtocol.LEGACY_ADV_MAX_BYTES)
        assertEquals(4, SosProtocol.LEGACY_ADV_MAX_BYTES - SosProtocol.TOTAL_ADV_BYTES)
    }

    @Test fun manufacturerDataIsTwentyBytes() {
        assertEquals(SosProtocol.MANUFACTURER_DATA_SIZE, SosCodec.encodeManufacturerData(minimalPacket()).size)
        assertEquals(20, SosProtocol.MANUFACTURER_DATA_SIZE)
    }

    @Test fun rawAdvertisementParsesAndDecodes() {
        // Android'in yayınlayacağı ham reklamı elle kur: 02 01 06 | 17 FF FF FF | CN + 18 bayt.
        val md = SosCodec.encodeManufacturerData(minimalPacket())
        val adv = byteArrayOf(0x02, 0x01, 0x06, (1 + 2 + md.size).toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()) + md
        assertEquals(SosProtocol.TOTAL_ADV_BYTES, adv.size)
        assertEquals("02010617FFFFFF", adv.copyOfRange(0, 7).toHex())

        // AD yapılarını uzunluk-tip-değer olarak ayrıştır (ScanRecord'un yaptığı gibi).
        var i = 0
        var companyId = -1
        var data: ByteArray? = null
        while (i < adv.size) {
            val len = adv[i].toInt() and 0xFF
            val type = adv[i + 1].toInt() and 0xFF
            if (type == 0xFF) {
                // Şirket kimliği AD içinde little-endian'dır (Bluetooth SIG kuralı).
                companyId = (adv[i + 2].toInt() and 0xFF) or ((adv[i + 3].toInt() and 0xFF) shl 8)
                data = adv.copyOfRange(i + 4, i + 1 + len)
            }
            i += 1 + len
        }
        assertEquals(adv.size, i)
        assertEquals(minimalPacket(), SosCodec.decode(companyId, data).okPacket())
    }
}
