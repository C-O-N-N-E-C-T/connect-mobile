package com.connect.mobile.ui.victim

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.connect.mobile.ui.theme.ConnectPalette
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.connect.mobile.experiment.DebugEntry
import com.connect.mobile.sos.SosState
import com.connect.mobile.ui.common.ModalSheet
import com.connect.mobile.ui.common.modalTransition
import com.connect.mobile.ui.common.stackTransition
import com.connect.mobile.ui.readiness.ReadinessScreen
import com.connect.mobile.ui.readiness.ReadinessViewModel
import com.connect.mobile.ui.readiness.StandbyControls
import com.connect.mobile.ui.sos.SosViewModel
import com.connect.mobile.ui.sos.VictimSosRoute
import com.connect.mobile.ui.victim.profile.VictimProfileScreen
import com.connect.mobile.ui.victim.relay.RelayRoute
import com.connect.mobile.ui.victim.relay.RelaySettingsViewModel
import com.connect.mobile.victim.profile.VictimProfileViewModel

/** Afetzede modunun ana yığını: ana ekran (kök) ve hazırlık listesi (üstünde). */
private enum class VictimScreen { HOME, CHECKLIST }

/**
 * OSP-86 (#3): Afetzede alt navigasyonu. OSP-92'nin [VictimSosRoute]'unu (geri sayım / aktif SOS / ana
 * ekran) sarar ve ana ekran ↔ hazırlık kontrol listesi geçişini ekler (AppRoot ile aynı yığın animasyonu).
 *
 * OSP-91 (E1): profil ve rıza, SOS durumundan bağımsız olarak üstte açılan bir pencere (alttan kayan sayfa)
 * olarak açılır. Aktif SOS sırasında da erişilebilir kalır: rıza geri çekme ve silme bu yoldan yapılır ve
 * SOS kontrolcüsüne bildirilir. Geri sayım ("İyi misiniz?") başlarsa profil otomatik kapanır; bu ekran hiçbir
 * zaman profilin arkasında kalmaz.
 *
 * OSP-104 (S6-5): aktarıcı modu da aynı desende bir penceredir, ama yalnızca SOS Off / Standby iken açılır
 * (giriş kutusu yalnızca ana ekranda). SOS boşta olmaktan çıkarsa (geri sayım ya da aktif SOS) pencere
 * kapanır (K4, AC-S6-5.8).
 *
 * SOS önceliği: liste yalnızca SOS durumu Off veya Standby iken çizilir. Liste açıkken geri sayım başlarsa
 * aynı kompozisyonda [VictimSosRoute]'a geçilir (animasyonsuz) ve kayıtlı bayrak sıfırlanır.
 */
@Composable
fun VictimRoute(
    sosViewModel: SosViewModel,
    readinessViewModel: ReadinessViewModel,
    profileViewModel: VictimProfileViewModel,
    relayViewModel: RelaySettingsViewModel,
    onChangeMode: () -> Unit,
    modifier: Modifier = Modifier,
    debugEntries: List<DebugEntry> = emptyList(),
) {
    val sosState by sosViewModel.state.collectAsStateWithLifecycle()
    val sosIdle = sosState is SosState.Off || sosState is SosState.Standby
    var checklistRequested by rememberSaveable { mutableStateOf(false) }
    var profileRequested by rememberSaveable { mutableStateOf(false) }
    var relayRequested by rememberSaveable { mutableStateOf(false) }
    val showRelay = relayRequested && sosIdle
    // OSP-108 (S6-9): açık debug penceresinin sırası (-1 = kapalı); yalnızca SOS boştayken (Off / Standby) açılır.
    var debugRequested by rememberSaveable { mutableStateOf(-1) }
    val openDebug = debugRequested.takeIf { sosIdle && it in debugEntries.indices }
    // SOS, Off/Standby dışına çıktı mı (geri dönüşte de bayrak bir kez daha sıfırlanır).
    var leftIdle by rememberSaveable { mutableStateOf(false) }
    val showChecklist = checklistRequested && sosIdle
    val screen = if (showChecklist) VictimScreen.CHECKLIST else VictimScreen.HOME

    LaunchedEffect(sosIdle) {
        if (!sosIdle || leftIdle) {
            // Geri sayım/aktif SOS başladı ya da bitti: liste kapanır, "İyiyim" ana ekrana döner.
            checklistRequested = false
            relayRequested = false
            debugRequested = -1
            readinessViewModel.clearBlocked()
        }
        leftIdle = !sosIdle
    }

    // Geri sayım "İyi misiniz?" ekranı her zaman en önde kalmalı: profil penceresi bu sırada kapanır.
    LaunchedEffect(sosState) {
        if (sosState is SosState.Countdown) profileRequested = false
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
    val openProfile = { profileRequested = true }
    val closeProfile = { profileRequested = false }
    val openRelay = {
        val now = sosViewModel.state.value
        if (now is SosState.Off || now is SosState.Standby) relayRequested = true
    }
    val closeRelay = { relayRequested = false }
    val closeDebug = { debugRequested = -1 }
    BackHandler(enabled = showChecklist, onBack = closeChecklist)
    BackHandler(enabled = showRelay, onBack = closeRelay)
    BackHandler(enabled = openDebug != null, onBack = closeDebug)
    BackHandler(enabled = profileRequested, onBack = closeProfile)

    Box(modifier = modifier.fillMaxSize()) {
        val slide = stackTransition<VictimScreen> { if (it == VictimScreen.HOME) 0 else 1 }
        AnimatedContent(
            targetState = screen,
            transitionSpec = {
                // SOS ekranı listenin yerine hemen gelir; normal geçişte yığın animasyonu.
                if (sosIdle) slide() else EnterTransition.None togetherWith ExitTransition.None
            },
            label = "victim-route",
            // Profil penceresi açıkken arka plan (ör. aktif SOS ve "SOS'u durdur") ekran okuyucuya görünmez.
            modifier = if (profileRequested || showRelay || openDebug != null) Modifier.clearAndSetSemantics { } else Modifier,
        ) { current ->
            when (current) {
                VictimScreen.CHECKLIST -> ReadinessScreen(
                    viewModel = readinessViewModel,
                    showStartButton = sosState is SosState.Off,
                    onStartStandby = { if (readinessViewModel.startStandby()) checklistRequested = false },
                    onBack = closeChecklist,
                )
                VictimScreen.HOME -> VictimSosRoute(
                    viewModel = sosViewModel,
                    onChangeMode = onChangeMode,
                    onOpenProfile = openProfile,
                    standbyControls = {
                        StandbyControls(
                            sosState = sosState,
                            onStartStandby = {
                                // Kapı reddederse liste açılır ve engelleyen maddeler bantla gösterilir.
                                if (!readinessViewModel.startStandby()) openChecklist()
                            },
                            onStopStandby = readinessViewModel::stopStandby,
                        )
                    },
                    secondaryActions = {
                        VictimHomeActions(
                            onChecklist = openChecklist,
                            onProfile = openProfile,
                            onRelay = openRelay,
                            debugEntries = debugEntries,
                            onDebugEntry = { index ->
                                val now = sosViewModel.state.value
                                if (now is SosState.Off || now is SosState.Standby) debugRequested = index
                            },
                        )
                    },
                )
            }
        }

        // Aktarıcı penceresi: yalnızca ana ekranın (Off / Standby) üstünde; profil açılırsa onun altında kalır.
        AnimatedContent(
            targetState = showRelay,
            transitionSpec = modalTransition<Boolean> { it },
            label = "victim-relay",
            modifier = if (profileRequested) Modifier.clearAndSetSemantics { } else Modifier,
        ) { open ->
            if (open) {
                Box(modifier = Modifier.fillMaxSize()) {
                    ScrimBlockingTouches()
                    ModalSheet {
                        RelayRoute(viewModel = relayViewModel, onClose = closeRelay)
                    }
                }
            }
        }

        // OSP-108 (S6-9): debug "Experiment tools" penceresi (yalnızca debug derlemesinde giriş kutusu vardır).
        AnimatedContent(
            targetState = openDebug,
            transitionSpec = modalTransition<Int?> { it != null },
            label = "victim-debug",
            modifier = if (profileRequested) Modifier.clearAndSetSemantics { } else Modifier,
        ) { index ->
            if (index != null) {
                Box(modifier = Modifier.fillMaxSize()) {
                    ScrimBlockingTouches()
                    ModalSheet {
                        debugEntries[index].content(closeDebug)
                    }
                }
            }
        }

        // Profil penceresi: SOS penceresinin de üstünde açılır (alttan kayar, aşağı süzülerek kapanır).
        AnimatedContent(
            targetState = profileRequested,
            transitionSpec = modalTransition<Boolean> { it },
            label = "victim-profile",
        ) { open ->
            if (open) {
                Box(modifier = Modifier.fillMaxSize()) {
                    ScrimBlockingTouches()
                    ModalSheet {
                        VictimProfileScreen(viewModel = profileViewModel, onBack = closeProfile)
                    }
                }
            }
        }
    }
}

/**
 * Pencerenin ALTINDA kardeş katman: pencere kendi dokunuşlarını alır; pencerenin dışına ya da içindeki boş
 * yerlere (ör. başlık şeridi) yapılan dokunuşlar bu katmanda tükenir ve arkadaki ekrana ("SOS'u durdur" gibi)
 * geçmez. Ebeveyn değil kardeş: pencere içindeki düğmeler bozulmaz. Profil ve aktarıcı pencereleri kullanır.
 */
@Composable
private fun ScrimBlockingTouches() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ConnectPalette.Text.copy(alpha = 0.32f))
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent().changes.forEach { it.consume() }
                    }
                }
            },
    )
}
