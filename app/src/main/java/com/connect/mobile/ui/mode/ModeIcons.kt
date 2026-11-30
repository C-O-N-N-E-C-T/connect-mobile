package com.connect.mobile.ui.mode

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * OSP-100: mod kartlarının piktogramları. Kendi vektör çizimlerimizdir (64 birimlik tuval, dolgulu siluet).
 * Afetzede: masanın altında çömelmiş kişi. Kurtarıcı: sedye taşıyan iki kurtarıcı.
 */
@Composable
fun VictimPictogram(color: Color, modifier: Modifier = Modifier, size: Dp = 40.dp) {
    Canvas(modifier = modifier.size(size)) {
        val s = this.size.width / 64f
        // Masa üstü ve bacakları.
        drawRoundRect(
            color = color,
            topLeft = Offset(6f * s, 10f * s),
            size = Size(52f * s, 8f * s),
            cornerRadius = CornerRadius(2f * s),
        )
        drawRect(color, topLeft = Offset(9f * s, 18f * s), size = Size(5f * s, 30f * s))
        drawRect(color, topLeft = Offset(50f * s, 18f * s), size = Size(5f * s, 30f * s))
        // Çömelmiş kişi: baş ve gövde.
        drawCircle(color, radius = 6f * s, center = Offset(30f * s, 34f * s))
        drawRoundRect(
            color = color,
            topLeft = Offset(20f * s, 42f * s),
            size = Size(24f * s, 14f * s),
            cornerRadius = CornerRadius(6f * s),
        )
    }
}

@Composable
fun RescuerPictogram(color: Color, modifier: Modifier = Modifier, size: Dp = 40.dp) {
    Canvas(modifier = modifier.size(size)) {
        val s = this.size.width / 64f
        // İki kurtarıcı: baş ve gövde.
        drawCircle(color, radius = 5f * s, center = Offset(16f * s, 12f * s))
        drawRoundRect(
            color = color,
            topLeft = Offset(10f * s, 19f * s),
            size = Size(12f * s, 22f * s),
            cornerRadius = CornerRadius(5f * s),
        )
        drawCircle(color, radius = 5f * s, center = Offset(48f * s, 12f * s))
        drawRoundRect(
            color = color,
            topLeft = Offset(42f * s, 19f * s),
            size = Size(12f * s, 22f * s),
            cornerRadius = CornerRadius(5f * s),
        )
        // Sedye ve üstündeki kişi.
        drawRoundRect(
            color = color,
            topLeft = Offset(14f * s, 44f * s),
            size = Size(36f * s, 4f * s),
            cornerRadius = CornerRadius(2f * s),
        )
        drawRoundRect(
            color = color,
            topLeft = Offset(20f * s, 34f * s),
            size = Size(24f * s, 7f * s),
            cornerRadius = CornerRadius(3.5f * s),
        )
    }
}
