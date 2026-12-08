package com.connect.mobile.ui.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.connect.mobile.ui.theme.ConnectPalette

/*
 * connect-android-ui skill "Butonlar" kuralı: köşe 12dp, yükseklik en az 52dp, etiket labelLarge (16sp SemiBold).
 * Tüm ekranlar bu bileşenleri kullanır; böylece şekil ve boşluklar tek yerden ayarlanır.
 */

private val ButtonShape = RoundedCornerShape(12.dp)
private val ButtonMinHeight = 52.dp
private val ButtonPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)

/** Birincil eylem: dolu lacivert (afetzede modu rengi), beyaz yazı. */
@Composable
fun ConnectPrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Button(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().heightIn(min = ButtonMinHeight),
        shape = ButtonShape,
        colors = ButtonDefaults.buttonColors(containerColor = ConnectPalette.Primary, contentColor = ConnectPalette.White),
        contentPadding = ButtonPadding,
    ) {
        Text(text = text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}

/**
 * İkincil eylem: beyaz zemin, ince ayırıcı çerçeve. [color] yalnızca yıkıcı eylemde (ör. sil) Danger olur;
 * yıkıcı eylem dolu kırmızı yapılmaz (skill: en fazla bir dolu kırmızı buton).
 */
@Composable
fun ConnectSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = ConnectPalette.Primary,
    enabled: Boolean = true,
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().heightIn(min = ButtonMinHeight),
        enabled = enabled,
        shape = ButtonShape,
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = Color.White,
            contentColor = color,
            disabledContainerColor = Color.White,
            disabledContentColor = ConnectPalette.TextMuted,
        ),
        border = BorderStroke(1.dp, if (enabled) ConnectPalette.ControlBorder else ConnectPalette.Divider),
        contentPadding = ButtonPadding,
    ) {
        Text(text = text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}

/**
 * Yalnızca simgeli ikincil düğme (48dp kare, 12dp köşe). [contentDescription] ekran okuyucuya verilen
 * eylem adıdır; simge kendisi okunmaz. Tekrarlayan metin düğmeleri yerine kullanılır (ör. "Ayarları aç").
 */
@Composable
fun ConnectIconButton(
    icon: Painter,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(48.dp)
            .clip(ButtonShape)
            .background(Color.White)
            .border(1.dp, ConnectPalette.ControlBorder, ButtonShape)
            .semantics { this.contentDescription = contentDescription }
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = icon,
            contentDescription = null,
            tint = ConnectPalette.Primary,
            modifier = Modifier.size(24.dp),
        )
    }
}
