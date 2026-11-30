package com.connect.mobile.ui.victim

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.connect.mobile.sos.SosState
import com.connect.mobile.ui.common.stackTransition
import com.connect.mobile.ui.readiness.ReadinessScreen
import com.connect.mobile.ui.readiness.ReadinessViewModel
import com.connect.mobile.ui.readiness.StandbyControls
import com.connect.mobile.ui.sos.SosViewModel
import com.connect.mobile.ui.sos.VictimSosRoute

/**
 * OSP-86 (#3): Afetzede alt navigasyonu. OSP-92'nin [VictimSosRoute]'unu (geri sayım / aktif SOS / ana
 * ekran) sarar ve ana ekran ↔ hazırlık kontrol listesi geçişini ekler (kütüphane yok, AppRoot ile aynı
 * yığın animasyonu).
 *
 * SOS önceliği: liste yalnızca SOS durumu Off veya Standby iken çizilir. Liste açıkken geri sayım başlarsa
 * aynı kompozisyonda [VictimSosRoute]'a geçilir (animasyonsuz) ve kayıtlı bayrak sıfırlanır; "İyi misiniz?"
 * ekranı hiçbir zaman listenin arkasında kalmaz ve "İyiyim" ana ekrana döner.
 */
@Composable
fun VictimRoute(
    sosViewModel: SosViewModel,
    readinessViewModel: ReadinessViewModel,
    onChangeMode: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val sosState by sosViewModel.state.collectAsStateWithLifecycle()
    val sosIdle = sosState is SosState.Off || sosState is SosState.Standby
    var checklistRequested by rememberSaveable { mutableStateOf(false) }
    // SOS, Off/Standby dışına çıktı mı (geri dönüşte de bayrak bir kez daha sıfırlanır).
    var leftIdle by rememberSaveable { mutableStateOf(false) }
    val showChecklist = checklistRequested && sosIdle

    LaunchedEffect(sosIdle) {
        if (!sosIdle || leftIdle) {
            // Geri sayım/aktif SOS başladı ya da bitti: liste kapanır, "İyiyim" ana ekrana döner.
            checklistRequested = false
            readinessViewModel.clearBlocked()
        }
        leftIdle = !sosIdle
    }

    // Çıkış animasyonundaki ana ekrana gelen geç dokunuş, SOS sürerken listeyi yeniden istemesin.
    val openChecklist = {
        val now = sosViewModel.state.value
        if (now is SosState.Off || now is SosState.Standby) checklistRequested = true
    }

    val closeChecklist = {
        checklistRequested = false
        readinessViewModel.clearBlocked()
    }
    BackHandler(enabled = showChecklist, onBack = closeChecklist)

    val slide = stackTransition<Boolean> { checklist -> if (checklist) 1 else 0 }
    AnimatedContent(
        targetState = showChecklist,
        transitionSpec = {
            // SOS ekranı listenin yerine hemen gelir; normal geçişte yığın animasyonu.
            if (sosIdle) slide() else EnterTransition.None togetherWith ExitTransition.None
        },
        label = "victim-route",
        modifier = modifier,
    ) { checklist ->
        if (checklist) {
            ReadinessScreen(
                viewModel = readinessViewModel,
                showStartButton = sosState is SosState.Off,
                onStartStandby = { if (readinessViewModel.startStandby()) checklistRequested = false },
                onBack = closeChecklist,
            )
        } else {
            VictimSosRoute(
                viewModel = sosViewModel,
                onChangeMode = onChangeMode,
                standbyControls = {
                    StandbyControls(
                        sosState = sosState,
                        onStartStandby = {
                            // Kapı reddederse liste açılır ve engelleyen maddeler bantla gösterilir.
                            if (!readinessViewModel.startStandby()) openChecklist()
                        },
                        onStopStandby = readinessViewModel::stopStandby,
                        onOpenChecklist = openChecklist,
                    )
                },
            )
        }
    }
}
