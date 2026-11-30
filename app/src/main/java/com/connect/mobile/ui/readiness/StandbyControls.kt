package com.connect.mobile.ui.readiness

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.connect.mobile.R
import com.connect.mobile.sos.SosState
import com.connect.mobile.ui.theme.ConnectPalette

/**
 * OSP-86 (#3): Afetzede ana ekranındaki nöbet düğmeleri (`VictimHomeScreen`'in `standbyControls` yuvası).
 * Off → "Nöbeti başlat" (kapıdan geçer); Standby → "Nöbeti durdur"; ikisinde de "Hazırlık kontrol listesi".
 * Ana ekran yalnızca Off/Standby'da çizildiği için Countdown/SosActive'de bu düğmeler görünmez.
 */
@Composable
fun StandbyControls(
    sosState: SosState,
    onStartStandby: () -> Unit,
    onStopStandby: () -> Unit,
    onOpenChecklist: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when (sosState) {
            SosState.Off -> StandbyPrimaryButton(
                text = stringResource(R.string.readiness_start_standby),
                onClick = onStartStandby,
            )
            SosState.Standby -> OutlinedButton(
                onClick = onStopStandby,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.readiness_stop_standby), color = ConnectPalette.Danger, fontWeight = FontWeight.Bold)
            }
            else -> Unit
        }
        OutlinedButton(onClick = onOpenChecklist, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(stringResource(R.string.readiness_open_checklist), color = ConnectPalette.Primary, fontWeight = FontWeight.SemiBold)
        }
    }
}
