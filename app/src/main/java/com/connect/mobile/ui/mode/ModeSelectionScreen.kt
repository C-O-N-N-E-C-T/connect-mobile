package com.connect.mobile.ui.mode

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.dp
import com.connect.mobile.R
import com.connect.mobile.mode.AppMode
import com.connect.mobile.ui.common.SupplementaryDisclaimer

/**
 * OSP-84 (#1): açılıştaki mod seçimi. İki büyük düğme (AC-20: en az 48 dp, stres altında kolay dokunma;
 * burada 96 dp) ve her biri için başlık + açıklamayı birlikte okuyan TalkBack etiketi. Afetzede düğmesi
 * öncedir ve dolgulu: girişsiz acil kullanım en kısa yoldan erişilebilir olmalı.
 */
@Composable
fun ModeSelectionScreen(onSelect: (AppMode) -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = stringResource(R.string.mode_title),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.semantics { heading() },
        )
        ModeButton(
            primary = true,
            title = R.string.mode_victim_button,
            description = R.string.mode_victim_description,
            onClick = { onSelect(AppMode.VICTIM) },
        )
        ModeButton(
            primary = false,
            title = R.string.mode_rescuer_button,
            description = R.string.mode_rescuer_description,
            onClick = { onSelect(AppMode.RESCUER) },
        )
        SupplementaryDisclaimer(modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun ModeButton(
    primary: Boolean,
    @StringRes title: Int,
    @StringRes description: Int,
    onClick: () -> Unit,
) {
    val label = stringResource(R.string.mode_button_a11y, stringResource(title), stringResource(description))
    // Düğme içeriği tek bir TalkBack öğesi olarak "başlık. açıklama" şeklinde okunur. clearAndSetSemantics
    // düğmenin kendi tıklama eylemini de sildiği için onClick burada yeniden tanımlanır; aksi halde
    // TalkBack ile çift dokunuş düğmeyi etkinleştiremezdi.
    val modifier = Modifier
        .fillMaxWidth()
        .heightIn(min = MODE_BUTTON_MIN_HEIGHT)
        .clearAndSetSemantics {
            contentDescription = label
            role = Role.Button
            onClick {
                onClick()
                true
            }
        }
    val content: @Composable () -> Unit = {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(description), style = MaterialTheme.typography.bodyMedium)
        }
    }
    val padding = ButtonDefaults.ContentPadding
    if (primary) {
        Button(onClick = onClick, modifier = modifier, contentPadding = padding) { content() }
    } else {
        OutlinedButton(onClick = onClick, modifier = modifier, contentPadding = padding) { content() }
    }
}

/** Mod düğmelerinin asgari yüksekliği (AC-20'nin 48 dp alt sınırının iki katı). */
private val MODE_BUTTON_MIN_HEIGHT = 96.dp
