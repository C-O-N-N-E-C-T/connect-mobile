package com.connect.mobile.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.unit.dp
import com.connect.mobile.ui.theme.ConnectPalette

/**
 * OSP-97: alttan açılan pencere çerçevesi. Üst köşeleri yuvarlak, ince kenarlıklı ve hafif gölgeli bir kart;
 * arkasında kalan ekran üstte küçük bir boşlukla görünür (iOS sheet görünümü).
 */
@Composable
fun ModalSheet(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(top = 28.dp)
            .shadow(elevation = 12.dp, shape = shape)
            .clip(shape)
            .background(ConnectPalette.Surface)
            .border(1.dp, ConnectPalette.Border, shape),
    ) {
        content()
    }
}
