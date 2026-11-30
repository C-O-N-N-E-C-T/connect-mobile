package com.connect.mobile.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.connect.mobile.R
import com.connect.mobile.ui.theme.ConnectPalette

/**
 * NFR-SAFE-03 / AC-29 bildirimi. Web'deki .disclaimer kutusuyla aynı görünüm: sarı zemin, sol turuncu şerit.
 * Metin değişmez (ortak, yasal olarak sabit ifade). [compact] küçük, köşeye yerleşen ve göze çarpan biçimdir:
 * uyarı işareti, kalın yazı ve belirgin turuncu kenarlık.
 */
@Composable
fun SupplementaryDisclaimer(modifier: Modifier = Modifier, compact: Boolean = false) {
    val radius = if (compact) 6.dp else 6.dp
    Box(
        modifier = modifier
            .background(
                if (compact) ConnectPalette.InputBackground.copy(alpha = 0.9f) else ConnectPalette.WarningBackground,
                RoundedCornerShape(radius),
            )
            .then(
                if (compact) Modifier else Modifier.border(1.dp, ConnectPalette.Border, RoundedCornerShape(radius)),
            ),
    ) {
        if (!compact) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .fillMaxHeight()
                    .background(ConnectPalette.WarningBorder, RoundedCornerShape(topStart = radius, bottomStart = radius)),
            )
        }
        if (compact) {
            Text(
                text = stringResource(R.string.supplementary_disclaimer),
                color = ConnectPalette.TextMuted,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Medium,
                lineHeight = 14.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            )
        } else {
            Text(
                text = stringResource(R.string.supplementary_disclaimer),
                color = ConnectPalette.WarningText,
                style = MaterialTheme.typography.bodySmall,
                fontSize = 14.sp,
                lineHeight = 21.sp,
                textAlign = TextAlign.Start,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
            )
        }
    }
}
