package com.connect.mobile.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.connect.mobile.ui.theme.ConnectPalette

/**
 * Yatay kaydırmalı sayfaların göstergesi: aktif sayfa büyük lacivert nokta, diğerleri küçük açık gri nokta.
 * Ekran okuyucu [description] değerini (ör. "Sayfa 1 / 3") tek öğe olarak okur.
 */
@Composable
fun PageDots(current: Int, count: Int, description: String, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.semantics(mergeDescendants = true) { contentDescription = description },
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(count) { index ->
            Box(
                modifier = Modifier
                    .padding(horizontal = 4.dp)
                    .size(if (index == current) 10.dp else 8.dp)
                    .clip(CircleShape)
                    .background(if (index == current) ConnectPalette.Primary else ConnectPalette.Divider),
            )
        }
    }
}
