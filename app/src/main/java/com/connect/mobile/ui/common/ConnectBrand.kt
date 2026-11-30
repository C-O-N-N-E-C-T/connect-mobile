package com.connect.mobile.ui.common

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.em
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.connect.mobile.R
import com.connect.mobile.ui.theme.ConnectPalette

/**
 * OSP-94 (web ile hizalama): CONNECT işareti — kırmızı daire içinde beyaz sismik dalga.
 * Web'deki BrandMark (connect-web/src/components/BrandMark.tsx) ile aynı geometri.
 */
@Composable
fun BrandMark(diameter: Dp = 52.dp, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(diameter)) {
        val s = this.size.width / 64f
        drawCircle(color = ConnectPalette.Alert, radius = 30f * s, center = Offset(32f * s, 32f * s))
        val wave = Path().apply {
            moveTo(8f * s, 34f * s)
            lineTo(18f * s, 34f * s)
            lineTo(23f * s, 22f * s)
            lineTo(29f * s, 46f * s)
            lineTo(35f * s, 16f * s)
            lineTo(41f * s, 38f * s)
            lineTo(46f * s, 34f * s)
            lineTo(56f * s, 34f * s)
        }
        drawPath(
            path = wave,
            color = ConnectPalette.White,
            style = Stroke(width = 3.2f * s, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

/** Login kartının başlığı: işaret, sistem adı (kırmızı, büyük harf) ve CONNECT (lacivert, geniş harf aralıklı). */
@Composable
fun ConnectHeader(
    modifier: Modifier = Modifier,
    mark: @Composable () -> Unit = { BrandMark(diameter = 52.dp, modifier = Modifier.padding(bottom = 4.dp)) },
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(bottom = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        mark()
        // Büyük harf metin kaynakta tutulur: Türkçe "İ" harfi için Kotlin'in uppercase() çevirisine güvenilmez.
        Text(
            text = stringResource(R.string.login_system_label),
            color = ConnectPalette.Alert,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            lineHeight = 15.sp,
            letterSpacing = 0.04.em,
            textAlign = TextAlign.Center,
        )
        Text(
            text = stringResource(R.string.app_name),
            color = ConnectPalette.Primary,
            fontSize = 21.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = 0.2.em,
            textAlign = TextAlign.Center,
        )
        HorizontalDivider(
            modifier = Modifier.padding(top = 12.dp),
            color = ConnectPalette.Divider,
        )
    }
}

/** Hata mesajı kutusu (web: .banner-error). */
@Composable
fun ErrorBanner(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(ConnectPalette.DangerBackground, RoundedCornerShape(6.dp))
            .border(1.dp, ConnectPalette.DangerBorder, RoundedCornerShape(6.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(text = text, color = ConnectPalette.Danger, style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * Login arka planındaki sismik iz (web: SeismographBackground). Web'deki ile aynı deterministik dalga:
 * genlik sağa doğru artar. Renk düşük opaklıkta çizilir, arka planda kalır.
 */
@Composable
fun SeismographBackground(modifier: Modifier = Modifier, color: Color = ConnectPalette.Text.copy(alpha = 0.55f)) {
    val path = remember { seismographPath() }
    Canvas(modifier = modifier.fillMaxWidth()) {
        val sx = size.width / 1000f
        val sy = size.height / 600f
        // Yatay ve dikey ölçek ayrı uygulanır (web'de preserveAspectRatio="none").
        withTransform({ scale(sx, sy, pivot = Offset.Zero) }) {
            drawPath(path, color = color, style = Stroke(width = 3.4f))
        }
    }
}

private fun seismographPath(): Path {
    val steps = 260
    val path = Path()
    for (i in 0..steps) {
        val t = i / steps.toFloat()
        val x = t * 1000f
        val amplitude = 12f + 170f * t * t
        val noise = kotlin.math.sin(i * 1.7) * kotlin.math.cos(i * 0.37) +
            0.6 * kotlin.math.sin(i * 4.1 + 1) + 0.3 * kotlin.math.sin(i * 9.3)
        val y = 330f - amplitude * noise.toFloat() * 0.5f
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    return path
}
