package com.connect.mobile.ui.common

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.connect.mobile.R
import com.connect.mobile.ui.theme.ConnectPalette

/**
 * OSP-98: giriş ekranıyla aynı ekran zemini: açık gradyan, sismik iz ve ortalanmış içerik alanı.
 */
@Composable
fun ConnectScreenBackground(
    modifier: Modifier = Modifier,
    showSeismograph: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(ConnectPalette.BackgroundTop, ConnectPalette.BackgroundBottom))),
    ) {
        CellGrid(modifier = Modifier.fillMaxSize())
        if (showSeismograph) SeismographBackground(modifier = Modifier.fillMaxSize())
        content()
    }
}

/**
 * OSP-104: web giriş ekranındaki hafif kareli zemin (.login-screen::before). Çizgiler okunabilir olacak
 * kadar belirgin; aralık 40 dp.
 */
@Composable
fun CellGrid(modifier: Modifier = Modifier, cell: Dp = 40.dp, color: Color = ConnectPalette.Primary.copy(alpha = 0.06f)) {
    Canvas(modifier = modifier) {
        val step = cell.toPx()
        val stroke = 1.dp.toPx()
        var x = 0f
        while (x <= size.width) {
            drawLine(color, start = Offset(x, 0f), end = Offset(x, size.height), strokeWidth = stroke)
            x += step
        }
        var y = 0f
        while (y <= size.height) {
            drawLine(color, start = Offset(0f, y), end = Offset(size.width, y), strokeWidth = stroke)
            y += step
        }
    }
}

/**
 * OSP-98: giriş kartının aynısı: beyaz, yuvarlak köşeli, gölgeli, üstte marka kırmızısı şerit.
 * İçerik kartın içinde ortalanır (yazılar boşlukta asılı kalmaz).
 */
@Composable
fun ConnectCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = modifier
            .widthIn(max = 420.dp)
            .fillMaxWidth()
            .shadow(elevation = 12.dp, shape = shape)
            .clip(shape)
            .background(ConnectPalette.Surface)
            .drawBehind { drawRect(ConnectPalette.Alert, size = Size(size.width, 4.dp.toPx())) }
            .border(1.dp, ConnectPalette.Text.copy(alpha = 0.08f), shape)
            .padding(start = 28.dp, end = 28.dp, top = 32.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        content = content,
    )
}

/** Tüm ekranı ortalayan kaydırılabilir sütun (küçük ekranlarda taşmayı önler). */
@Composable
fun CenteredScrollColumn(
    modifier: Modifier = Modifier,
    verticalArrangement: Arrangement.Vertical = Arrangement.Center,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 32.dp),
        verticalArrangement = verticalArrangement,
        horizontalAlignment = Alignment.CenterHorizontally,
        content = content,
    )
}

/**
 * OSP-98: "Mod değiştir" düğmesi. Beyaz-gri geçişli zemin, ince kenarlık, lacivert koyu yazı.
 * Pasifken soluklaşır ve dokunmayı kabul etmez.
 */
@Composable
fun ChangeModeButton(enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .shadow(elevation = if (enabled) 6.dp else 0.dp, shape = shape, ambientColor = ConnectPalette.Primary.copy(alpha = 0.12f), spotColor = ConnectPalette.Primary.copy(alpha = 0.18f))
            .clip(shape)
            .background(Color.White)
            .border(1.dp, ConnectPalette.Divider, shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .alpha(if (enabled) 1f else 0.45f),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(R.string.mode_change),
            color = ConnectPalette.Primary,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
        )
    }
}
