package com.connect.mobile.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.connect.mobile.R
import com.connect.mobile.ui.common.stackTransition
import com.connect.mobile.ui.lock.BiometricGate
import com.connect.mobile.ui.login.LoginScreen
import com.connect.mobile.ui.mission.LockedScreen
import com.connect.mobile.ui.mission.MissionScreen

@Composable
fun RescuerAuthRoute(
    viewModel: RescuerAuthViewModel,
    // OSP-84: mod seçimine dönüş; yalnızca giriş ekranında (LoginIdle) sunulur. null = düğme yok.
    onChangeMode: (() -> Unit)? = null,
    // OSP-89: görev ekranındaki kurtarıcı BLE tarama kontrolü ve görev bitişi kancası.
    scanControls: (@Composable () -> Unit)? = null,
    onMissionEnded: (() -> Unit)? = null,
    // OSP-93: görev ekranından açılan bulunan afetzedeler akışı; null = giriş yok.
    victims: (@Composable (modifier: Modifier, onBack: () -> Unit) -> Unit)? = null,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // Afetzede listesi yalnızca kilit açıkken görünür; kilit devreye girerse kapanır (OSP-73).
    var showVictims by rememberSaveable { mutableStateOf(false) }
    val form by viewModel.form.collectAsStateWithLifecycle()
    val locked by viewModel.locked.collectAsStateWithLifecycle()
    LaunchedEffect(state) {
        if (state is AuthUiState.Locked ||
            state is AuthUiState.LoggingOut ||
            state is AuthUiState.TearingDown ||
            state is AuthUiState.LoginIdle
        ) {
            onMissionEnded?.invoke()
        }
    }
    LaunchedEffect(locked) { if (locked) showVictims = false }

    Scaffold { padding ->
        // imePadding: the keyboard must not cover the password field or the Sign in button.
        val modifier = Modifier.padding(padding).consumeWindowInsets(padding).imePadding()
        // OSP-95: anahtar ekran türüdür; giriş hatası ya da ilerleme metni gibi aynı ekrandaki değişiklikler
        // animasyon tetiklemez, yalnızca ekran değiştiğinde (ör. giriş → görev) geçiş yapılır.
        AnimatedContent(
            targetState = state,
            contentKey = { rescuerScreenKind(it, locked) },
            transitionSpec = stackTransition(rank = { rescuerRank(rescuerScreenKind(it, locked)) }),
            label = "rescuer",
        ) { s ->
            when (s) {
                AuthUiState.Bootstrapping -> Busy(R.string.loading, modifier)
                AuthUiState.LoggingOut -> Busy(R.string.mission_logging_out, modifier)
                // OSP-73: Field Rescuer Mode only after biometric / device credential (restart, >15 min background).
                is AuthUiState.MissionActive -> if (locked) {
                    BiometricGate(
                        onUnlocked = viewModel::onUnlocked,
                        onSignInOnline = viewModel::signInFromLock,
                        modifier = modifier,
                    )
                } else {
                    if (showVictims && victims != null) {
                        victims(modifier) { showVictims = false }
                    } else {
                        MissionScreen(
                            grant = s.grant,
                            expired = s.expired,
                            onEndMission = {
                                onMissionEnded?.invoke()
                                viewModel.endMission()
                            },
                            modifier = modifier,
                            sync = s.sync,
                            onSignInToUpload = viewModel::signInToUpload,
                            scanControls = scanControls,
                            onOpenVictims = if (victims != null) ({ showVictims = true }) else null,
                        )
                    }
                }
                // OSP-76 step 5: Rescuer Mode and PII locked after 403 DEVICE_REVOKED / ACCOUNT_DISABLED.
                is AuthUiState.Locked -> LockedScreen(
                    reason = s.reason,
                    pendingUploads = s.pendingUploads,
                    onSignIn = viewModel::leaveLock,
                    modifier = modifier,
                )
                else -> LoginScreen(
                    state = s,
                    form = form,
                    onEmailChange = viewModel::onEmailChange,
                    onPasswordChange = viewModel::onPasswordChange,
                    onSubmit = viewModel::submit,
                    modifier = modifier,
                    onChangeMode = onChangeMode,
                )
            }
        }
    }
}

/** Kurtarıcı akışında gösterilen ekran türleri (geçiş anahtarı). */
private enum class RescuerScreen { BUSY, GATE, MISSION, LOCKED, LOGIN }

private fun rescuerScreenKind(state: AuthUiState, locked: Boolean): RescuerScreen = when (state) {
    AuthUiState.Bootstrapping, AuthUiState.LoggingOut -> RescuerScreen.BUSY
    is AuthUiState.MissionActive -> if (locked) RescuerScreen.GATE else RescuerScreen.MISSION
    is AuthUiState.Locked -> RescuerScreen.LOCKED
    else -> RescuerScreen.LOGIN
}

/** Derinlik: giriş < yükleme < kilit/görev. Görev/kilit ekranına ileri, çıkışta geri yönde kayar. */
private fun rescuerRank(screen: RescuerScreen): Int = when (screen) {
    RescuerScreen.LOGIN -> 0
    RescuerScreen.BUSY -> 1
    RescuerScreen.GATE, RescuerScreen.MISSION, RescuerScreen.LOCKED -> 2
}

@Composable
private fun Busy(text: Int, modifier: Modifier) {
    Column(
        modifier = modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator()
        Text(stringResource(text))
    }
}
