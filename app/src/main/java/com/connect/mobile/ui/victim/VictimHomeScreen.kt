package com.connect.mobile.ui.victim

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.connect.mobile.R
import com.connect.mobile.sos.SosState
import com.connect.mobile.sos.TriggerSource
import com.connect.mobile.ui.common.CenteredScrollColumn
import com.connect.mobile.ui.common.ConnectCard
import com.connect.mobile.ui.common.ConnectScreenBackground
import com.connect.mobile.ui.common.SosStatusChip
import com.connect.mobile.ui.common.VictimRoleHeader
import com.connect.mobile.ui.sos.HoldToSosButton
import com.connect.mobile.ui.sos.SOS_HOLD_TOTAL_MS
import com.connect.mobile.ui.sos.SosFillOverlay
import com.connect.mobile.ui.sos.SosHoldStepEasing
import com.connect.mobile.ui.theme.ConnectPalette
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * OSP-84 (#1) / OSP-96 / OSP-98: Afetzede ana ekranı. Giriş ekranıyla aynı kart düzeni: marka başlığı, durum,
 * yuvarlak SOS düğmesi. Altta birincil eylem (nöbet), ikincil eylemler (hazırlık ve profil ızgarası) ve
 * sade bir "Mod değiştir" metin düğmesi.
 *
 * SOS düğmesi 3 sn basılı tutulunca halka her saniye büyür; 3. saniyede kırmızı daire ekranı kaplar ve SOS açılır.
 * Mod değiştirme yalnızca SOS durumu Off iken mümkündür; aksi halde düğme pasiftir ve neden açıklanır.
 */
@Composable
fun VictimHomeScreen(
    sosState: SosState,
    onChangeMode: () -> Unit,
    onManualSos: () -> Unit,
    modifier: Modifier = Modifier,
    // Yalnızca debug derlemesinde dolu (geri sayım tetikleyicisi); release'te boş.
    debugTrigger: @Composable () -> Unit = {},
    // OSP-86 (#3): birincil nöbet düğmesi (Nöbeti başlat / durdur).
    standbyControls: @Composable () -> Unit = {},
    // OSP-91 (E1) ve OSP-86: ikincil eylemler (hazırlık listesi, profil) ızgarası.
    secondaryActions: @Composable () -> Unit = {},
) {
    val canChangeMode = sosState is SosState.Off
    val scope = rememberCoroutineScope()
    // hold: basılı tutma ilerlemesi (kademeli, 0..1). fill: 3. saniyede ekranı kaplayan kırmızı daire.
    val hold = remember { Animatable(0f) }
    val fill = remember { Animatable(0f) }
    var holdJob by remember { mutableStateOf<Job?>(null) }

    ConnectScreenBackground(modifier = modifier) {
        CenteredScrollColumn {
            ConnectCard {
                VictimRoleHeader()
                // Başlık, rol logosundaki "VICTIM" yazısıyla aynı yazı tipinde.
                Text(
                    text = stringResource(R.string.victim_home_title),
                    color = ConnectPalette.Primary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 0.02.em,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { heading() },
                )
                SosStatusChip(
                    text = stringResource(R.string.victim_sos_state, stringResource(sosState.labelRes())),
                    active = sosState !is SosState.Off,
                )

                HoldToSosButton(
                    progress = hold.value,
                    onPressStart = {
                        holdJob?.cancel()
                        holdJob = scope.launch {
                            hold.animateTo(1f, tween(SOS_HOLD_TOTAL_MS, easing = SosHoldStepEasing))
                            fill.animateTo(1f, tween(450))
                            onManualSos()
                        }
                    },
                    onPressEnd = {
                        // Üç saniye dolmadan bırakıldıysa iptal: halka geri çekilir, SOS açılmaz.
                        if (hold.value < 1f) {
                            holdJob?.cancel()
                            holdJob = scope.launch { hold.animateTo(0f, tween(200)) }
                        }
                    },
                    description = stringResource(R.string.victim_manual_sos_desc),
                    modifier = Modifier.padding(vertical = 4.dp),
                )
                Text(
                    text = stringResource(R.string.victim_hold_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = ConnectPalette.TextMuted,
                    textAlign = TextAlign.Center,
                )

                // Eylem bloğu: birincil ve ikincil düğmeler arasında tutarlı 12dp boşluk.
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    standbyControls()
                    secondaryActions()
                }

                // Mod değiştirme az önemli ve geri alınması istenmeyen eylem: metin düğmesi (skill kuralı).
                TextButton(
                    onClick = onChangeMode,
                    enabled = canChangeMode,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        text = stringResource(R.string.mode_change),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (canChangeMode) ConnectPalette.Primary else ConnectPalette.TextMuted,
                    )
                }
                // Düğme pasifken nedenini hemen altında gösterir.
                if (!canChangeMode) {
                    Text(
                        text = stringResource(
                            if (sosState is SosState.Standby) R.string.victim_blocked_standby else R.string.victim_blocked_active,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = ConnectPalette.Danger,
                        textAlign = TextAlign.Center,
                    )
                }
                debugTrigger()
            }
        }

        // Basılı tutma tamamlanınca ekranı kaplayan kırmızı daire (SOS penceresi bunun üstünde açılır).
        SosFillOverlay(fill = fill.value, modifier = Modifier.fillMaxSize())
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
