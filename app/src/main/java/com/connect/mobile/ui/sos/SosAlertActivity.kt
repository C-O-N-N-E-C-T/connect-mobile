package com.connect.mobile.ui.sos

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.connect.mobile.ConnectApplication
import com.connect.mobile.sos.SosState
import com.connect.mobile.ui.theme.ConnectTheme

/**
 * OSP-84 (K7) / OSP-92 (#7): kilit ekranı üstünde açılan tam ekran "İyi misiniz?" uyarısı.
 * #4 nöbetçi servisi bu aktiviteyi tam ekran intent ile açar ([SosAlertNotifier]); aktivite durumu
 * [SosViewModel] üzerinden izler ve SOS Off/Standby'a dönünce kapanır.
 */
class SosAlertActivity : ComponentActivity() {

    private val viewModel: SosViewModel by viewModels {
        viewModelFactory {
            initializer { (application as ConnectApplication).container.newSosViewModel() }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Manifest öznitelikleri API 27+'da çalışır; minSdk 26 için pencere bayrakları gerekir.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) {
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
            )
        }
        setContent {
            ConnectTheme {
                val sosState by viewModel.state.collectAsStateWithLifecycle()
                // Geri sayım ya da aktif SOS yokken bu ekranın açık kalmasının anlamı yok.
                LaunchedEffect(sosState) {
                    if (sosState == SosState.Off || sosState == SosState.Standby) finish()
                }
                Scaffold { padding ->
                    VictimSosRoute(
                        viewModel = viewModel,
                        onChangeMode = {},
                        modifier = Modifier.padding(padding).consumeWindowInsets(padding),
                    )
                }
            }
        }
    }
}
