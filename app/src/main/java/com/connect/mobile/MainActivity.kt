package com.connect.mobile

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.ui.Modifier
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.connect.mobile.relay.RelayEvent
import com.connect.mobile.ui.AppModeViewModel
import com.connect.mobile.ui.AppRoot
import com.connect.mobile.ui.RescuerAuthRoute
import com.connect.mobile.ui.RescuerAuthViewModel
import com.connect.mobile.ui.RootUiState
import com.connect.mobile.ui.mission.RescuerScanSection
import com.connect.mobile.ui.mission.RescuerScanViewModel
import com.connect.mobile.ui.readiness.ReadinessViewModel
import com.connect.mobile.ui.sos.SosViewModel
import com.connect.mobile.ui.theme.ConnectTheme
import com.connect.mobile.ui.victim.VictimRoute
import com.connect.mobile.ui.victim.relay.RelaySettingsViewModel
import com.connect.mobile.victim.profile.VictimProfileViewModel
import com.connect.mobile.ui.rescuer.victims.DebugVictimSeedButton
import kotlinx.coroutines.launch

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
        // OSP-103 (S6-4): açık bırakılmış aktarım açılışta sürer; Kurtarıcı modunda durur (K3).
        val relay = container.relayController
        lifecycleScope.launch {
            modeViewModel.state.collect { if (it is RootUiState.InMode) relay.send(RelayEvent.ModeChanged(it.mode)) }
        }
        setContent {
            ConnectTheme {
                AppRoot(
                    modeViewModel = modeViewModel,
                    victim = { onChangeMode ->
                        // OSP-92 (#7): SOS yüzeyi (geri sayım / aktif SOS / ana ekran). TODO(#4): gerçek
                        // SosController gelince aynı ViewModel kullanılacak.
                        val sosViewModel: SosViewModel = viewModel(
                            factory = viewModelFactory { initializer { container.newSosViewModel() } },
                        )
                        // OSP-86 (#3): hazırlık listesi ve nöbet başlat/durdur kapısı (yalnızca Afetzede dalında oluşur).
                        val readinessViewModel: ReadinessViewModel = viewModel(
                            factory = viewModelFactory { initializer { container.newReadinessViewModel() } },
                        )
                        // OSP-91 (E1): afetzede profili ve rıza (yalnızca Afetzede dalında oluşur).
                        val profileViewModel: VictimProfileViewModel = viewModel(
                            factory = viewModelFactory { initializer { container.newVictimProfileViewModel() } },
                        )
                        // OSP-104 (S6-5): aktarıcı onayı ve anahtarı (yalnızca Afetzede dalında oluşur).
                        val relayViewModel: RelaySettingsViewModel = viewModel(
                            factory = viewModelFactory { initializer { container.newRelaySettingsViewModel() } },
                        )
                        Scaffold { padding ->
                            VictimRoute(
                                sosViewModel = sosViewModel,
                                readinessViewModel = readinessViewModel,
                                profileViewModel = profileViewModel,
                                relayViewModel = relayViewModel,
                                onChangeMode = { onChangeMode() },
                                // OSP-108 (S6-9): debug'da "Experiment tools" kutusu; release'te liste boş.
                                debugEntries = container.experimentHooks.debugEntries,
                                modifier = Modifier.padding(padding).consumeWindowInsets(padding),
                            )
                        }
                    },
                    // OSP-73 kilidi (BiometricGate) RescuerAuthRoute içinde aynen çalışır; Afetzede modu kilitlenmez.
                    rescuer = { onChangeMode ->
                        val scanViewModel: RescuerScanViewModel = viewModel(
                            factory = viewModelFactory { initializer { container.newRescuerScanViewModel() } },
                        )
                        RescuerAuthRoute(
                            viewModel = viewModel,
                            onChangeMode = onChangeMode,
                            scanControls = { RescuerScanSection(scanViewModel) },
                            onMissionEnded = scanViewModel::stopScanning,
                            // OSP-93: bulunan afetzedeler listesi; ViewModel'ler yalnızca bu dalda oluşur.
                            victims = { modifier, onBack ->
                                val listViewModel: com.connect.mobile.ui.rescuer.victims.VictimListViewModel = viewModel(
                                    factory = viewModelFactory { initializer { container.newVictimListViewModel() } },
                                )
                                com.connect.mobile.ui.rescuer.victims.VictimsRoute(
                                    listViewModel = listViewModel,
                                    newDetailViewModel = { id -> container.newVictimDetailViewModel(id) },
                                    onBack = onBack,
                                    modifier = modifier,
                                    debugActions = { DebugVictimSeedButton(container.victimRepository) },
                                )
                            },
                        )
                    },
                )
            }
        }
    }
}
