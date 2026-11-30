package com.connect.mobile.ui.common

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.connect.mobile.ui.theme.ConnectPalette

/**
 * OSP-103: deprem uyarı işareti. Kırmızı üçgen çerçeve, içinde çatlak bir ev ve titreşim çizgileri.
 * Kendi vektör çizimimizdir (64 birimlik tuval).
 */
@Composable
fun EarthquakeWarningIcon(modifier: Modifier = Modifier, size: Dp = 96.dp) {
    Canvas(modifier = modifier.size(size)) {
        val s = this.size.width / 64f
        // Kırmızı üçgen çerçeve (yuvarlak köşeli).
        val triangle = Path().apply {
            moveTo(32f * s, 6f * s)
            lineTo(60f * s, 56f * s)
            lineTo(4f * s, 56f * s)
            close()
        }
        drawPath(
            path = triangle,
            color = ConnectPalette.Alert,
            style = Stroke(width = 4f * s, join = StrokeJoin.Round),
        )
        // Çatlak ev silüeti.
        val house = Path().apply {
            moveTo(32f * s, 20f * s)
            lineTo(44f * s, 30f * s)
            lineTo(44f * s, 46f * s)
            lineTo(20f * s, 46f * s)
            lineTo(20f * s, 30f * s)
            close()
        }
        drawPath(house, color = ConnectPalette.Text)
        // Ev üzerindeki çatlak (beyaz zigzag).
        val crack = Path().apply {
            moveTo(31f * s, 46f * s)
            lineTo(34f * s, 39f * s)
            lineTo(30f * s, 35f * s)
            lineTo(35f * s, 29f * s)
        }
        drawPath(
            crack,
            color = ConnectPalette.White,
            style = Stroke(width = 2f * s, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        // Titreşim çizgileri.
        for (x in listOf(13f, 51f)) {
            drawLine(
                color = ConnectPalette.Alert,
                start = Offset(x * s, 36f * s),
                end = Offset(x * s, 42f * s),
                strokeWidth = 2f * s,
                cap = StrokeCap.Round,
            )
        }
    }
}
