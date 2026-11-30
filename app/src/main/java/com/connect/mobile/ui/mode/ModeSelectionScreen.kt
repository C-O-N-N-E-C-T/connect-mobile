package com.connect.mobile.ui.mode

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.connect.mobile.R
import com.connect.mobile.mode.AppMode
import com.connect.mobile.ui.common.CompactBrandHeader
import com.connect.mobile.ui.common.ConnectScreenBackground
import com.connect.mobile.ui.common.SeismographBackground
import com.connect.mobile.ui.common.SupplementaryDisclaimer
import com.connect.mobile.ui.theme.ConnectPalette

/**
 * OSP-84 (#1) / OSP-100: açılıştaki mod seçimi. Her mod, piktogramlı bir kart: Afetzede lacivert, Kurtarıcı
 * marka kırmızısı şeritle ayrılır. Kartlar dokunma alanı olarak en az 96 dp yüksektir (AC-20).
 * TalkBack her kartı "başlık. açıklama" olarak tek öğe okur.
 */
@Composable
fun ModeSelectionScreen(onSelect: (AppMode) -> Unit, modifier: Modifier = Modifier) {
    ConnectScreenBackground(modifier = modifier, showSeismograph = false) {
        // Sismik dalga alt kısımda, hafif tonda; uyarı kutusu dalganın üstünde kalır.
        SeismographBackground(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(220.dp),
            color = ConnectPalette.Text.copy(alpha = 0.35f),
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 32.dp, bottom = 230.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CompactBrandHeader(modifier = Modifier.padding(bottom = 12.dp))
            Text(
                text = stringResource(R.string.mode_title),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() },
            )
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ModeCard(
                    accent = ConnectPalette.Primary,
                    icon = { color -> VictimPictogram(color = color, size = 44.dp) },
                    title = R.string.mode_victim_button,
                    description = R.string.mode_victim_description,
                    onClick = { onSelect(AppMode.VICTIM) },
                )
                ModeCard(
                    accent = ConnectPalette.Alert,
                    icon = { color -> RescuerPictogram(color = color, size = 44.dp) },
                    title = R.string.mode_rescuer_button,
                    description = R.string.mode_rescuer_description,
                    onClick = { onSelect(AppMode.RESCUER) },
                )
            }
            // Uyarı yalnızca bu ana ekranda, küçük ve sağ alt köşede.
            SupplementaryDisclaimer(
                compact = true,
                modifier = Modifier.align(Alignment.CenterHorizontally).widthIn(max = 300.dp).padding(top = 20.dp),
            )
        }
    }
}

@Composable
private fun ModeCard(
    accent: Color,
    icon: @Composable (Color) -> Unit,
    @StringRes title: Int,
    @StringRes description: Int,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    val label = stringResource(R.string.mode_button_a11y, stringResource(title), stringResource(description))
    Column(
        modifier = Modifier
            .widthIn(max = 420.dp)
            .fillMaxWidth()
            .heightIn(min = 96.dp)
            .shadow(elevation = 8.dp, shape = shape, ambientColor = accent.copy(alpha = 0.15f), spotColor = accent.copy(alpha = 0.25f))
            .clip(shape)
            .background(ConnectPalette.Surface)
            .border(1.dp, ConnectPalette.Divider, shape)
            .drawBehind { drawRect(accent, size = Size(size.width, 4.dp.toPx())) }
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = label }
            .padding(start = 24.dp, end = 24.dp, top = 28.dp, bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier.size(76.dp).background(accent, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            icon(Color.White)
        }
        Text(
            text = stringResource(title),
            color = ConnectPalette.Primary,
            fontSize = 20.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = 0.12.em,
            textAlign = TextAlign.Center,
        )
        Text(
            text = stringResource(description),
            style = MaterialTheme.typography.bodyMedium,
            color = ConnectPalette.TextMuted,
            textAlign = TextAlign.Center,
        )
    }
}
