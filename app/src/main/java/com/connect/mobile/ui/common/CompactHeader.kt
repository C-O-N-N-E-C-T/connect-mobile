package com.connect.mobile.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.connect.mobile.R
import com.connect.mobile.ui.mode.VictimPictogram
import com.connect.mobile.ui.theme.ConnectPalette

/**
 * OSP-99: kompakt marka başlığı (Victim ekranı): küçük işaret ve CONNECT yazısı, ortalı, sade.
 */
@Composable
fun CompactBrandHeader(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        BrandMark(diameter = 40.dp)
        Text(
            text = stringResource(R.string.app_name),
            color = ConnectPalette.Primary,
            fontSize = 18.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = 0.2.em,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * OSP-101: rol logosu (Victim ekranı): lacivert daire içinde Victim piktogramı ve "VICTIM" yazısı.
 * Mod kartındaki simgeyle aynı görünüm; CONNECT markasının yerini alır.
 */
@Composable
fun VictimRoleHeader(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier.size(40.dp).background(ConnectPalette.Primary, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            VictimPictogram(color = ConnectPalette.White, size = 24.dp)
        }
    }
}

/**
 * OSP-99: SOS durum etiketi: küçük yuvarlak bir nokta ve metin. Kapalıyken gri, açıkken marka kırmızısı.
 */
@Composable
fun SosStatusChip(text: String, active: Boolean, modifier: Modifier = Modifier) {
    val dot = if (active) ConnectPalette.Alert else ConnectPalette.Footer
    Row(
        modifier = modifier
            .background(ConnectPalette.InputBackground, RoundedCornerShape(50))
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(modifier = Modifier.size(8.dp).background(dot, CircleShape))
        Text(text = text, color = ConnectPalette.Text, fontWeight = FontWeight.SemiBold)
    }
}
