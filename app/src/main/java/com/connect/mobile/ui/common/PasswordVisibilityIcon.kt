package com.connect.mobile.ui.common

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.connect.mobile.ui.theme.ConnectPalette

/**
 * OSP-98: web giriş formundaki göz ikonu (şifreyi göster/gizle). [visible] true iken çizgili göz gösterilir
 * (şifre açık); false iken açık göz (şifre gizli). Çizim, web'in SVG göz simgesiyle aynı oranlardadır.
 */
@Composable
fun PasswordVisibilityIcon(visible: Boolean, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(24.dp)) {
        val s = size.width / 24f
        val stroke = Stroke(width = 2f * s, cap = StrokeCap.Round)
        val eye = Path().apply {
            moveTo(2f * s, 12f * s)
            cubicTo(5f * s, 6f * s, 19f * s, 6f * s, 22f * s, 12f * s)
            cubicTo(19f * s, 18f * s, 5f * s, 18f * s, 2f * s, 12f * s)
            close()
        }
        drawPath(eye, color = ConnectPalette.Label, style = stroke)
        drawCircle(
            color = ConnectPalette.Label,
            radius = 3f * s,
            center = Offset(12f * s, 12f * s),
            style = stroke,
        )
        if (visible) {
            drawLine(
                color = ConnectPalette.Label,
                start = Offset(3f * s, 3f * s),
                end = Offset(21f * s, 21f * s),
                strokeWidth = 2f * s,
                cap = StrokeCap.Round,
            )
        }
    }
}
