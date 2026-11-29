package com.connect.mobile.ui.sos

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.connect.mobile.R
import com.connect.mobile.ui.theme.ConnectTheme

/**
 * OSP-84 (#1, K7): kilit ekranı üstünde açılan tam ekran "İyiyim / Yardım Lazım" uyarısının yer tutucusu.
 * Manifestte showWhenLocked + turnScreenOn ile tanımlıdır; #4 servisi full-screen intent ile açacak.
 *
 * TODO(#7): Cansu — geri sayımı SosController.state'ten gösteren, ImOk / NeedHelp gönderen ≥48 dp,
 * TalkBack etiketli ekran; USE_FULL_SCREEN_INTENT yoksa yüksek öncelikli bildirim yedeği.
 * Bu PR'da hiçbir yerden açılmaz.
 *
 * TODO(#7): manifestteki android:showWhenLocked / android:turnScreenOn öznitelikleri yalnızca API 27+'da
 * çalışır; minSdk 26 olduğu için API 26'da onCreate içinde pencere bayrakları
 * (WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED ve FLAG_TURN_SCREEN_ON) eklenmeli, API 27+'da ise
 * setShowWhenLocked(true) / setTurnScreenOn(true) ya da manifest öznitelikleri yeterli.
 */
class SosAlertActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            ConnectTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                        Text(stringResource(R.string.sos_alert_placeholder), style = MaterialTheme.typography.headlineSmall)
                    }
                }
            }
        }
    }
}
