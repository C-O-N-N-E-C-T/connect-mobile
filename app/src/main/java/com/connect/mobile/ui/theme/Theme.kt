package com.connect.mobile.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/**
 * CONNECT teması. Web ile aynı açık ve yüksek kontrastlı görünüm kullanılır; sistem koyu modu bu
 * ekranların görünümünü değiştirmez (web'de koyu tema yok, afet anında okunabilirlik için tek tema).
 */
@Composable
fun ConnectTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = ConnectPalette.Primary,
            onPrimary = ConnectPalette.White,
            secondary = ConnectPalette.Accent,
            onSecondary = ConnectPalette.White,
            error = ConnectPalette.Alert,
            onError = ConnectPalette.White,
            errorContainer = ConnectPalette.DangerBackground,
            onErrorContainer = ConnectPalette.Danger,
            background = ConnectPalette.Background,
            onBackground = ConnectPalette.Text,
            surface = ConnectPalette.Surface,
            onSurface = ConnectPalette.Text,
            surfaceVariant = ConnectPalette.InputBackground,
            onSurfaceVariant = ConnectPalette.TextMuted,
            outline = ConnectPalette.Border,
            outlineVariant = ConnectPalette.Divider,
        ),
        typography = ConnectTypography,
        content = content,
    )
}

/**
 * Web'deki yazı düzeni: sistem yazı tipi (Android'de Roboto), başlıklar kalın, marka adı geniş harfli.
 */
private val ConnectTypography = Typography(
    headlineMedium = TextStyle(fontWeight = FontWeight.Bold, fontSize = 24.sp, lineHeight = 30.sp),
    // Sayfa başlıkları: web'deki "CONNECT" marka yazısıyla aynı (kalın, geniş harf aralıklı, lacivert).
    headlineSmall = TextStyle(
        fontWeight = FontWeight.ExtraBold,
        fontSize = 20.sp,
        lineHeight = 27.sp,
        letterSpacing = 0.02.em,
        color = ConnectPalette.Primary,
        textAlign = TextAlign.Center,
    ),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontSize = 15.sp, lineHeight = 22.sp),
    bodySmall = TextStyle(fontSize = 14.sp, lineHeight = 21.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, letterSpacing = 0.2.sp),
)
