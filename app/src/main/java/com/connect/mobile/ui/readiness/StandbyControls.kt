package com.connect.mobile.ui.readiness

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.connect.mobile.R
import com.connect.mobile.sos.SosState
import com.connect.mobile.ui.common.ConnectPrimaryButton
import com.connect.mobile.ui.common.ConnectSecondaryButton
import com.connect.mobile.ui.theme.ConnectPalette

/**
 * OSP-86 (#3): Afetzede ana ekranının birincil nöbet düğmesi (`VictimHomeScreen`'in `standbyControls` yuvası).
 * Off → "Nöbeti başlat" (dolu lacivert, kapıdan geçer); Standby → "Nöbeti durdur" (ikincil, kırmızı yazı).
 * Hazırlık listesi ve profil ikincil eylemler olarak `VictimHomeActions` içinde durur.
 * Ana ekran yalnızca Off/Standby'da çizildiği için Countdown/SosActive'de bu düğme görünmez.
 */
@Composable
fun StandbyControls(
    sosState: SosState,
    onStartStandby: () -> Unit,
    onStopStandby: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (sosState) {
        SosState.Off -> ConnectPrimaryButton(
            text = stringResource(R.string.readiness_start_standby),
            onClick = onStartStandby,
            modifier = modifier,
        )
        SosState.Standby -> ConnectSecondaryButton(
            text = stringResource(R.string.readiness_stop_standby),
            onClick = onStopStandby,
            modifier = modifier,
            color = ConnectPalette.Danger,
        )
        else -> Unit
    }
}
