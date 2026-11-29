package com.connect.mobile.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.connect.mobile.mode.AppMode
import com.connect.mobile.ui.mode.ModeSelectionScreen

/**
 * OSP-84 (#1): uygulamanın kök ekranı. navigation-compose yerine durum + `when` kullanılır (yeni bağımlılık
 * yok, mevcut RescuerAuthRoute deseniyle aynı). Ekipler kendi ekranlarını ilgili mod dalına bağlar:
 * Afetzede dalına #3/#6/#7, Kurtarıcı dalına #8.
 *
 * [victim] ve [rescuer] yalnızca o mod etkinken çağrılır. Bu sayede Kurtarıcı ViewModel'i (oturum
 * önyüklemesi, Supabase) Afetzede modunda hiç oluşturulmaz.
 *
 * @param victim Afetzede ekranı; parametresi "Mod değiştir" eylemidir (SOS Off değilse false döner).
 * @param rescuer Kurtarıcı ekranı; parametresi "Mod değiştir" eylemidir (yalnızca giriş ekranında sunulur).
 */
@Composable
fun AppRoot(
    modeViewModel: AppModeViewModel,
    victim: @Composable (onChangeMode: () -> Boolean) -> Unit,
    rescuer: @Composable (onChangeMode: () -> Unit) -> Unit,
) {
    val state by modeViewModel.state.collectAsStateWithLifecycle()
    when (val s = state) {
        RootUiState.Loading -> Scaffold { padding ->
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }
        RootUiState.ChooseMode -> Scaffold { padding ->
            ModeSelectionScreen(
                onSelect = modeViewModel::selectMode,
                modifier = Modifier.padding(padding).consumeWindowInsets(padding),
            )
        }
        is RootUiState.InMode -> when (s.mode) {
            AppMode.VICTIM -> victim(modeViewModel::changeMode)
            AppMode.RESCUER -> rescuer { modeViewModel.changeMode() }
        }
    }
}
