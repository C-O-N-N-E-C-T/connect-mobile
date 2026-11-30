package com.connect.mobile.ui.sos

import androidx.compose.animation.AnimatedContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.connect.mobile.sos.SosState
import com.connect.mobile.ui.common.ModalSheet
import com.connect.mobile.ui.common.modalTransition
import com.connect.mobile.ui.victim.VictimHomeScreen
import kotlinx.coroutines.delay

/** Geri sayım ve geçen süre ekranı bu aralıkla yenilenir. */
private const val CLOCK_TICK_MS = 250L

/**
 * OSP-92 (#7): afetzede modunun SOS yüzeyi. Duruma göre üç ekrandan birini gösterir:
 * - Countdown → "İyi misiniz?" (İyiyim / Yardım lazım)
 * - SosActive → aktif SOS (geçen süre, basılı tutarak durdurma)
 * - Off/Standby → ana ekran (manuel SOS düğmesi, mod değiştirme)
 *
 * OSP-95: SOS pencereleri alttan açılır ve aşağı kapanır; ana ekrana dönüş bu pencereyi kapatır.
 */
@Composable
fun VictimSosRoute(
    viewModel: SosViewModel,
    onChangeMode: () -> Unit,
    modifier: Modifier = Modifier,
    // OSP-86 (#3): ana ekrandaki birincil nöbet düğmesi (Başlat / Durdur); varsayılan boş.
    standbyControls: @Composable () -> Unit = {},
    // OSP-91 (E1) / OSP-86: ana ekrandaki ikincil eylemler (hazırlık, profil); varsayılan boş.
    secondaryActions: @Composable () -> Unit = {},
    // OSP-91 (E1): aktif SOS ekranından profil ve rıza penceresini açar (rıza geri çekme için).
    onOpenProfile: () -> Unit = {},
) {
    val sosState by viewModel.state.collectAsStateWithLifecycle()
    val elapsedRealtimeNow by produceState(viewModel.elapsedRealtimeNow(), viewModel) {
        while (true) {
            value = viewModel.elapsedRealtimeNow()
            delay(CLOCK_TICK_MS)
        }
    }
    // Aktif SOS süresi için duvar saati; her tikte yenilenir ki ekran ilerlesin.
    val wallNow by produceState(viewModel.wallNow(), viewModel) {
        while (true) {
            value = viewModel.wallNow()
            delay(CLOCK_TICK_MS)
        }
    }

    // Anahtar ekran türüdür: geri sayım sırasında her tikte animasyon tetiklenmez, yalnızca ekran değişince.
    AnimatedContent(
        targetState = sosState,
        contentKey = ::screenKindOf,
        transitionSpec = modalTransition<SosState> { screenKindOf(it) != ScreenKind.HOME },
        label = "victim-sos",
        modifier = modifier,
    ) { s ->
        when (s) {
            is SosState.Countdown -> ModalSheet {
                SosPromptScreen(
                    remainingMs = countdownRemainingMs(s.deadlineElapsedMs, elapsedRealtimeNow),
                    onImOk = viewModel::imOk,
                    onNeedHelp = viewModel::needHelp,
                )
            }
            is SosState.SosActive -> ModalSheet {
                ActiveSosScreen(
                    elapsedMs = elapsedSinceMs(s.startedAtEpochMs, wallNow),
                    advertisingError = s.advertisingError,
                    onStop = viewModel::stopSos,
                    onOpenProfile = onOpenProfile,
                )
            }
            SosState.Off, SosState.Standby -> VictimHomeScreen(
                sosState = s,
                onChangeMode = onChangeMode,
                onManualSos = viewModel::manualSos,
                standbyControls = standbyControls,
                secondaryActions = secondaryActions,
                debugTrigger = {
                    DebugSosTriggerButton(
                        onTrigger = viewModel::debugTriggerCountdown,
                        onStopStandby = viewModel::debugStopStandby,
                    )
                },
            )
        }
    }
}

private enum class ScreenKind { HOME, PROMPT, ACTIVE }

private fun screenKindOf(state: SosState): ScreenKind = when (state) {
    is SosState.Countdown -> ScreenKind.PROMPT
    is SosState.SosActive -> ScreenKind.ACTIVE
    SosState.Off, SosState.Standby -> ScreenKind.HOME
}
