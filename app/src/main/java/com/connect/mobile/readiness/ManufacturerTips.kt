package com.connect.mobile.readiness

import java.util.Locale

/** OSP-86 (#3): üreticiye özel pil ipucu türü (metinler `strings_readiness.xml`'de). */
enum class ManufacturerTip { SAMSUNG, XIAOMI, GENERIC }

/**
 * OSP-86 (#3, tasarım §2.1): `Build.MANUFACTURER` / `Build.BRAND`'a göre ipucu seçimi. Karşılaştırma
 * `Locale.ROOT` ile yapılır (Türkçe yerel ayarda "XIAOMI" → "xıaomı" hatasına karşı). Metinler kesin
 * menü yolu iddia etmez; üreticiye özel gizli ayar sayfalarına derin bağlantı verilmez.
 */
object ManufacturerTips {
    private val XIAOMI_NAMES = setOf("xiaomi", "redmi", "poco")

    fun forDevice(manufacturer: String, brand: String): ManufacturerTip {
        val names = setOf(manufacturer.trim().lowercase(Locale.ROOT), brand.trim().lowercase(Locale.ROOT))
        return when {
            "samsung" in names -> ManufacturerTip.SAMSUNG
            names.any { it in XIAOMI_NAMES } -> ManufacturerTip.XIAOMI
            else -> ManufacturerTip.GENERIC
        }
    }
}
