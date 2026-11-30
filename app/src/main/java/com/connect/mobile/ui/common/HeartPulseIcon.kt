package com.connect.mobile.ui.common

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.connect.mobile.ui.theme.ConnectPalette

/**
 * OSP-107: "İyi misiniz?" ekranının kalp logosu. Kırmızı kalp ve içinden geçen beyaz nabız çizgisi.
 * Kendi vektör çizimimizdir (64 birimlik tuval, marka kırmızısı).
 */
@Composable
fun HeartPulseIcon(modifier: Modifier = Modifier, size: Dp = 88.dp) {
    Canvas(modifier = modifier.size(size)) {
        val s = this.size.width / 64f
        val heart = Path().apply {
            moveTo(32f * s, 56f * s)
            cubicTo(10f * s, 40f * s, 4f * s, 28f * s, 8f * s, 18f * s)
            cubicTo(12f * s, 8f * s, 26f * s, 6f * s, 32f * s, 18f * s)
            cubicTo(38f * s, 6f * s, 52f * s, 8f * s, 56f * s, 18f * s)
            cubicTo(60f * s, 28f * s, 54f * s, 40f * s, 32f * s, 56f * s)
            close()
        }
        drawPath(heart, color = ConnectPalette.Alert)
        val pulse = Path().apply {
            moveTo(12f * s, 32f * s)
            lineTo(22f * s, 32f * s)
            lineTo(26f * s, 24f * s)
            lineTo(31f * s, 40f * s)
            lineTo(35f * s, 26f * s)
            lineTo(39f * s, 32f * s)
            lineTo(52f * s, 32f * s)
        }
        drawPath(
            pulse,
            color = ConnectPalette.White,
            style = Stroke(width = 3.4f * s, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}
