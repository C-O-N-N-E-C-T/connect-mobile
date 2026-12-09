package com.connect.mobile.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * CONNECT renk paleti. Web dashboard'un (connect-web/src/styles.css) değerleriyle birebir aynıdır;
 * web değişirse burası da birlikte güncellenmelidir.
 */
object ConnectPalette {
    /** Başlıklar ve birincil yüzeyler (lacivert). */
    val Primary = Color(0xFF1E3A5F)
    val PrimaryHover = Color(0xFF163050)

    /** Vurgu ve odak rengi. */
    val Accent = Color(0xFF2563EB)

    /** Marka kırmızısı: logo, ana eylem düğmeleri, uyarı şeridi. */
    val Alert = Color(0xFFB42328)
    val AlertHover = Color(0xFF91191D)

    val Text = Color(0xFF1F2937)
    val TextMuted = Color(0xFF4B5563)
    val Label = Color(0xFF334155)
    val Footer = Color(0xFF64748B)

    val Background = Color(0xFFEEF2F6)
    val BackgroundTop = Color(0xFFF7F9FB)
    val BackgroundBottom = Color(0xFFE9EEF4)
    val Surface = Color(0xFFFFFFFF)
    val InputBackground = Color(0xFFF8FAFC)
    val Border = Color(0xFFCBD5E1)
    val Divider = Color(0xFFE2E8F0)

    /**
     * Kontrol sınırları (düğme, kutu, artı/eksi, seçim kutusu) için. WCAG 1.4.11 gereği beyaza karşı en az
     * 3:1; Divider bunu karşılamaz (yaklaşık 1,2:1). Değer Footer ile aynıdır (yaklaşık 4,7:1).
     */
    val ControlBorder = Color(0xFF64748B)

    /** Bilgilendirme (disclaimer) kutusu. */
    val WarningBackground = Color(0xFFFFFBEB)
    val WarningBorder = Color(0xFFD97706)
    val WarningText = Color(0xFF78350F)

    /** Hata kutusu. */
    val DangerBackground = Color(0xFFFEF2F2)
    val DangerBorder = Color(0xFFFCA5A5)
    val Danger = Color(0xFFB91C1C)

    val White = Color(0xFFFFFFFF)
}
