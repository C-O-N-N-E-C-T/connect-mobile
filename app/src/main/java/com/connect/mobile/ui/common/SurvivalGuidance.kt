package com.connect.mobile.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.connect.mobile.R
import com.connect.mobile.ui.theme.ConnectPalette

/**
 * OSP-91 (FR-V-03): Çök-Kapan-Tutun deprem rehberi. Story bunu hem kurulumda (hazırlık kontrol listesi) hem
 * ayarlarda (profil ekranı) istiyor; iki ekran aynı bileşeni ve aynı metinleri kullanır.
 */
@Composable
fun SurvivalGuidancePanel(modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(ConnectPalette.InputBackground)
            .border(1.dp, ConnectPalette.Divider, shape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.profile_survival_title),
            style = MaterialTheme.typography.titleMedium,
            color = ConnectPalette.Primary,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.semantics { heading() },
        )
        SafetyStep(stringResource(R.string.profile_survival_drop), stringResource(R.string.profile_survival_drop_desc))
        SafetyStep(stringResource(R.string.profile_survival_cover), stringResource(R.string.profile_survival_cover_desc))
        SafetyStep(stringResource(R.string.profile_survival_hold), stringResource(R.string.profile_survival_hold_desc))
    }
}

/** Deprem adımı: kısa anahtar kelime (kalın) ve yanında tek cümlelik açıklama. */
@Composable
private fun SafetyStep(keyword: String, description: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = keyword,
            fontSize = 16.sp,
            fontWeight = FontWeight.ExtraBold,
            color = ConnectPalette.Primary,
            modifier = Modifier.widthIn(min = 80.dp),
        )
        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = ConnectPalette.Text,
            modifier = Modifier.weight(1f),
        )
    }
}
