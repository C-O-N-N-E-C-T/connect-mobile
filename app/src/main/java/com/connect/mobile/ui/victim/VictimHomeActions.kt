package com.connect.mobile.ui.victim

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.connect.mobile.R
import com.connect.mobile.experiment.DebugEntry
import com.connect.mobile.ui.theme.ConnectPalette

/**
 * Afetzede ana ekranının ikincil eylemleri: hazırlık listesi ve profil (iki sütun), altında tam genişlikte
 * aktarıcı modu (OSP-104). Birincil eylem (Nöbeti başlat) bunun üstündedir; burada yalnızca yardımcı
 * işlemler bulunur. Bu bileşen yalnızca SOS Off / Standby iken çizilir (VictimSosRoute), dolayısıyla
 * aktarıcı kutusu geri sayım ve aktif SOS'ta görünmez (K4, AC-S6-5.8).
 */
@Composable
fun VictimHomeActions(
    onChecklist: () -> Unit,
    onProfile: () -> Unit,
    onRelay: () -> Unit,
    modifier: Modifier = Modifier,
    debugEntries: List<DebugEntry> = emptyList(),
    onDebugEntry: (index: Int) -> Unit = {},
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            HomeActionTile(
                label = stringResource(R.string.readiness_open_checklist),
                icon = painterResource(R.drawable.ic_checklist),
                onClick = onChecklist,
                modifier = Modifier.weight(1f),
            )
            HomeActionTile(
                label = stringResource(R.string.profile_open),
                icon = painterResource(R.drawable.ic_profile_person),
                onClick = onProfile,
                modifier = Modifier.weight(1f),
            )
        }
        // Üçüncü kutu tam genişlikte: üç dar sütunda Türkçe etiketler ve büyük yazı kırılırdı.
        HomeActionTile(
            label = stringResource(R.string.relay_home_tile),
            description = stringResource(R.string.relay_home_tile_desc),
            icon = painterResource(R.drawable.ic_relay),
            onClick = onRelay,
            modifier = Modifier.fillMaxWidth(),
        )
        // OSP-108 (S6-9 madde 6): yalnızca debug derlemesinde dolu (ExperimentHooks.debugEntries); release'te kutu yok.
        debugEntries.forEachIndexed { index, entry ->
            HomeActionTile(
                label = entry.label(),
                icon = painterResource(R.drawable.ic_settings_gear),
                onClick = { onDebugEntry(index) },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(DEBUG_ENTRY_TAG_PREFIX + index),
            )
        }
    }
}

/** OSP-108: debug kutusunun test etiketi (index ile). */
const val DEBUG_ENTRY_TAG_PREFIX = "victim_debug_entry_"

/**
 * Kompakt eylem kutusu: lacivert daire içinde beyaz simge (VictimRoleHeader ile aynı dil) ve altında
 * 16sp SemiBold etiket, varsa kısa açıklama. Dokunma alanı 96dp yüksekliktedir (48dp kuralının üstünde).
 * Kutu tek bir düğme olarak okunur; simge ayrıca okunmaz.
 */
@Composable
private fun HomeActionTile(
    label: String,
    icon: Painter,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
) {
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = modifier
            .heightIn(min = 96.dp)
            .clip(shape)
            .background(Color.White)
            .border(1.dp, ConnectPalette.ControlBorder, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(ConnectPalette.Primary),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = icon,
                contentDescription = null,
                tint = ConnectPalette.White,
                modifier = Modifier.size(22.dp),
            )
        }
        Text(
            text = label,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = ConnectPalette.Primary,
            textAlign = TextAlign.Center,
        )
        if (description != null) {
            Text(
                text = description,
                fontSize = 14.sp,
                color = ConnectPalette.TextMuted,
                textAlign = TextAlign.Center,
            )
        }
    }
}
