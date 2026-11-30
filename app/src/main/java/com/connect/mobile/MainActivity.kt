package com.connect.mobile

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.connect.mobile.ui.AppModeViewModel
import com.connect.mobile.ui.AppRoot
import com.connect.mobile.ui.RescuerAuthRoute
import com.connect.mobile.ui.RescuerAuthViewModel
import com.connect.mobile.ui.theme.ConnectTheme
import com.connect.mobile.ui.victim.VictimHomeScreen

/** OSP-73: BiometricPrompt yalnızca FragmentActivity üzerinde çalışır (ComponentActivity'nin alt sınıfı). */
class MainActivity : FragmentActivity() {
    // `by viewModels` tembeldir: Kurtarıcı ViewModel'i (oturum önyüklemesi) yalnızca Kurtarıcı dalında ilk
    // okunduğunda oluşur. OSP-84: Afetzede modu bu sayede auth/Supabase katmanına hiç dokunmaz.
    private val viewModel: RescuerAuthViewModel by viewModels {
        viewModelFactory { initializer { container.newRescuerAuthViewModel() } }
    }

    // OSP-84: mod seçimi ve kalıcılığı (kök ekran).
    private val modeViewModel: AppModeViewModel by viewModels {
        viewModelFactory { initializer { container.newAppModeViewModel() } }
    }

    private val container: AppContainer get() = (application as ConnectApplication).container

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // OSP-85: 30 gün temizliği + günlük işin zamanlanması (arka planda, süreç başına bir kez).
        container.startLocalDataMaintenance()
        setContent {
            ConnectTheme {
                AppRoot(
                    modeViewModel = modeViewModel,
                    victim = { onChangeMode ->
                        // TODO(#7): gerçek SosController (#4) gelince aynı akış kullanılacak.
                        val sosState by container.sosController.state.collectAsStateWithLifecycle()
                        Scaffold { padding ->
                            VictimHomeScreen(
                                sosState = sosState,
                                onChangeMode = { onChangeMode() },
                                modifier = Modifier.padding(padding).consumeWindowInsets(padding),
                            )
                        }
                    },
                    // OSP-73 kilidi (BiometricGate) RescuerAuthRoute içinde aynen çalışır; Afetzede modu kilitlenmez.
                    rescuer = { onChangeMode -> RescuerAuthRoute(viewModel, onChangeMode) },
                )
            }
        }
    }
}
