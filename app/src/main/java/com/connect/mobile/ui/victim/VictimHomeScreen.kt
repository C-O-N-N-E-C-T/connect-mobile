package com.connect.mobile.ui.victim

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.connect.mobile.R
import com.connect.mobile.sos.SosState
import com.connect.mobile.sos.TriggerSource
import com.connect.mobile.ui.common.SupplementaryDisclaimer

/**
 * OSP-84 (#1): Afetzede modunun yer tutucu ana ekranı. Yalnızca SosController durumunu gösterir.
 *
 * TODO(#6, #3, #7): Cansu ve Eren profil, hazırlık listesi ve SOS ekranlarını bu dala bağlayacak.
 * Mod değiştirme yalnızca SOS durumu Off iken mümkündür; aksi halde düğme pasiftir ve neden açıklanır
 * (aktif bir SOS ya da nöbet yanlışlıkla mod değişikliğiyle gizlenmesin).
 */
@Composable
fun VictimHomeScreen(
    sosState: SosState,
    onChangeMode: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val canChangeMode = sosState is SosState.Off
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = stringResource(R.string.victim_home_title),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.semantics { heading() },
        )
        Text(stringResource(R.string.victim_sos_state, stringResource(sosState.labelRes())))
        Text(stringResource(R.string.victim_home_placeholder), style = MaterialTheme.typography.bodyMedium)

        if (!canChangeMode) {
            Text(stringResource(R.string.victim_change_mode_blocked), color = MaterialTheme.colorScheme.error)
        }
        OutlinedButton(
            onClick = onChangeMode,
            enabled = canChangeMode,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) {
            Text(stringResource(R.string.mode_change))
        }
        SupplementaryDisclaimer(modifier = Modifier.fillMaxWidth())
    }
}

/** SOS durumunun kullanıcıya gösterilen adı. */
private fun SosState.labelRes(): Int = when (this) {
    SosState.Off -> R.string.sos_state_off
    SosState.Standby -> R.string.sos_state_standby
    is SosState.Countdown -> when (source) {
        TriggerSource.SHAKE -> R.string.sos_state_countdown_shake
        TriggerSource.NOTIFICATION -> R.string.sos_state_countdown_notification
    }
    is SosState.SosActive -> R.string.sos_state_active
}
