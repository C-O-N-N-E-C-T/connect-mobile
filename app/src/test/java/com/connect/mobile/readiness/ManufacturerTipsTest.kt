package com.connect.mobile.readiness

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

/** OSP-86 (#3, §2.1): üretici ipucu seçimi. */
class ManufacturerTipsTest {
    @Test fun samsungInAnyCase() {
        assertEquals(ManufacturerTip.SAMSUNG, ManufacturerTips.forDevice("samsung", "samsung"))
        assertEquals(ManufacturerTip.SAMSUNG, ManufacturerTips.forDevice("Samsung", "Samsung"))
    }

    @Test fun xiaomiFamilyByManufacturerOrBrand() {
        assertEquals(ManufacturerTip.XIAOMI, ManufacturerTips.forDevice("Xiaomi", "Xiaomi"))
        assertEquals(ManufacturerTip.XIAOMI, ManufacturerTips.forDevice("Xiaomi", "Redmi"))
        assertEquals(ManufacturerTip.XIAOMI, ManufacturerTips.forDevice("Xiaomi", "POCO"))
        assertEquals(ManufacturerTip.XIAOMI, ManufacturerTips.forDevice("", "Redmi"))
    }

    @Test fun othersAreGeneric() {
        assertEquals(ManufacturerTip.GENERIC, ManufacturerTips.forDevice("Google", "google"))
        assertEquals(ManufacturerTip.GENERIC, ManufacturerTips.forDevice("", ""))
    }

    @Test fun turkishLocaleDoesNotBreakUppercaseI() {
        val saved = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            // Varsayılan yerel ayarla "XIAOMI".lowercase() "xıaomı" olurdu.
            assertEquals("xiaomi", "XIAOMI".lowercase(Locale.ROOT))
            assertEquals(ManufacturerTip.XIAOMI, ManufacturerTips.forDevice("XIAOMI", "XIAOMI"))
            assertEquals(ManufacturerTip.XIAOMI, ManufacturerTips.forDevice("", "POCO"))
        } finally {
            Locale.setDefault(saved)
        }
    }
}
